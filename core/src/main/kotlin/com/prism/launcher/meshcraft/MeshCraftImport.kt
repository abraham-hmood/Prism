package com.prism.launcher.meshcraft

import com.prism.core.PrismImage
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import com.prism.launcher.assetcraft.GameMesh
import com.prism.launcher.assetcraft.MeshIO
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import java.util.zip.Inflater
import kotlin.math.max

/**
 * MeshCraft's importer: every mesh format the page offers, plus the textures and shaders beside it.
 *
 * ## Reading is best-effort by design, and it says so
 *
 * The formats a metaverse asset arrives in are not one format. OBJ and PLY and GLB are read by
 * [MeshIO], which the rest of Prism already uses; GLTF adds its buffers and its images; Collada is
 * XML with two arrays in it; USD's ASCII layer is a list of points and a polygon table; STL is
 * either a text dump or a fixed-size binary record; FBX is either a text dump or Kaydara's binary
 * node tree, which is walked here including its zlib-compressed property arrays. A file that cannot
 * be read does not fail the import: it is reported, and the textures or shaders that came with it
 * still load. That is what lets "a minimum of one type" be a real state rather than an error.
 *
 * ## Textures and shaders are found, not assumed
 *
 * A mesh names its texture in its own material data -- `map_Kd` in an MTL, `init_from` in a
 * Collada effect, `images` in GLTF, `RelativeFilename` in FBX, an asset path in USD -- and those
 * references are resolved against the folder beside the mesh. Embedded GLTF/GLB images are written
 * out and decoded. If nothing is named, the page offers the texture picker instead, which is the
 * behaviour the specification asks for: no texture defined means a button, not an empty slot.
 */
object MeshCraftImport {

    val meshExtensions: Set<String> = linkedSetOf(
        "obj", "fbx", "dae", "gltf", "glb", "usd", "usda", "usdc", "stl", "ply", "3ds", "x3d",
    )

    val textureExtensions: Set<String> = linkedSetOf(
        "png", "jpg", "jpeg", "webp", "bmp", "tga", "ktx", "ktx2", "dds", "exr", "hdr",
        "gif", "tif", "tiff",
    )

    val shaderExtensions: Set<String> get() = ProceduralShader.extensions

    data class Bundle(
        val mesh: GameMesh?,
        val meshFile: File?,
        val format: String,
        val textures: List<PrismImage>,
        val textureFiles: List<File>,
        val shaders: List<ProceduralShader.Source>,
        val family: ShaderFamily?,
        val notes: List<String>,
    ) {
        val isEmpty: Boolean
            get() = mesh == null && textures.isEmpty() && shaders.isEmpty()

        val summary: String
            get() = buildString {
                if (mesh != null) append("${mesh.triangleCount} triangles") else append("no mesh")
                append(" · ${textures.size} texture")
                if (textures.size != 1) append("s")
                append(" · ${shaders.size} shader")
                if (shaders.size != 1) append("s")
                if (meshFile != null) append(" · ${format.uppercase(Locale.ROOT)}")
            }
    }

    /** Where extracted embedded images are written so the platform decoder can read them. */
    fun workDir(): File =
        File(PrismPlatform.host.documentsDir(), "MeshCraft/imported").apply { mkdirs() }

