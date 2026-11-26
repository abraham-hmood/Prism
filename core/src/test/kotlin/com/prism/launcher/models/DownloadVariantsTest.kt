package com.prism.launcher.models

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadVariantsTest {

    private fun source(vararg paths: String) = ModelDownloads.Source("owner/repo", paths.toList())

    @Test
    fun `a repository with two builds of the same file offers both`() {
        val plan = listOf(
            source("onnx/dit.onnx", "onnx/dit.onnx.data", "onnx/dit_q4.onnx", "onnx/tokenizer.json")
        )

        assertEquals(listOf(DownloadVariants.FULL, "Q4"), DownloadVariants.levels(plan))
    }

    @Test
    fun `choosing a build keeps that build and every file that is not a variant`() {
        val plan = listOf(
            source("onnx/dit.onnx", "onnx/dit.onnx.data", "onnx/dit_q4.onnx", "onnx/tokenizer.json")
        )

        val narrowed = DownloadVariants.restrict(plan, "Q4").flatMap { it.paths }

        assertEquals(listOf("onnx/dit_q4.onnx", "onnx/tokenizer.json"), narrowed)
    }

    @Test
    fun `a repository with one build per file offers no choice and is left alone`() {
        val plan = listOf(
            source(
                "config.json",
                "onnx/text_encoder_quantized.onnx",
                "onnx/decoder_model_merged_quantized.onnx",
                "onnx/encodec_decode.onnx",
            )
        )

        assertTrue(DownloadVariants.levels(plan).isEmpty())
        assertEquals(plan, DownloadVariants.restrict(plan, "Q4"))
    }

    @Test
    fun `the full precision build is the default and sorts first`() {
        val plan = listOf(source("diffusion.gguf", "diffusion_q8_0.gguf", "diffusion_q4_k_m.gguf"))

        assertEquals(listOf(DownloadVariants.FULL, "Q8_0", "Q4_K_M"), DownloadVariants.levels(plan))
    }

    @Test
    fun `a single published quantisation is a real downloadable choice`() {
        val plan = listOf(source("onnx/model-Q4_K_M.gguf"))

        assertEquals(listOf("Q4_K_M"), DownloadVariants.levels(plan))
        assertNull(DownloadVariants.resolve(plan, "Q4_K_M").onDeviceLevel)
    }

    @Test
    fun `every picker offers no quantization and all twelve levels`() {
        val choices = DownloadVariants.choices()

        assertEquals(DownloadVariants.NONE, choices.first())
        assertEquals(13, choices.size)
        assertTrue(DownloadVariants.LEVELS.all { it in choices })
    }

    @Test
    fun `a level the repository does not publish is applied on device`() {
        val plan = listOf(source("onnx/model-Q4_K_M.gguf"))

        assertEquals("Q2_K", DownloadVariants.resolve(plan, "Q2_K").onDeviceLevel)
        assertNull(DownloadVariants.resolve(plan, DownloadVariants.NONE).onDeviceLevel)
    }

    @Test
    fun `a level the repository publishes is downloaded, never quantised on device`() {
        val plan = listOf(
            source("wan-Q3_K_S.gguf", "wan-Q4_K_M.gguf", "vae.safetensors")
        )

        val resolved = DownloadVariants.resolve(plan, "Q3_K_S")

        assertNull(resolved.onDeviceLevel)
        assertEquals(listOf("wan-Q3_K_S.gguf", "vae.safetensors"), resolved.sources.flatMap { it.paths })
    }

    @Test
    fun `a token is read from dotted and folder-qualified file names`() {
        assertEquals("Q4_K_M", DownloadVariants.quantToken("model.Q4_K_M.gguf"))
        assertEquals("Q4_K_M", DownloadVariants.quantToken("weights/model-Q4_K_M.gguf"))
        // The folder is not the file: a directory named after a level must not turn a plain build
        // into that level, or `Q4_K_M/model.gguf` would be restricted to nothing.
        assertNull(DownloadVariants.quantToken("Q4_K_M/model.gguf"))
    }

    @Test
    fun `a runtime that cannot read Prism's layout gets no on-device rows`() {
        val choices = DownloadVariants.choices(listOf("FP16"), includeOnDevice = false)

        assertEquals(listOf(DownloadVariants.NONE, "FP16"), choices)
        assertTrue(DownloadVariants.LEVELS.none { it in choices })
    }
}
