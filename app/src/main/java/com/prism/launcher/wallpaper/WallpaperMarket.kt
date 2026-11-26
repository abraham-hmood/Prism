package com.prism.launcher.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.prism.core.MeshMembership
import com.prism.core.MeshTransport
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.ModelPayments
import com.prism.launcher.wallet.CoinRegistry
import com.prism.launcher.wallet.WalletCrypto
import com.prism.launcher.wallet.WalletVault
import com.prism.launcher.wallet.psc.PrismCoinNode
import com.prism.launcher.wallet.psc.PscChain
import com.prism.launcher.wallet.psc.PscTransaction
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The wallpaper shop that travels on the mesh.
 *
 * ## What is announced, and what is fetched
 *
 * A listing announcement carries the title, the price, the seller's PrismCoin address and one
 * small preview per wallpaper. The full files are asked for only after payment, one UDP chunk at
 * a time. Sending the originals up front would make the shop a file-sharing endpoint and would
 * make a 15 KB announcement impossible.
 *
 * ## Why the purchase is recorded before the download
 *
 * The payment is a signed, broadcast transaction; it cannot be undone by an image that arrives
 * late. The purchase record is therefore written as soon as the chain accepts the transaction.
 * If the seller goes offline in that second, the buyer still owns the series and can retry the
 * download from the store. This is the same asymmetry the model shop documents, for the same
 * reason: a chain without escrow cannot make delivery and payment atomic.
 */
object WallpaperMarket {

    const val OPCODE_LISTING: Byte = 0x62
    const val OPCODE_GET: Byte = 0x63
    const val OPCODE_DATA: Byte = 0x64

    private const val PREFS = "prism_wallpapers"
    private const val KEY_PUBLISHED = "published_v1"
    private const val KEY_PURCHASED = "purchased_v1"
    private const val CHUNK_BYTES = 7_000
    private const val MAX_ITEMS = 4
    private const val ANNOUNCE_BUDGET = 14_500
    private const val STALE_MS = 15 * 60 * 1000L

    data class Item(
        val id: String,
        val name: String,
        val bytes: Long,
        val chunks: Int,
        val width: Int,
        val height: Int,
        val preview: String,
    )

    data class Listing(
        val id: String,
        val title: String,
        val description: String,
        val priceMinor: BigInteger,
        val sellerAddress: String,
        val sellerIp: String,
        val sellerName: String,
        val items: List<Item>,
        val createdAt: Long,
        val mine: Boolean = false,
    )

    data class Purchase(
        val listingId: String,
        val title: String,
        val sellerAddress: String,
        val sellerIp: String,
        val priceMinor: BigInteger,
        val purchasedAt: Long,
        val items: List<Item>,
        val files: List<String> = emptyList(),
    )

    data class OwnedWallpaper(
        val listingId: String,
        val title: String,
        val file: File,
    )

    data class Result(
        val ok: Boolean,
        val message: String,
        val listing: Listing? = null,
        val purchase: Purchase? = null,
    )

    // Announcements arrive on the mesh dispatch thread while the Store page reads and prunes this
    // map on the UI thread; a plain LinkedHashMap would tear or throw a
    // ConcurrentModificationException when both happen in the same second.
    private val remote = ConcurrentHashMap<String, Pair<Listing, Long>>()
    private val pendingChunks = ConcurrentHashMap<String, (String) -> Unit>()

    private fun prefs() = PrismPlatform.host.prefs(PREFS)

    private fun publishedRoot(): File =
        File(PrismPlatform.host.dataDir(), "wallpapers/published").apply { mkdirs() }

    private fun purchasedRoot(): File =
        File(PrismPlatform.host.dataDir(), "wallpapers/purchased").apply { mkdirs() }

    private fun publishedFile(listingId: String, itemId: String): File =
        File(File(publishedRoot(), listingId), "$itemId.jpg")

    private fun purchasedFile(listingId: String, itemId: String): File =
        File(File(purchasedRoot(), listingId), "$itemId.jpg")

    // ── Reading the shelf ─────────────────────────────────────────────────

