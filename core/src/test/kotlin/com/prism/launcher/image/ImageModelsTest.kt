package com.prism.launcher.image

import com.prism.core.JvmHost
import com.prism.core.PlatformHost
import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.messaging.ImageGeneration
import com.prism.launcher.models.DownloadVariants
import com.prism.launcher.models.InstalledModels
import com.prism.launcher.models.ModelDownloads
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The image catalogue as the Models page, the download page and the engine registry see it.
 *
 * The bugs this locks down were all invisible ones:
 * - a downloaded checkpoint existed, was active, and was missing from the Models page;
 * - the quantisation dropdown offered only "No quantization";
 * - a `.safetensors` checkpoint was routed to MediaPipe, which crashes natively on one.
 */
class ImageModelsTest {

    private val scratch = File(
        System.getProperty("java.io.tmpdir"),
        "prism-image-models-${System.nanoTime()}",
    ).apply { mkdirs() }

    private lateinit var previousHost: PlatformHost

    @BeforeTest
    fun reset() {
        previousHost = PrismPlatform.host
        PrismPlatform.host = JvmHost(rootOverride = scratch)
        ImageGeneration.reset()
        PrismSettings.setLocalImageModelPath("")
        PrismSettings.setImageEngineId("")
    }

    @AfterTest
    fun cleanUp() {
        ImageGeneration.reset()
        PrismSettings.setLocalImageModelPath("")
        PrismSettings.setImageEngineId("")
        PrismPlatform.host = previousHost
        scratch.deleteRecursively()
    }

    /** Writes the two things [ImageModels.isInstalled] asks for: the marker and the checkpoint. */
    private fun install(model: ImageModels.Model) {
        val dir = ImageModels.dir(model).apply { mkdirs() }
        File(dir, ModelDownloads.MARKER).writeText("{}")
        ImageModels.installedFile(model).writeBytes(ByteArray(16))
    }

    /** A safetensors header carrying [metadata], in the shape [Safetensors.readHeader] expects. */
    private fun checkpointWith(metadata: String): ByteArray {
        val json = "{\"__metadata__\":$metadata}".toByteArray()
        return java.nio.ByteBuffer.allocate(8 + json.size)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(json.size.toLong())
            .put(json)
            .array()
    }

    @Test
    fun `AbsoluteReality is in the catalogue`() {
        val model = ImageModels.find("absolute-reality")
        assertNotNull(model)
        assertEquals("AbsoluteRealityV1.6525_pruned.safetensors", model.storedName)
        assertEquals("Lykon/AbsoluteReality", model.repo)
    }

    @Test
    fun `Anything V5 is in the catalogue with a real single-file checkpoint`() {
        val model = ImageModels.find("anything-v5")
        assertNotNull(model)
        assertEquals("Anything V5", model.name)
        assertEquals("genai-archive/anything-v5", model.repo)
        assertEquals("anything-v5.safetensors", model.storedName)
        assertTrue(model.approxBytes > 2_000 * 1_048_576L)
    }

    @Test
    fun `image checkpoints are offered no on-device quantisation`() {
        val model = ImageModels.find("dreamshaper-8-lcm")!!
        val levels = ImageModels.quantLevels(model)
        assertEquals(listOf(DownloadVariants.NONE), levels)
        // sd.cpp cannot read the packed safetensors layout Prism's quantiser writes, so no row may
        // promise it. Every catalog entry here is a single full-precision file today.
        assertTrue(DownloadVariants.LEVELS.none { it in levels })
        assertEquals(DownloadVariants.NONE, ImageModels.selectedQuant(model))
    }

    @Test
    fun `a level an older build saved degrades to no quantization`() {
        val lcm = ImageModels.find("dreamshaper-8-lcm")!!
        val reality = ImageModels.find("absolute-reality")!!
        ImageModels.setQuant(lcm, "Q4_K_M")
        assertEquals(DownloadVariants.NONE, ImageModels.selectedQuant(lcm))
        assertEquals(DownloadVariants.NONE, ImageModels.selectedQuant(reality))
    }

    @Test
    fun `a checkpoint Prism rewrote itself is not treated as installed`() {
        val model = ImageModels.find("dreamshaper-8-lcm")!!
        val dir = ImageModels.dir(model).apply { mkdirs() }
        File(dir, ModelDownloads.MARKER).writeText("{}")
        val file = ImageModels.installedFile(model)

        file.writeBytes(checkpointWith("{\"prism_quantization\":\"q4_k_m\"}"))
        assertFalse(ImageModels.isCompatible(file))
        assertFalse(ImageModels.isInstalled(model), "a packed U8 checkpoint must not count as installed")
        assertFalse(ImageModels.activate(model), "sd.cpp cannot load this layout, so it must not go active")

        file.writeBytes(checkpointWith("{\"prism_conversion\":\"tensor-rewrite-v1\"}"))
        assertFalse(ImageModels.isCompatible(file))
        assertFalse(ImageModels.isInstalled(model), "a converted checkpoint is an export, not a model")
    }

    @Test
    fun `a downloaded image model is listed in the Models catalogue and can be activated`() {
        val model = ImageModels.find("dreamshaper-8-lcm")!!
        install(model)

        val entry = InstalledModels.catalog()
            .firstOrNull { it.kind == InstalledModels.Kind.IMAGE }
        assertNotNull(entry, "an installed image checkpoint must appear in the Models page")
        assertEquals(model.name, entry.displayName)
        assertFalse(entry.active)
        assertEquals(ImageModels.installedFile(model).absolutePath, entry.quantisablePath)

        assertTrue(entry.activate!!.invoke())
        assertTrue(ImageModels.isActive(model))
        // And the checkpoint draws through stable-diffusion.cpp, never through MediaPipe.
        assertEquals("sdcpp", ImageGeneration.engineIdForActiveModel())
    }

    @Test
    fun `a MediaPipe bundle routes to the MediaPipe engine`() {
        val bundle = File(scratch, "sd-turbo.task").apply { writeBytes(ByteArray(8)) }
        PrismSettings.setLocalImageModelPath(bundle.absolutePath)
        assertEquals("mediapipe", ImageGeneration.engineIdForActiveModel())
    }

    @Test
    fun `a ModelCraft folder routes to the ModelCraft engine`() {
        val folder = File(scratch, "crafted-image").apply { mkdirs() }
        PrismSettings.setLocalImageModelPath(folder.absolutePath)
        assertEquals("modelcraft", ImageGeneration.engineIdForActiveModel())
    }
}