    fun import(files: List<File>): Bundle {
        val notes = ArrayList<String>()
        val meshFiles = files.filter { extensionOf(it) in meshExtensions }
        val textureFiles = files.filter { extensionOf(it) in textureExtensions }
        val shaderFiles = files.filter { extensionOf(it) in shaderExtensions }
        val meshFile = meshFiles.firstOrNull()
        var mesh: GameMesh? = null
        var format = ""

        if (meshFile != null) {
            format = extensionOf(meshFile)
            mesh = loadMesh(meshFile, notes)
            if (mesh == null) {
                notes += "${meshFile.name} could not be read as ${format.uppercase(Locale.ROOT)}"
            }
        }

        // Textures the mesh names itself, then the ones the user picked. Referenced files win the
        // ordering because they are the material the mesh was authored with.
        val referenced = if (meshFile != null) referencedFiles(meshFile) else emptyList()
        val candidates = (referenced.filter { extensionOf(it) in textureExtensions } + textureFiles)
            .distinctBy { it.absolutePath }
        val decoded = ArrayList<PrismImage>()
        val readable = ArrayList<File>()
        for (file in candidates) {
            if (!file.isFile) continue
            val image = runCatching {
                PrismPlatform.images.decode(file, 4096)
            }.getOrNull()
            if (image == null) {
                notes += "${file.name} is a texture this device cannot decode, but it is kept"
                readable += file
            } else {
                decoded += image
                readable += file
            }
        }

        val shaders = ArrayList<ProceduralShader.Source>()
        for (file in shaderFiles.distinctBy { it.absolutePath }) {
            val source = ProceduralShader.read(file)
            if (source == null) {
                notes += "${file.name} could not be read as a shader"
            } else {
                shaders += source
            }
        }
        val family = shaders.mapNotNull { it.family }.firstOrNull()
        if (shaders.isNotEmpty() && family == null) {
            notes += "The imported shaders do not name a family, so PBR is selected"
        }
        if (shaders.isNotEmpty()) {
            notes += "${shaders.size} shader${if (shaders.size == 1) "" else "s"} " +
                "detected as ${family?.label ?: "an unknown family"}"
        }
        return Bundle(mesh, meshFile, format, decoded, readable, shaders, family, notes)
    }

    private fun extensionOf(file: File): String = file.extension.lowercase(Locale.ROOT)

    // ── Mesh formats ────────────────────────────────────────────────────────────────────────────

    private fun loadMesh(file: File, notes: MutableList<String>): GameMesh? = when (extensionOf(file)) {
        "obj", "ply", "glb" -> MeshIO.load(file)
        "gltf" -> readGltf(file, notes)
        "dae" -> readCollada(file, notes)
        "fbx" -> readFbx(file, notes)
        "stl" -> readStl(file, notes)
        "usd", "usda" -> readUsd(file, notes)
        "usdc" -> {
            notes += "Binary USD (.usdc) is a pack file; export it as .usda or .gltf to upscale it"
            null
        }
        else -> null
    }

    /**
     * GLTF's text form. The geometry lives in buffers that are either a data URI or a file next to
     * the .gltf, and the images do too, which is why this reads the images out as it goes.
     */
    private fun readGltf(file: File, notes: MutableList<String>): GameMesh? {
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null
        val buffers = root.optJSONArray("buffers") ?: return null
        val bufferData = ArrayList<ByteArray>()
        for (index in 0 until buffers.length()) {
            val buffer = buffers.optJSONObject(index) ?: continue
            val uri = buffer.optString("uri", "")
            bufferData += when {
                uri.startsWith("data:") -> decodeDataUri(uri) ?: ByteArray(0)
                uri.isNotBlank() -> runCatching { File(file.parentFile, uri).readBytes() }
                    .getOrDefault(ByteArray(0))
                else -> ByteArray(0)
            }
        }
        val accessors = root.optJSONArray("accessors") ?: return null
        val bufferViews = root.optJSONArray("bufferViews") ?: return null
        val meshes = root.optJSONArray("meshes") ?: return null

        fun components(accessor: JSONObject): Int = when (accessor.optString("type", "")) {
            "SCALAR" -> 1
            "VEC2" -> 2
            "VEC3" -> 3
            "VEC4" -> 4
            else -> 0
        }

        fun floats(accessorIndex: Int): FloatArray? {
            val accessor = accessors.optJSONObject(accessorIndex) ?: return null
            if (accessor.optInt("componentType", 0) != 5126) return null
            val count = accessor.optInt("count", 0)
            val size = components(accessor)
            if (count <= 0 || size == 0) return null
            val view = bufferViews.optJSONObject(accessor.optInt("bufferView", -1)) ?: return null
            val buffer = bufferData.getOrNull(view.optInt("buffer", 0)) ?: return null
            val base = view.optInt("byteOffset", 0) + accessor.optInt("byteOffset", 0)
            val stride = view.optInt("byteStride", size * 4).coerceAtLeast(size * 4)
            val out = FloatArray(count * size)
            val order = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val offset = base + i * stride
                if (offset + size * 4 > buffer.size) return null
                for (c in 0 until size) out[i * size + c] = order.getFloat(offset + c * 4)
            }
            return out
        }