    fun published(): List<Listing> {
        val raw = prefs().getString(KEY_PUBLISHED, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                decodeListing(array.optJSONObject(index) ?: return@mapNotNull null, mine = true)
            }.filter { listing -> listing.items.all { publishedFile(listing.id, it.id).isFile } }
        }.getOrDefault(emptyList())
    }

    fun purchases(): List<Purchase> {
        val raw = prefs().getString(KEY_PURCHASED, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                decodePurchase(array.optJSONObject(index) ?: return@mapNotNull null)
            }
        }.getOrDefault(emptyList())
    }

    /** Own listings plus the freshest announcements from peers. */
    fun listingsForStore(): List<Listing> {
        val cutoff = System.currentTimeMillis() - STALE_MS
        remote.entries.removeIf { it.value.second < cutoff }
        val own = published()
        val ownIds = own.map { it.id }.toSet()
        return own + remote.values.map { it.first }.filter { it.id !in ownIds }
    }

    fun isOwned(listingId: String): Boolean = purchases().any { it.listingId == listingId }

    fun ownedWallpapers(): List<OwnedWallpaper> {
        val out = ArrayList<OwnedWallpaper>()
        for (purchase in purchases()) {
            // The file lives at a path derived from the item id. Reading `purchase.files[index]`
            // instead would pair pictures with the wrong titles whenever a download arrived out
            // of order, which the chunk-by-chunk fetch allows.
            purchase.items.forEach { item ->
                val file = purchasedFile(purchase.listingId, item.id)
                if (file.isFile) out += OwnedWallpaper(purchase.listingId, purchase.title, file)
            }
        }
        return out
    }

    /** The files that have arrived for a series, keyed by item id. */
    fun ownedFilesFor(listingId: String): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        for (purchase in purchases().filter { it.listingId == listingId }) {
            for (item in purchase.items) {
                val file = purchasedFile(listingId, item.id)
                if (file.isFile) out[item.id] = file
            }
        }
        return out
    }

    // ── Publishing ────────────────────────────────────────────────────────

    fun publish(
        context: Context,
        title: String,
        description: String,
        priceMinor: BigInteger,
        uris: List<Uri>,
    ): Result {
        if (!MeshMembership.isOnMeshnet()) {
            return Result(false, "Publishing needs an active Prism meshnet.")
        }
        if (title.isBlank()) return Result(false, "Give the series a name first.")
        if (priceMinor.signum() <= 0) return Result(false, "Set a price above zero PrismCoin.")
        if (uris.isEmpty()) return Result(false, "Choose at least one wallpaper.")
        if (uris.size > MAX_ITEMS) return Result(false, "A series can hold up to $MAX_ITEMS wallpapers.")
        val address = ModelPayments.address()
            ?: return Result(false, "A PrismCoin wallet is needed to receive payment. Set one up on the Wallet page.")
        val listingId = UUID.randomUUID().toString()
        val directory = File(publishedRoot(), listingId).apply { mkdirs() }
        val items = ArrayList<Item>()

        for (uri in uris) {
            val bitmap = decode(context, uri, 2_048) ?: return Result(false, "One of the selected photos could not be read.")
            val full = ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
                out.toByteArray()
            }
            val previewBitmap = scale(bitmap, 180)
            val previewBytes = ByteArrayOutputStream().use { out ->
                previewBitmap.compress(Bitmap.CompressFormat.JPEG, 34, out)
                out.toByteArray()
            }
            if (previewBitmap !== bitmap) previewBitmap.recycle()
            val itemId = UUID.randomUUID().toString().take(12)
            runCatching { File(directory, "$itemId.jpg").writeBytes(full) }
                .onFailure {
                    bitmap.recycle()
                    directory.deleteRecursively()
                    return Result(false, "The wallpaper could not be saved: ${it.message}")
                }
            items += Item(
                id = itemId,
                name = "Wallpaper ${items.size + 1}",
                bytes = full.size.toLong(),
                chunks = ceil(full.size.toDouble() / CHUNK_BYTES).toInt().coerceAtLeast(1),
                width = bitmap.width,
                height = bitmap.height,
                preview = android.util.Base64.encodeToString(previewBytes, android.util.Base64.NO_WRAP),
            )
            bitmap.recycle()
        }

        val listing = Listing(
            id = listingId,
            title = title.trim(),
            description = description.trim(),
            priceMinor = priceMinor,
            sellerAddress = address,
            sellerIp = runCatching { MeshTransport.localIp() }.getOrDefault(""),
            sellerName = runCatching { PrismPlatform.host.deviceName() }.getOrDefault("This device"),
            items = items,
            createdAt = System.currentTimeMillis(),
            mine = true,
        )
        savePublished(published() + listing)
        announceMine()
        return Result(true, "Published “${listing.title}”. It is now for sale on this meshnet.", listing)
    }

    private fun savePublished(listings: List<Listing>) {
        val array = JSONArray()
        listings.forEach { array.put(encodeListing(it)) }
        prefs().edit().putString(KEY_PUBLISHED, array.toString()).apply()
    }

    // ── Buying ────────────────────────────────────────────────────────────

    fun buy(listing: Listing): Result {
        if (listing.mine) return Result(false, "This series is already yours.")
        if (isOwned(listing.id)) return Result(false, "You already own this series.")
        if (listing.sellerAddress.isBlank()) return Result(false, "The seller did not include a payout address.")
        if (listing.priceMinor.signum() <= 0) return Result(false, "That listing has no valid price.")
        val buyer = ModelPayments.address()
            ?: return Result(false, "A PrismCoin wallet is needed to buy wallpapers.")
        val coin = CoinRegistry.bySymbol("PSC")
            ?: return Result(false, "PrismCoin is not registered on this device.")
        val seed = WalletVault.seed()
            ?: return Result(false, "The wallet is locked. Unlock it on the Wallet page first.")
        val account = runCatching { WalletVault.account(coin, seed) }.getOrNull()
            ?: return Result(false, "The PrismCoin account could not be derived.")
        PrismCoinNode.load()
        val chain = PrismCoinNode.chain
        if (chain.balanceOf(account.address) < listing.priceMinor) {
            return Result(false, "Not enough PrismCoin. This series costs ${formatPsc(listing.priceMinor)} PSC.")
        }
        val tx = PscTransaction(
            from = account.address,
            to = listing.sellerAddress,
            amount = listing.priceMinor,
            fee = BigInteger.ZERO,
            nonce = chain.nonceOf(account.address),
            publicKey = WalletCrypto.compressedPublicKey(account.privateKey),
            note = "Wallpaper series: ${listing.title}",
        ).sign(account.privateKey)
        when (val submitted = chain.submit(tx)) {
            is PscChain.TxResult.Rejected ->
                return Result(false, "The payment was rejected: ${submitted.reason}")
            else -> Unit
        }
        PrismCoinNode.broadcastTransaction(tx)
        PrismCoinNode.save()

        val purchase = Purchase(
            listingId = listing.id,
            title = listing.title,
            sellerAddress = listing.sellerAddress,
            sellerIp = listing.sellerIp,
            priceMinor = listing.priceMinor,
            purchasedAt = System.currentTimeMillis(),
            items = listing.items,
        )
        savePurchases(purchases() + purchase)
        return Result(
            true,
            "Payment sent. Owned “${listing.title}”; downloading its wallpapers now.",
            listing,
            purchase,
        )
    }

    private fun savePurchases(purchases: List<Purchase>) {
        val array = JSONArray()
        purchases.forEach { array.put(encodePurchase(it)) }
        prefs().edit().putString(KEY_PURCHASED, array.toString()).apply()
    }

    /**
     * Pulls the full walls for a paid series. Blocking; callers use a worker thread and report
     * progress through [onProgress]. A partial fetch is recorded so a later tap can continue
     * rather than paying again.
     */
    fun download(
        purchase: Purchase,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Boolean {
        val seller = purchase.sellerIp.ifBlank { return false }
        val all = ArrayList<String>()
        var done = 0
        var complete = true
        for (item in purchase.items) {
            val target = purchasedFile(purchase.listingId, item.id)
            target.parentFile?.mkdirs()
            if (target.isFile && target.length() > 0) {
                all += target.absolutePath
                done += item.chunks
                onProgress(done, purchase.items.sumOf { max(1, it.chunks) })
                continue
            }
            val buffer = ByteArrayOutputStream()
            var itemOk = true
            for (index in 0 until item.chunks) {
                val chunk = fetchChunk(seller, purchase.listingId, item.id, index)
                if (chunk == null) {
                    itemOk = false
                    complete = false
                    break
                }
                buffer.write(chunk)
                done++
                onProgress(done, purchase.items.sumOf { max(1, it.chunks) })
            }
            if (itemOk && buffer.size() > 0) {
                runCatching {
                    target.writeBytes(buffer.toByteArray())
                    all += target.absolutePath
                }.onFailure { complete = false }
            } else {
                complete = false
            }
        }

        val updated = purchase.copy(files = all)
        val existing = purchases().toMutableList()
        val index = existing.indexOfFirst { it.listingId == purchase.listingId }
        if (index >= 0) existing[index] = updated else existing += updated
        savePurchases(existing)
        return complete
    }

    private fun fetchChunk(peerIp: String, listingId: String, itemId: String, index: Int): ByteArray? {
        val rid = "$listingId:$itemId:$index:${UUID.randomUUID().toString().take(4)}"
        val latch = CountDownLatch(1)
        var encoded: String? = null
        pendingChunks[rid] = {
            encoded = it
            latch.countDown()
        }
        val body = JSONObject().apply {
            put("t", "get")
            put("listing", listingId)
            put("item", itemId)
            put("chunk", index)
            put("rid", rid)
        }
        MeshTransport.sendToPeer(peerIp, OPCODE_GET, body.toString())
        latch.await(5_000, TimeUnit.MILLISECONDS)
        pendingChunks.remove(rid)
        return runCatching {
            android.util.Base64.decode(encoded ?: return null, android.util.Base64.DEFAULT)
        }.getOrNull()
    }

    // ── The other side of the mesh ────────────────────────────────────────

    fun announceMine() {
        if (!MeshMembership.isOnMeshnet()) return
        for (listing in published()) {
            val body = JSONObject().apply { put("listing", encodeListing(listing)) }
            // A datagram has a hard ceiling. If a series has unusually detailed previews, trim
            // them from the tail rather than making the whole listing invisible to peers.
            var encoded = body.toString()
            if (encoded.toByteArray().size > ANNOUNCE_BUDGET) {
                val trimmed = listing.copy(items = listing.items.mapIndexed { index, item ->
                    if (index == 0) item else item.copy(preview = "")
                })
                encoded = JSONObject().apply { put("listing", encodeListing(trimmed)) }.toString()
            }
            runCatching { MeshTransport.announce(OPCODE_LISTING, encoded) }
        }
    }

    fun onListing(peerIp: String, payload: String) {
        val listing = runCatching {
            val json = JSONObject(payload)
            val objectValue = json.optJSONObject("listing") ?: return
            decodeListing(objectValue, mine = false)?.copy(sellerIp = peerIp)
        }.getOrNull() ?: return
        if (listing.id.isBlank() || listing.title.isBlank()) return
        if (listing.priceMinor.signum() <= 0 || listing.items.isEmpty()) return
        if (listing.sellerAddress.isBlank()) return
        remote[listing.id] = listing to System.currentTimeMillis()
    }

    fun onGet(peerIp: String, payload: String) {
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        if (json.optString("t") != "get") return
        val listingId = json.optString("listing")
        val itemId = json.optString("item")
        val index = json.optInt("chunk", -1)
        val rid = json.optString("rid")
        if (listingId.isBlank() || itemId.isBlank() || index < 0 || rid.isBlank()) return
        val listing = published().firstOrNull { it.id == listingId } ?: return
        if (listing.items.none { it.id == itemId }) return
        val file = publishedFile(listingId, itemId)
        if (!file.isFile) return
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        val from = index * CHUNK_BYTES
        if (from >= bytes.size) return
        val to = min(bytes.size, from + CHUNK_BYTES)
        val body = JSONObject().apply {
            put("t", "data")
            put("rid", rid)
            put("data", android.util.Base64.encodeToString(bytes.copyOfRange(from, to), android.util.Base64.NO_WRAP))
        }
        MeshTransport.sendToPeer(peerIp, OPCODE_DATA, body.toString())
    }

    fun onData(payload: String) {
        val json = runCatching { JSONObject(payload) }.getOrNull() ?: return
        if (json.optString("t") != "data") return
        pendingChunks.remove(json.optString("rid"))?.invoke(json.optString("data"))
    }

    // ── Persistence helpers ───────────────────────────────────────────────

    private fun encodeListing(listing: Listing): JSONObject = JSONObject().apply {
        put("id", listing.id)
        put("title", listing.title)
        put("description", listing.description)
        put("price", listing.priceMinor.toString())
        put("seller", listing.sellerAddress)
        put("sellerName", listing.sellerName)
        put("createdAt", listing.createdAt)
        val array = JSONArray()
        listing.items.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("bytes", item.bytes)
                put("chunks", item.chunks)
                put("w", item.width)
                put("h", item.height)
                put("preview", item.preview)
            })
        }
        put("items", array)
    }

    private fun decodeListing(value: JSONObject, mine: Boolean): Listing? {
        val id = value.optString("id")
        val title = value.optString("title")
        if (id.isBlank() || title.isBlank()) return null
        val price = runCatching { BigInteger(value.optString("price", "0")) }.getOrNull() ?: return null
        val items = value.optJSONArray("items")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val itemId = item.optString("id")
                if (itemId.isBlank()) return@mapNotNull null
                Item(
                    id = itemId,
                    name = item.optString("name", "Wallpaper"),
                    bytes = item.optLong("bytes", 0L),
                    chunks = item.optInt("chunks", 0).coerceAtLeast(1),
                    width = item.optInt("w", 0),
                    height = item.optInt("h", 0),
                    preview = item.optString("preview"),
                )
            }
        } ?: emptyList()
        if (items.isEmpty()) return null
        return Listing(
            id = id,
            title = title,
            description = value.optString("description"),
            priceMinor = price,
            sellerAddress = value.optString("seller"),
            sellerIp = if (mine) runCatching { MeshTransport.localIp() }.getOrDefault("") else "",
            sellerName = value.optString("sellerName", "Prism user"),
            items = items,
            createdAt = value.optLong("createdAt", 0L),
            mine = mine,
        )
    }

    private fun encodePurchase(purchase: Purchase): JSONObject = JSONObject().apply {
        put("listingId", purchase.listingId)
        put("title", purchase.title)
        put("seller", purchase.sellerAddress)
        put("sellerIp", purchase.sellerIp)
        put("price", purchase.priceMinor.toString())
        put("purchasedAt", purchase.purchasedAt)
        val items = JSONArray()
        purchase.items.forEach { item ->
            items.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("bytes", item.bytes)
                put("chunks", item.chunks)
                put("w", item.width)
                put("h", item.height)
                put("preview", item.preview)
            })
        }
        put("items", items)
        val files = JSONArray()
        purchase.files.forEach { files.put(it) }
        put("files", files)
    }

    private fun decodePurchase(value: JSONObject): Purchase? {
        val listingId = value.optString("listingId")
        val title = value.optString("title")
        if (listingId.isBlank() || title.isBlank()) return null
        val items = value.optJSONArray("items")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val itemId = item.optString("id")
                if (itemId.isBlank()) return@mapNotNull null
                Item(
                    itemId, item.optString("name", "Wallpaper"), item.optLong("bytes"),
                    item.optInt("chunks", 1).coerceAtLeast(1),
                    item.optInt("w"), item.optInt("h"), item.optString("preview"),
                )
            }
        } ?: emptyList()
        val files = value.optJSONArray("files")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
        } ?: emptyList()
        return Purchase(
            listingId = listingId,
            title = title,
            sellerAddress = value.optString("seller"),
            sellerIp = value.optString("sellerIp"),
            priceMinor = runCatching { BigInteger(value.optString("price", "0")) }
                .getOrDefault(BigInteger.ZERO),
            purchasedAt = value.optLong("purchasedAt"),
            items = items,
            files = files,
        )
    }

    // ── Image helpers ─────────────────────────────────────────────────────

    fun parsePsc(text: String): BigInteger? {
        val cleaned = text.trim().removePrefix("PSC").trim()
        if (cleaned.isEmpty()) return null
        val parts = cleaned.split('.')
        if (parts.size > 2) return null
        val whole = parts[0].ifBlank { "0" }.toBigIntegerOrNull() ?: return null
        if (whole.signum() < 0) return null
        val fraction = (parts.getOrNull(1) ?: "").padEnd(8, '0').take(8)
        val fractional = fraction.toBigIntegerOrNull() ?: return null
        return whole.multiply(BigInteger.TEN.pow(8)).add(fractional)
    }

    fun formatPsc(minor: BigInteger): String {
        val unit = BigInteger.TEN.pow(8)
        val whole = minor / unit
        val fraction = (minor % unit).toString().padStart(8, '0').trimEnd('0')
        return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
    }

    private fun decode(context: Context, uri: Uri, maxEdge: Int): Bitmap? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(stream, null, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxEdge && bounds.outHeight / (sample * 2) >= maxEdge) {
                sample *= 2
            }
            context.contentResolver.openInputStream(uri)?.use { second ->
                BitmapFactory.decodeStream(
                    second, null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    },
                )
            }
        }
    }.getOrNull()

    fun scale(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val ratio = min(maxEdge.toDouble() / bitmap.width, maxEdge.toDouble() / bitmap.height)
        if (ratio >= 1.0) return bitmap
        return Bitmap.createScaledBitmap(
            bitmap,
            max(1, (bitmap.width * ratio).toInt()),
            max(1, (bitmap.height * ratio).toInt()),
            true,
        )
    }

    fun decodeFile(file: File, maxEdge: Int = 1_600): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxEdge && bounds.outHeight / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }.getOrNull()

    fun decodeBase64(value: String): Bitmap? = runCatching {
        val bytes = android.util.Base64.decode(value, android.util.Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    fun deletePublished(listingId: String) {
        val rest = published().filterNot { it.id == listingId }
        savePublished(rest)
        runCatching { File(publishedRoot(), listingId).deleteRecursively() }
    }
}
