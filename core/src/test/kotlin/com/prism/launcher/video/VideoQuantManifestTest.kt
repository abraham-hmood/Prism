package com.prism.launcher.video

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The manifest is what keeps a multi-file video model to ONE row, and what makes "MQL" mean
 * something: the parts are at different levels. These cases pin both halves, plus the fallback that
 * matters when a quantised component is deleted.
 *
 * Written with kotlin.test, like the rest of :core -- there is no JUnit on this module's test
 * runtime, so a JUnit test here does not compile at all.
 */
class VideoQuantManifestTest {

    private val dir = File(
        System.getProperty("java.io.tmpdir"),
        "prism-video-quant-${System.nanoTime()}",
    ).apply { mkdirs() }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun component(name: String): File =
        File(dir, name).apply { writeText("weights") }

    @Test
    fun `different levels are marked MQL`() {
        component("diffusion.gguf")
        component("t5xxl-Q2_K.gguf")
        VideoQuantManifest.merge(
            dir,
            mapOf(
                "diffusion" to VideoQuantManifest.Entry("diffusion.gguf", "Q4_K_S"),
                "t5xxl" to VideoQuantManifest.Entry("t5xxl-Q2_K.gguf", "Q2_K"),
            ),
        )

        assertEquals(" (MQL)", VideoQuantManifest.suffix(dir))
    }

    @Test
    fun `one level is named by that level`() {
        component("diffusion-Q2_K.gguf")
        component("t5xxl-Q2_K.gguf")
        VideoQuantManifest.merge(
            dir,
            mapOf(
                "diffusion" to VideoQuantManifest.Entry("diffusion-Q2_K.gguf", "Q2_K"),
                "t5xxl" to VideoQuantManifest.Entry("t5xxl-Q2_K.gguf", "Q2_K"),
            ),
        )

        assertEquals(" (Q2_K)", VideoQuantManifest.suffix(dir))
    }

    @Test
    fun `a component that is gone is dropped, leaving the rest`() {
        val diffusion = component("diffusion-Q2_K.gguf")
        val text = component("t5xxl-Q2_K.gguf")
        VideoQuantManifest.merge(
            dir,
            mapOf(
                "diffusion" to VideoQuantManifest.Entry(diffusion.name, "Q2_K"),
                "t5xxl" to VideoQuantManifest.Entry(text.name, "Q3_K_S"),
            ),
        )

        text.delete()

        val manifest = VideoQuantManifest.read(dir)
        assertEquals(setOf("diffusion"), manifest?.byRole?.keys)
        // With the second component gone the surviving entry is the only level, so the model is no
        // longer described as mixed -- but it is still a quantised copy and keeps its level name.
        assertEquals(" (Q2_K)", VideoQuantManifest.suffix(dir))
    }

    @Test
    fun `no manifest means no suffix and no entries`() {
        assertNull(VideoQuantManifest.read(dir))
        assertEquals("", VideoQuantManifest.suffix(dir))
    }
}
