package com.prism.desktop.sam

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.prism.launcher.sam.SamMesh
import com.prism.launcher.sam.SamMeshRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * Sam's body on the desktop, rendered from the real mesh.
 *
 * ## One rasteriser for every platform
 *
 * The drawing itself lives in [SamMeshRenderer], in `:core`, and the phone and the headset use the
 * same one. A second implementation here would mean three places for the camera, the lighting and
 * the texture orientation to drift apart, and a figure that looks different depending on which
 * screen it is on. What is desktop-specific is only what genuinely is: reading the asset off the
 * classpath, turning packed pixels into an [ImageBitmap], and caching the result.
 *
 * ## Why the result is cached
 *
 * A frame of about 190 thousand triangles costs a fraction of a second. The backdrop never changes
 * between frames, so it is rendered once per size and reused; a conversation that re-rendered it on
 * every keystroke would be unusable.
 *
 * ## Failure is silent and honest
 *
 * If the mesh or the texture is missing, [render] returns null and the caller draws its gradient
 * instead. A half-drawn figure would look like a bug in the character rather than a missing asset.
 */
object SamBodyArt {

    private const val MESH = "/sam/sam.sammesh"
    private const val TEXTURE = "/sam/sam_diffuse.png"

    private var mesh: SamMesh? = null
    private var loadedMesh = false
    private var texture: IntArray? = null
    private var textureWidth = 0
    private var textureHeight = 0
    private var loadedTexture = false

    private val cache = HashMap<String, ImageBitmap?>()

    /**
     * A portrait of Sam, transparent where the body is not.
     *
     * Transparent rather than filled because the pages behind it draw their own gradient, and a
     * painted background would show as a rectangle over it.
     */
    @Synchronized
    fun render(width: Int = 520, height: Int = 820, yawDegrees: Float = 0f): ImageBitmap? {
        val key = "$width:$height:$yawDegrees"
        if (cache.containsKey(key)) return cache[key]
        val drawn = runCatching { draw(width, height, yawDegrees) }.getOrNull()
        cache[key] = drawn
        return drawn
    }

    private fun draw(width: Int, height: Int, yawDegrees: Float): ImageBitmap? {
        val pixels = renderPixels(width, height, yawDegrees) ?: return null
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, width, height, pixels, 0, width)
        return image.toComposeImageBitmap()
    }

    /**
     * The rasterised frame, as packed ARGB.
     *
     * Split from [render] so the rasteriser can be exercised without a Compose surface: a probe can
     * write this to a PNG and look at it, which is the only way to tell a correct portrait from a
     * silhouette of triangles.
     */
    fun renderPixels(width: Int, height: Int, yawDegrees: Float = 0f): IntArray? {
        val body = mesh() ?: return null
        val pixels = texture() ?: return null
        if (textureWidth <= 0 || textureHeight <= 0) return null
        return SamMeshRenderer.render(
            mesh = body,
            textureArgb = pixels,
            textureWidth = textureWidth,
            textureHeight = textureHeight,
            width = width,
            height = height,
            yawDegrees = yawDegrees,
            // Transparent, so the page's own gradient shows around her rather than a dark card.
            background = 0,
        )
    }

    private fun mesh(): SamMesh? {
        if (loadedMesh) return mesh
        loadedMesh = true
        mesh = runCatching {
            val bytes = SamBodyArt::class.java.getResourceAsStream(MESH)?.use { it.readBytes() }
                ?: return@runCatching null
            SamMesh.parse(bytes)
        }.getOrNull()
        return mesh
    }

    private fun texture(): IntArray? {
        if (loadedTexture) return texture
        loadedTexture = true
        texture = runCatching {
            val stream = SamBodyArt::class.java.getResourceAsStream(TEXTURE) ?: return@runCatching null
            val image = stream.use { ImageIO.read(it) } ?: return@runCatching null
            textureWidth = image.width
            textureHeight = image.height
            val pixels = IntArray(image.width * image.height)
            image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
            pixels
        }.getOrNull()
        return texture
    }
}

/**
 * The portrait, produced off the UI thread.
 *
 * Starts as null and becomes the rendered image, so the page around it can draw immediately and
 * simply keep its gradient until the figure arrives.
 */
@Composable
fun rememberSamBody(width: Int = 520, height: Int = 820, yaw: Float = 0f): ImageBitmap? {
    val state = produceState<ImageBitmap?>(initialValue = null, width, height, yaw) {
        value = withContext(Dispatchers.Default) { SamBodyArt.render(width, height, yaw) }
    }
    return state.value
}