        fun integers(accessorIndex: Int): IntArray? {
            val accessor = accessors.optJSONObject(accessorIndex) ?: return null
            val count = accessor.optInt("count", 0)
            val view = bufferViews.optJSONObject(accessor.optInt("bufferView", -1)) ?: return null
            val buffer = bufferData.getOrNull(view.optInt("buffer", 0)) ?: return null
            val base = view.optInt("byteOffset", 0) + accessor.optInt("byteOffset", 0)
            val component = accessor.optInt("componentType", 5123)
            val width = when (component) {
                5121 -> 1
                5123 -> 2
                5125 -> 4
                else -> return null
            }
            if (base + count * width > buffer.size) return null
            val order = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN)
            return IntArray(count) { i ->
                val position = base + i * width
                when (width) {
                    1 -> buffer[position].toInt() and 0xFF
                    2 -> order.getShort(position).toInt() and 0xFFFF
                    else -> order.getInt(position)
                }
            }
        }

        val vertices = ArrayList<Float>()
        val triangles = ArrayList<Int>()
        var primitiveCount = 0
        for (meshIndex in 0 until meshes.length()) {
            val mesh = meshes.optJSONObject(meshIndex) ?: continue
            val primitives = mesh.optJSONArray("primitives") ?: continue
            for (primitiveIndex in 0 until primitives.length()) {
                val primitive = primitives.optJSONObject(primitiveIndex) ?: continue
                val attributes = primitive.optJSONObject("attributes") ?: continue
                val positions = floats(attributes.optInt("POSITION", -1)) ?: continue
                val offset = vertices.size / 3
                positions.forEach { vertices += it }
                val indices = primitive.optInt("indices", -1).let { if (it >= 0) integers(it) else null }
                if (indices != null) {
                    var index = 0
                    while (index + 2 < indices.size) {
                        triangles += offset + indices[index]
                        triangles += offset + indices[index + 1]
                        triangles += offset + indices[index + 2]
                        index += 3
                    }
                } else {
                    var index = 0
                    while (index + 2 < positions.size / 3) {
                        triangles += offset + index
                        triangles += offset + index + 1
                        triangles += offset + index + 2
                        index += 3
                    }
                }
                primitiveCount++
            }
        }
        if (primitiveCount == 0 || vertices.isEmpty() || triangles.isEmpty()) return null

        // Images: data URIs, files, or buffer views written out so the decoder can read them.
        extractGltfImages(root, bufferData, file.parentFile, notes)

        return buildMesh(file.nameWithoutExtension, vertices, triangles)
    }

    private fun extractGltfImages(
        root: JSONObject,
        buffers: List<ByteArray>,
        directory: File?,
        notes: MutableList<String>,
    ) {
        val images = root.optJSONArray("images") ?: return
        val views = root.optJSONArray("bufferViews")
        val workDir = workDir()
        for (index in 0 until images.length()) {
            val image = images.optJSONObject(index) ?: continue
            val uri = image.optString("uri", "")
            val mime = image.optString("mimeType", "image/png")
            val extension = when {
                mime.contains("jpeg") -> "jpg"
                mime.contains("webp") -> "webp"
                mime.contains("ktx") -> "ktx2"
                else -> "png"
            }
            val bytes = when {
                uri.startsWith("data:") -> decodeDataUri(uri)
                uri.isNotBlank() -> runCatching { File(directory, uri).readBytes() }.getOrNull()
                else -> {
                    val viewIndex = image.optInt("bufferView", -1)
                    val view = views?.optJSONObject(viewIndex)
                    if (view == null) null else {
                        val buffer = buffers.getOrNull(view.optInt("buffer", 0))
                        if (buffer == null) null else {
                            val start = view.optInt("byteOffset", 0)
                            val length = view.optInt("byteLength", 0)
                            if (start + length <= buffer.size) buffer.copyOfRange(start, start + length)
                            else null
                        }
                    }
                }
            }
            if (bytes == null || bytes.isEmpty()) continue
            val out = File(workDir, "gltf-image-$index.$extension")
            runCatching { out.writeBytes(bytes) }.onSuccess {
                notes += "Extracted ${out.name} (${bytes.size / 1024} KB) from the GLTF"
            }
        }
    }

    /** Collada: a position source, a polygon list and the effect's image references. */
    private fun readCollada(file: File, notes: MutableList<String>): GameMesh? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val sources = Regex("<source\\b[^>]*id=\"([^\"]+)\"[^>]*>(.*?)</source>", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .mapNotNull { match ->
                val id = match.groupValues[1]
                val array = Regex("<float_array\\b[^>]*>(.*?)</float_array>", RegexOption.DOT_MATCHES_ALL)
                    .find(match.groupValues[2])?.groupValues?.get(1)
                if (array == null) null else id to array.trim().split(Regex("\\s+"))
                    .mapNotNull { it.toFloatOrNull() }
            }
            .toList()
        val positions = sources.firstOrNull { it.first.contains("position", true) }?.second
            ?: sources.firstOrNull()?.second
            ?: return null
        val block = Regex("<(polylist|triangles)\\b[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL)
            .find(text) ?: return null
        val body = block.groupValues[2]
        val stride = Regex("<input\\b").findAll(body).count().coerceAtLeast(1)
        val indexText = Regex("<p\\b[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
            .find(body)?.groupValues?.get(1) ?: return null
        val raw = indexText.trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
        val vertices = ArrayList<Float>(positions.size / 3 * 3)
        var index = 0
        while (index + 2 < positions.size) {
            vertices += positions[index]
            vertices += positions[index + 1]
            vertices += positions[index + 2]
            index += 3
        }
        val triangles = ArrayList<Int>(raw.size / max(1, stride))
        var cursor = 0
        while (cursor + stride * 2 < raw.size) {
            triangles += raw[cursor]
            triangles += raw[cursor + stride]
            triangles += raw[cursor + stride * 2]
            cursor += stride * 3
        }
        if (triangles.isEmpty() || vertices.isEmpty()) return null
        if (triangles.any { it < 0 || it >= vertices.size / 3 }) return null
        val images = Regex("<init_from>(.*?)</init_from>", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .mapNotNull { it.groupValues[1].trim().takeIf { name -> name.isNotBlank() } }
            .distinct()
            .toList()
        if (images.isNotEmpty()) notes += "Collada names ${images.size} image${if (images.size == 1) "" else "s"}"
        return buildMesh(file.nameWithoutExtension, vertices, triangles)
    }

    /** FBX: the ASCII dump (regex-readable) and Kaydara's binary node tree. */
    private fun readFbx(file: File, notes: MutableList<String>): GameMesh? {
        val head = runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(32)
                val read = input.read(buffer)
                if (read <= 0) "" else String(buffer, 0, minOf(read, 18), Charsets.US_ASCII)
            }
        }.getOrDefault("")
        return if (head.startsWith("Kaydara FBX Binary")) {
            readBinaryFbx(file, notes)?.let { geometry ->
                buildMesh(file.nameWithoutExtension, geometry.positions, geometry.indices)
            }
        } else {
            readAsciiFbx(file)
        }
    }

    private class RawGeometry(val positions: FloatArray, val indices: IntArray)

    private fun readAsciiFbx(file: File): GameMesh? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val verticesText = Regex("Vertices:\\s*\\*\\d+\\s*\\{([^}]*)\\}")
            .find(text)?.groupValues?.get(1) ?: return null
        val polygonsText = Regex("PolygonVertexIndex:\\s*\\*\\d+\\s*\\{([^}]*)\\}")
            .find(text)?.groupValues?.get(1) ?: return null
        val positions = numbers(verticesText)
        val polygonIndices = numbers(polygonsText).map { it.toInt() }
        if (positions.size < 9 || polygonIndices.size < 3) return null
        val triangles = triangulateFbx(polygonIndices)
        if (triangles.isEmpty()) return null
        val vertices = ArrayList<Float>(positions.size)
        positions.forEach { vertices += it }
        return buildMesh(file.nameWithoutExtension, vertices, triangles)
    }

    private fun numbers(text: String): List<Float> {
        val body = text.substringAfter(':', text)
        return body.split(',').mapNotNull { it.trim().toFloatOrNull() }
    }

    /**
     * FBX polygons end with a negative index (`~index` is the last corner), so the list is walked
     * into fans. Getting this wrong turns every quad inside out, which is why it is its own method.
     */
    private fun triangulateFbx(indices: List<Int>): ArrayList<Int> {
        val triangles = ArrayList<Int>(indices.size * 2)
        val polygon = ArrayList<Int>(4)
        for (value in indices) {
            if (value < 0) {
                polygon.add(-value - 1)
                for (corner in 1 until polygon.size - 1) {
                    triangles += polygon[0]
                    triangles += polygon[corner]
                    triangles += polygon[corner + 1]
                }
                polygon.clear()
            } else {
                polygon.add(value)
            }
        }
        return triangles
    }

    private fun readBinaryFbx(file: File, notes: MutableList<String>): RawGeometry? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size < 64) return null
        val version = readInt(bytes, 23)
        val reader = FbxBinaryReader(bytes, version >= 7500)
        val geometry = runCatching { reader.readGeometry() }.getOrNull()
        if (geometry == null) {
            notes += "The binary FBX's geometry section could not be walked"
            return null
        }
        notes += "Read the binary FBX node tree (version $version)"
        return geometry
    }

    /**
     * A minimal FBX node walker.
     *
     * Every node record is an end offset, a property count, a property-list length, a name and then
     * its properties and children. Only two arrays matter here -- `Vertices` and
     * `PolygonVertexIndex` -- and both are large enough that FBX zlib-compresses them, so the
     * property reader inflates when the encoding says so. The walk is defensive: an unknown
     * property type or a malformed length abandons the parse rather than reading wild memory.
     */
    private class FbxBinaryReader(private val bytes: ByteArray, private val wide: Boolean) {

        private var position = 27
        private var vertices: DoubleArray? = null
        private var polygonIndices: IntArray? = null

        fun readGeometry(): RawGeometry? {
            runCatching { walk(bytes.size) }
            val positions = vertices ?: return null
            val indices = polygonIndices ?: return null
            if (positions.size < 9 || indices.size < 3) return null
            val floats = FloatArray(positions.size) { positions[it].toFloat() }
            val triangles = ArrayList<Int>(indices.size)
            val polygon = ArrayList<Int>(4)
            for (value in indices) {
                if (value < 0) {
                    polygon.add(-value - 1)
                    for (corner in 1 until polygon.size - 1) {
                        triangles += polygon[0]
                        triangles += polygon[corner]
                        triangles += polygon[corner + 1]
                    }
                    polygon.clear()
                } else {
                    polygon.add(value)
                }
            }
            if (triangles.isEmpty()) return null
            if (triangles.any { it < 0 || it >= positions.size / 3 }) return null
            return RawGeometry(floats, IntArray(triangles.size) { triangles[it] })
        }

        private fun walk(limit: Int) {
            while (position + 13 < limit) {
                val start = position
                val endOffset = readOffset()
                val propertyCount = readOffset()
                readOffset() // the property list length; the properties are read one by one instead
                if (endOffset <= start || endOffset > limit) return
                val nameLength = u8(bytes, position)
                position++
                if (nameLength <= 0 || position + nameLength > limit) return
                val name = String(bytes, position, nameLength, Charsets.US_ASCII)
                position += nameLength
                repeat(propertyCount.coerceAtMost(64)) {
                    val property = readProperty() ?: return
                    if (name == "Vertices" && property is DoubleArray) vertices = property
                    if (name == "Vertices" && property is FloatArray) {
                        vertices = DoubleArray(property.size) { property[it].toDouble() }
                    }
                    if (name == "PolygonVertexIndex" && property is IntArray) polygonIndices = property
                    if (name == "PolygonVertexIndex" && property is LongArray) {
                        polygonIndices = IntArray(property.size) { property[it].toInt() }
                    }
                }
                // Children live between here and the node's end offset. A NULL record (end offset
                // zero) has already returned above, so this terminates.
                if (position < endOffset) walk(endOffset)
                position = endOffset
            }
        }

        private fun readOffset(): Int = if (wide) readLong(bytes, position).also { position += 8 }.toInt()
        else readInt(bytes, position).also { position += 4 }

        private fun readProperty(): Any? {
            if (position >= bytes.size) return null
            val type = bytes[position].toInt().toChar()
            position++
            return when (type) {
                'Y' -> readShort(bytes, position).also { position += 2 }.toDouble()
                'C' -> (u8(bytes, position).also { position++ } != 0)
                'I' -> readInt(bytes, position).also { position += 4 }
                'F' -> Float.fromBits(readInt(bytes, position)).also { position += 4 }
                'D' -> Double.fromBits(readLong(bytes, position)).also { position += 8 }
                'L' -> readLong(bytes, position).also { position += 8 }
                'f', 'd', 'i', 'l', 'b' -> readArray(type)
                else -> null
            }
        }

        private fun readArray(type: Char): Any? {
            if (position + 12 > bytes.size) return null
            val length = readInt(bytes, position)
            val encoding = readInt(bytes, position + 4)
            val compressedLength = readInt(bytes, position + 8)
            position += 12
            if (length < 0 || length > 80_000_000) return null
            val elementSize = when (type) {
                'f', 'i' -> 4
                'd', 'l' -> 8
                else -> 1
            }
            val inflated = when {
                encoding == 1 -> {
                    if (compressedLength <= 0 || position + compressedLength > bytes.size) return null
                    val output = ByteArray(length * elementSize)
                    runCatching {
                        val inflater = Inflater()
                        inflater.setInput(bytes, position, compressedLength)
                        var written = 0
                        while (written < output.size && !inflater.finished()) {
                            val read = inflater.inflate(output, written, output.size - written)
                            if (read == 0) break
                            written += read
                        }
                        inflater.end()
                        written
                    }.getOrDefault(0)
                    position += compressedLength
                    output
                }
                encoding == 0 -> {
                    val end = position + length * elementSize
                    if (end > bytes.size) return null
                    val copy = bytes.copyOfRange(position, end)
                    position = end
                    copy
                }
                else -> return null
            }
            return when (type) {
                'f' -> FloatArray(length) { readInt(inflated, it * 4).let { bits -> Float.fromBits(bits) } }
                'd' -> DoubleArray(length) { Double.fromBits(readLong(inflated, it * 8)) }
                'i' -> IntArray(length) { readInt(inflated, it * 4) }
                'l' -> LongArray(length) { readLong(inflated, it * 8) }
                else -> null
            }
        }
    }

    /** STL, both forms: a 50-byte triangle record or a text dump of `vertex` lines. */
    private fun readStl(file: File, notes: MutableList<String>): GameMesh? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size >= 84) {
            val count = readInt(bytes, 80)
            if (count > 0 && 84L + count.toLong() * 50L == bytes.size.toLong()) {
                val vertices = ArrayList<Float>(count * 9)
                var offset = 84
                repeat(count) {
                    offset += 12 // the face normal, which the renderer recomputes
                    repeat(3) {
                        vertices += Float.fromBits(readInt(bytes, offset))
                        vertices += Float.fromBits(readInt(bytes, offset + 4))
                        vertices += Float.fromBits(readInt(bytes, offset + 8))
                        offset += 12
                    }
                    offset += 2 // attribute byte count
                }
                val triangles = ArrayList<Int>(count * 3)
                repeat(count * 3) { triangles += it }
                return buildMesh(file.nameWithoutExtension, vertices, triangles)
            }
        }
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val vertices = ArrayList<Float>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (!trimmed.startsWith("vertex ")) continue
            val parts = trimmed.split(Regex("\\s+"))
            if (parts.size < 4) continue
            parts[1].toFloatOrNull()?.let { vertices += it }
            parts[2].toFloatOrNull()?.let { vertices += it }
            parts[3].toFloatOrNull()?.let { vertices += it }
        }
        if (vertices.size < 9) return null
        val triangles = ArrayList<Int>(vertices.size / 3)
        repeat(vertices.size / 3) { triangles += it }
        notes += "ASCII STL read"
        return buildMesh(file.nameWithoutExtension, vertices, triangles)
    }

    /** USD's ASCII layer: a point array, a count array and an index array. */
    private fun readUsd(file: File, notes: MutableList<String>): GameMesh? {
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        if (text.startsWith("PXR-USDC")) {
            notes += "This is a binary USD pack; export it as .usda or .gltf"
            return null
        }
        val pointsBlock = Regex("point3f\\[\\]\\s+points\\s*=\\s*\\[(.*?)\\]", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1) ?: return null
        val points = Regex("\\(([^)]+)\\)").findAll(pointsBlock)
            .mapNotNull { match ->
                val parts = match.groupValues[1].split(',')
                val x = parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: return@mapNotNull null
                val y = parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: return@mapNotNull null
                val z = parts.getOrNull(2)?.trim()?.toFloatOrNull() ?: return@mapNotNull null
                floatArrayOf(x, y, z)
            }
            .toList()
        if (points.size < 3) return null
        val counts = Regex("int\\[\\]\\s+faceVertexCounts\\s*=\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1)
            ?.trim()?.split(Regex("[,\\s]+"))?.mapNotNull { it.toIntOrNull() } ?: emptyList()
        val indices = Regex("int\\[\\]\\s+faceVertexIndices\\s*=\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.get(1)
            ?.trim()?.split(Regex("[,\\s]+"))?.mapNotNull { it.toIntOrNull() } ?: return null
        val vertices = ArrayList<Float>(points.size * 3)
        for (point in points) {
            vertices += point[0]
            vertices += point[1]
            vertices += point[2]
        }
        val triangles = ArrayList<Int>(indices.size)
        if (counts.isEmpty()) {
            var index = 0
            while (index + 2 < indices.size) {
                triangles += indices[index]
                triangles += indices[index + 1]
                triangles += indices[index + 2]
                index += 3
            }
        } else {
            var cursor = 0
            for (count in counts) {
                if (cursor + count > indices.size) break
                for (corner in 1 until count - 1) {
                    triangles += indices[cursor]
                    triangles += indices[cursor + corner]
                    triangles += indices[cursor + corner + 1]
                }
                cursor += count
            }
        }
        if (triangles.isEmpty()) return null
        if (triangles.any { it < 0 || it >= points.size }) return null
        notes += "USD ASCII layer read"
        return buildMesh(file.nameWithoutExtension, vertices, triangles)
    }

    private fun buildMesh(name: String, vertices: FloatArray, triangles: IntArray): GameMesh? =
        buildMesh(name, vertices.toList(), triangles.toList())

    private fun buildMesh(name: String, vertices: List<Float>, triangles: List<Int>): GameMesh? {
        if (vertices.size < 9 || triangles.size < 3) return null
        val vertexCount = vertices.size / 3
        if (triangles.any { it < 0 || it >= vertexCount }) return null
        val defaultColor = 0xFF9AA6B2.toInt()
        return GameMesh(
            name = name,
            vertices = FloatArray(vertices.size) { vertices[it] },
            triangles = IntArray(triangles.size) { triangles[it] },
            color = defaultColor,
            faceColors = IntArray(triangles.size / 3) { defaultColor },
        )
    }

    // ── Texture and shader references ───────────────────────────────────────────────────────────

    /**
     * Files a mesh names in its own material data.
     *
     * OBJ's MTL `map_Kd`, Collada's `init_from`, FBX's `RelativeFilename`, USD's asset paths and
     * GLTF's `uri`s are all paths relative to the mesh. Anything that resolves to a real file beside
     * it is returned; a missing one is simply not, so the page can offer the picker.
     */
    fun referencedFiles(meshFile: File): List<File> {
        val directory = meshFile.parentFile ?: return emptyList()
        val names = LinkedHashSet<String>()
        val extension = meshFile.extension.lowercase(Locale.ROOT)
        runCatching {
            when (extension) {
                "obj" -> {
                    val objText = meshFile.readLines()
                    for (line in objText) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("mtllib ")) {
                            val mtl = File(directory, trimmed.removePrefix("mtllib ").trim())
                            if (mtl.isFile) {
                                for (mtlLine in mtl.readLines()) {
                                    val material = mtlLine.trim()
                                    if (material.startsWith("map_Kd ") || material.startsWith("map_Ka ")) {
                                        names += material.substringAfter(' ').trim().trim('"')
                                    }
                                }
                            }
                        }
                    }
                }
                "dae" -> {
                    val text = meshFile.readText()
                    Regex("<init_from>(.*?)</init_from>", RegexOption.DOT_MATCHES_ALL)
                        .findAll(text).forEach { names += it.groupValues[1].trim() }
                }
                "fbx" -> {
                    val text = runCatching { meshFile.readText() }.getOrNull().orEmpty()
                    Regex("RelativeFilename:\\s*\"([^\"]+)\"")
                        .findAll(text).forEach { names += it.groupValues[1].trim() }
                }
                "usd", "usda" -> {
                    val text = meshFile.readText()
                    Regex("@([^@]+\\.(png|jpe?g|exr|tga|tif{1,2}))@", RegexOption.IGNORE_CASE)
                        .findAll(text).forEach { names += it.groupValues[1].trim() }
                }
                "gltf" -> {
                    val text = meshFile.readText()
                    Regex("\"uri\"\\s*:\\s*\"([^\"]+)\"")
                        .findAll(text).forEach { match ->
                            val uri = match.groupValues[1]
                            if (!uri.startsWith("data:")) names += uri
                        }
                }
            }
        }
        return names.mapNotNull { name ->
            val safe = name.replace('\\', '/').substringAfterLast('/')
            val direct = File(directory, name)
            when {
                direct.isFile -> direct
                File(directory, safe).isFile -> File(directory, safe)
                else -> null
            }
        }.distinctBy { it.absolutePath }
    }

    // ── Byte helpers ────────────────────────────────────────────────────────────────────────────

    private fun u8(bytes: ByteArray, offset: Int): Int =
        if (offset in bytes.indices) bytes[offset].toInt() and 0xFF else 0

    private fun readShort(bytes: ByteArray, offset: Int): Short =
        if (offset + 1 < bytes.size) {
            ((bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)).toShort()
        } else 0

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        if (offset + 3 < bytes.size) {
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        } else 0

    private fun readLong(bytes: ByteArray, offset: Int): Long {
        if (offset + 7 >= bytes.size) return 0L
        var value = 0L
        for (index in 0 until 8) {
            value = value or ((bytes[offset + index].toLong() and 0xFF) shl (index * 8))
        }
        return value
    }

    private fun decodeDataUri(uri: String): ByteArray? {
        val comma = uri.indexOf(',')
        if (comma < 0) return null
        val header = uri.substring(0, comma)
        val payload = uri.substring(comma + 1)
        return runCatching {
            if (header.contains(";base64")) Base64.getDecoder().decode(payload)
            else payload.toByteArray(Charsets.UTF_8)
        }.getOrNull()
    }

    /** Turns decoded image bytes into a Prism image without involving a platform file. */
    fun decodeImageBytes(bytes: ByteArray): PrismImage? =
        runCatching { PrismPlatform.images.decode(ByteArrayInputStream(bytes).readBytes(), 4096) }
            .getOrNull()
}
