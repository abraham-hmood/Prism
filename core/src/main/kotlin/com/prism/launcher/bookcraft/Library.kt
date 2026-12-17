package com.prism.launcher.bookcraft

import com.prism.core.PrismPlatform
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.*
import java.util.*
import java.util.zip.ZipFile
import kotlinx.coroutines.flow.MutableStateFlow

data class Book(val dir: File, val title: String, val author: String, val count: Int,
                val series: Boolean = false, val chapter: Boolean = false, val read: Boolean = false) {
    fun markRead() {
        if (chapter && !read && File(dir, "read").createNewFile()) Library.revision.value++
    }
    fun page(i: Int) = if (chapter) File(dir,"$i.img") else File(dir, "$i.txt").takeIf { it.exists() } ?: File(dir, "$i.png")
    val cover get() = if (chapter) page(1) else if (series) File(dir,"cover.img") else File(dir, "cover.png").takeIf { it.exists() }
}

class Draft(val dir: File, var title: String, var author: String = "Unknown author") {
    var count = 0
    fun next(ext: String = "png") = File(dir, "${++count}.$ext")
    fun text(value: String) {
        var start = 0
        while (start < value.length) {
            while (start < value.length && value[start].isWhitespace()) start++
            if (start == value.length) break
            var end = minOf(start+850,value.length)
            if (end < value.length) {
                end = (end downTo start+500).firstOrNull { value[it].isWhitespace() } ?: end
                if (value[end].isLowSurrogate()) end--
            }
            next("txt").writeText(value.substring(start,end))
            start = end
        }
    }
    fun picture(bytes: ByteArray, coverOnly: Boolean = false) {
        val image = PrismPlatform.images.decode(bytes, 2000) ?: return
        if (coverOnly || count == 0) check(PrismPlatform.images.encodePng(image, File(dir,"cover.png")))
        if (!coverOnly) check(PrismPlatform.images.encodePng(image, next()))
    }
}

data class CbzSource(val path: String, val open: () -> InputStream)
data class CbzImport(val book: Book, val skipped: List<String>)

object Library {
    val formats = "epub fb2 cbz txtz htmlz txt html htm xhtml md markdown docx odt pdf".split(" ")
    val revision = MutableStateFlow(0L)
    private val root get() = File(PrismPlatform.host.dataDir(), "bookcraft").apply { mkdirs() }
    private fun readBook(dir: File) =
        runCatching {
            DataInputStream(File(dir,"book").inputStream()).use { Book(dir,it.readUTF(),it.readUTF(),it.readInt(), File(dir,"chapters").isDirectory) }
        }.getOrNull()
    fun books() = root.listFiles().orEmpty().mapNotNull(::readBook).sortedByDescending { it.dir.lastModified() }

    private val numbers = Regex("[0-9]+")
    private fun order(name: String) = numbers.replace(name.lowercase()) { it.value.padStart(16, '0') }
    private val pictures = setOf("png", "jpg", "jpeg", "webp", "gif")

