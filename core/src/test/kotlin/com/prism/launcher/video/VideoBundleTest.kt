package com.prism.launcher.video

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A clip model the user brought themselves, read as the parts the native loader takes.
 *
 * ## The bug these pin
 *
 * VideoCraft accepted two things and nothing else: Prism's own downloads and ModelCraft artifacts.
 * A user who imported a clip model -- the folder import the Settings page offers -- got "not a
 * runnable video model" whatever was in it, and the router could not open it either, so the import
 * was decoration. These cover the reading half of the repair: which file is the transformer, which
 * are its parts, and what to say when one is missing.
 */
class VideoBundleTest {

    private lateinit var dir: File

    @BeforeTest
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "prism-video-bundle-${System.nanoTime()}")
        dir.mkdirs()
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun file(name: String, bytes: Int = 8): File = File(dir, name).apply { writeBytes(ByteArray(bytes)) }

    @Test
    fun `a transformer alone is not runnable and names the parts it needs`() {
        val transformer = file("ltx-video-2b-v0.9.1-Q2_K.gguf", 512)

        val bundle = assertNotNull(VideoBundle.of(transformer.absolutePath))
        assertEquals(transformer.absolutePath, bundle.roles.getValue("diffusion").absolutePath)

        val why = assertNotNull(VideoBundle.problem(bundle))
        assertTrue(why.contains("VAE"), why)
        assertTrue(why.contains("t5xxl"), why)
        assertTrue(why.contains(transformer.name), why)
    }

    @Test
    fun `a folder holding the transformer, its vae and its encoder is runnable`() {
        file("diffusion.gguf", 512)
        file("vae.safetensors", 128)
        file("t5xxl.gguf", 256)

        val bundle = assertNotNull(VideoBundle.of(dir.absolutePath))

        assertNull(VideoBundle.problem(bundle))
        assertEquals(
            listOf("diffusion", "vae", "t5xxl"),
            bundle.components().map { it.substringBefore('=') },
        )
    }

    @Test
    fun `an animatediff base beside its motion module needs no vae`() {
        val base = file("v1-5-pruned-emaonly.safetensors")
        file("motion.safetensors")

        val bundle = assertNotNull(VideoBundle.of(base.absolutePath))

        assertEquals(base.absolutePath, bundle.roles.getValue("model").absolutePath)
        assertNull(VideoBundle.problem(bundle))
    }

    @Test
    fun `a checkpoint on its own is reported as an image model, not a broken clip model`() {
        val base = file("sd-turbo.safetensors")

        val why = assertNotNull(VideoBundle.problem(base.absolutePath))
        assertTrue(why.contains("Image model"), why)
    }

    @Test
    fun `the file names repositories publish are matched to their role`() {
        file("ltx-video-2b-v0.9.1-Q2_K.gguf", 512)
        file("ltx_vae.safetensors", 128)
        file("t5xxl_fp16.safetensors", 256)

        val bundle = assertNotNull(VideoBundle.of(dir.absolutePath))

        assertNull(VideoBundle.problem(bundle))
        assertTrue(bundle.components().any { it.startsWith("vae=") && it.endsWith("ltx_vae.safetensors") })
        assertTrue(bundle.components().any { it.startsWith("t5xxl=") && it.endsWith("t5xxl_fp16.safetensors") })
    }

    @Test
    fun `a folder that holds no checkpoint is not a video model at all`() {
        file("notes.txt")

        assertNull(VideoBundle.of(dir.absolutePath))
    }
}