    private fun copyImage(input: InputStream, target: File, limit: Long) {
        val header = ByteArray(12)
        DataInputStream(input).readFully(header)
        val size = header.size
        val signature = String(header, Charsets.ISO_8859_1)
        require(signature.startsWith("\u00ff\u00d8\u00ff") ||
            signature.startsWith("\u0089PNG") || signature.startsWith("GIF8") ||
            (signature.startsWith("RIFF") && signature.endsWith("WEBP"))) { "Invalid comic image" }
        target.outputStream().buffered().use { output ->
            output.write(header, 0, size)
            val buffer = ByteArray(32768)
            var left = limit - size
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                require(n <= left) { "Image is too large" }
                output.write(buffer, 0, n)
                left -= n
            }
        }
    }

    fun importCbzFolder(title: String, sources: List<CbzSource>): CbzImport {
        val files = sources.filter { it.path.endsWith(".cbz", true) }.sortedBy { order(it.path) }
        require(files.isNotEmpty()) { "No CBZ files found in this folder." }
        val skipped = mutableListOf<String>()
        val book = save(title) {
            val chapters = File(dir, "chapters").apply { check(mkdir()) }
            for (source in files) {
                val chapter = File(chapters, (count + 1).toString())
                check(chapter.mkdir())
                val archive = File(chapter, "archive")
                try {
                    source.open().use { input -> archive.outputStream().use { input.copyTo(it) } }
                    val pages = ZipFile(archive).use { zip ->
                        val entries = zip.entries().asSequence().filter {
                            !it.isDirectory && it.name.substringAfterLast('.').lowercase() in pictures &&
                                !it.name.startsWith("__MACOSX/") && !it.name.substringAfterLast('/').startsWith("._")
                        }.sortedBy { order(it.name) }.toList()
                        require(entries.isNotEmpty())
                        var remaining = 256_000_000L
                        entries.forEachIndexed { index, entry ->
                            require(entry.size in 1..minOf(24_000_000L, remaining))
                            remaining -= entry.size
                            // Preserve compressed page data. Never use archive paths as filenames.
                            zip.getInputStream(entry).use { input ->
                                copyImage(input, File(chapter, "${index+1}.img"), entry.size)
                            }
                        }
                        entries.size
                    }
                    DataOutputStream(File(chapter, "book").outputStream()).use {
                        it.writeUTF(source.path.substringBeforeLast('.'))
                        it.writeUTF("$pages pages")
                        it.writeInt(pages)
                    }
                    count++
                } catch (e: Exception) {
                    if (e !is IOException && e !is IllegalArgumentException) throw e
                    chapter.deleteRecursively()
                    skipped.add(source.path)
                } finally { archive.delete() }
            }
            require(count > 0) { "No readable CBZ chapters found." }
            author = if (count == 1) "1 chapter" else "$count chapters"
            val cover = File(dir, "cover.img")
            val supplied = sources.firstOrNull {
                it.path.substringBeforeLast('.').equals("cover", true) && it.path.substringAfterLast('.').lowercase() in pictures
            }
            if (supplied != null) runCatching {
                supplied.open().use { copyImage(it, cover, 24_000_000L) }
            }.onFailure { cover.delete() }
            if (cover.length() == 0L) File(chapters, "1/1.img").copyTo(cover, overwrite = true)
        }
        return CbzImport(book, skipped)
    }

    fun chapters(series: Book): List<Book> {
        require(series.series)
        return (1..series.count).mapNotNull { number ->
            val dir = File(series.dir, "chapters/$number")
            readBook(dir)?.copy(chapter = true, read = File(dir, "read").exists())
        }
    }

    fun save(title: String, build: Draft.() -> Unit): Book {
        val dir = File(root, UUID.randomUUID().toString())
        check(dir.mkdir())
        try {
            val draft = Draft(dir,title).apply(build)
            require(draft.count > 0) { "No readable pages found. Check the file format or DRM." }
            val meta = File(dir,"pending")
            DataOutputStream(meta.outputStream()).use {
                it.writeUTF(draft.title)
                it.writeUTF(draft.author)
                it.writeInt(draft.count)
            }
            check(meta.renameTo(File(dir,"book")))
            revision.value++
            return Book(dir,draft.title,draft.author,draft.count, File(dir,"chapters").isDirectory)
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    fun importBook(name: String, input: InputStream, pdf: Draft.(File) -> Unit) =
        save(name.substringBeforeLast('.')) {
            val ext = name.substringAfterLast('.').lowercase()
            require(ext in formats) { "Supported formats: ${formats.joinToString()}" }
            val src = File(dir,"source")
            src.outputStream().use { input.copyTo(it) }
            when (ext) {
                "pdf" -> pdf(src)
                "epub","txtz","htmlz","cbz","docx","odt" -> archive(src,ext)
                else -> {
                    require(src.length() <= 16_000_000) { "Text file too large" }
                    val raw = src.readText().removePrefix("\uFEFF")
                    when (ext) {
                        "html","htm","xhtml" -> {
                            val doc = Jsoup.parse(raw)
                            doc.title().takeIf(String::isNotBlank)?.let { title = it }
                            doc.selectFirst("meta[name=author]")?.let { author = it.attr("content") }
                            text(doc.body().wholeText())
                        }
                        "fb2" -> {
                            val doc = Jsoup.parse(raw,"",Parser.xmlParser())
                            doc.selectFirst("book-title")?.let { title = it.text() }
                            doc.selectFirst("title-info author")?.let { author = it.children().eachText().joinToString(" ") }
                            doc.selectFirst("coverpage image")?.let { tag ->
                                val id = tag.attributes().firstOrNull { it.key.endsWith("href") }?.value?.removePrefix("#")
                                doc.select("binary").firstOrNull { it.id() == id }?.let {
                                    picture(Base64.getMimeDecoder().decode(it.text()),true)
                                }
                            }
                            text(doc.select("body p").eachText().joinToString("\n\n"))
                        }
                        else -> raw.split('\u000c').forEach { text(it) }
                    }
                }
            }
            src.delete()
        }

    private fun Draft.archive(src: File, ext: String) = ZipFile(src).use { zip ->
        var remaining = 256_000_000L
        fun bytes(path: String): ByteArray {
            val entry = requireNotNull(zip.getEntry(path)) { "Missing book entry: $path" }
            require(entry.size in 0..minOf(remaining,24_000_000L)) { "Book entry too large" }
            remaining -= entry.size
            return zip.getInputStream(entry).use { stream ->
                ByteArray(entry.size.toInt()).also { DataInputStream(stream).readFully(it) }
            }
        }
        fun xml(path: String) = Jsoup.parse(bytes(path).toString(Charsets.UTF_8),"",Parser.xmlParser())
        fun metadata(path: String) {
            if (zip.getEntry(path) == null) return
            val doc = xml(path)
            doc.selectFirst("dc|title")?.let { title = it.text() }
            doc.selectFirst("dc|creator")?.let { author = it.text() }
        }
        when (ext) {
            "txtz","htmlz" -> {
                zip.entries().asSequence().map { it.name }.sorted().filter {
                    val suffix = it.substringAfterLast('.').lowercase()
                    if (ext=="txtz") suffix=="txt" else suffix in listOf("html","htm","xhtml")
                }.forEach {
                    val raw = bytes(it).toString(Charsets.UTF_8)
                    text(if (ext=="txtz") raw else Jsoup.parse(raw).body().wholeText())
                }
            }
            "cbz" -> zip.entries().asSequence().map { it.name }
                .filter { it.substringAfterLast('.').lowercase() in listOf("jpg","jpeg","png","webp","gif") }
                .sortedBy { Regex("\\d+").replace(it) { n -> n.value.padStart(12,'0') } }
                .forEach { picture(bytes(it)) }
            "docx","odt" -> {
                val word = ext == "docx"
                metadata(if (word) "docProps/core.xml" else "meta.xml")
                val doc = xml(if (word) "word/document.xml" else "content.xml")
                text(doc.select(if (word) "w|p" else "text|p, text|h").eachText().joinToString("\n\n"))
            }
            else -> {
                val path = requireNotNull(xml("META-INF/container.xml").selectFirst("rootfile")).attr("full-path")
                metadata(path)
                val opf = xml(path)
                fun resolve(base: String, link: String) = File(File(base).parentFile,
                    java.net.URLDecoder.decode(link.substringBefore('#').replace("+","%2B"),"UTF-8"))
                    .normalize().invariantSeparatorsPath
                val items = opf.select("item").associateBy { it.id() }
                val cover = opf.selectFirst("item[properties~=cover-image]")
                    ?: opf.selectFirst("meta[name=cover]")?.attr("content")?.let { items[it] }
                cover?.let { picture(bytes(resolve(path,it.attr("href"))),true) }
                opf.select("itemref").forEach { ref ->
                    val item = items[ref.attr("idref")] ?: return@forEach
                    val chapter = resolve(path,item.attr("href"))
                    val body = Jsoup.parse(bytes(chapter).toString(Charsets.UTF_8)).body()
                    body.select("img, image").forEach { img ->
                        val link = img.attr("src").ifBlank { img.attr("xlink:href") }
                        val key = resolve(chapter,link)
                        if (zip.getEntry(key) != null) picture(bytes(key))
                    }
                    text(body.wholeText())
                }
            }
        }
    }
}
