package com.prism.launcher.sam

import kotlin.test.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Preview harness: renders Sam from the shipped assets into build/sam-preview so the framing,
 * shading and seams can be compared with the reference portrait on a machine with no headset and no
 * spare phone. Not an assertion test -- it is how a change to the mesh or the rasteriser gets looked
 * at.
 */
class SamMeshPreviewTest {

    @Test
    fun renderViews() {
        val root = sequenceOf("..", ".", "../..")
            .map { File(it, "app/src/main/assets/sam") }
            .first { it.isDirectory }

        val mesh = SamMesh.parse(File(root, "sam.sammesh").readBytes())
        val image = ImageIO.read(File(root, "sam_diffuse.png"))
        val texture = IntArray(image.width * image.height)
        image.getRGB(0, 0, image.width, image.height, texture, 0, image.width)

        println("mesh: ${mesh.vertexCount} vertices, ${mesh.triangleCount} triangles")
        println("bounds: ${mesh.bounds().joinToString()}")

        val out = File("../build/sam-preview").canonicalFile
        out.mkdirs()
        val views = listOf(
            "front" to 0f,
            "three_quarter" to 32f,
            "side" to 90f,
            "back" to 180f,
        )
        for ((name, yaw) in views) {
            val start = System.currentTimeMillis()
            val pixels = SamMeshRenderer.render(
                mesh, texture, image.width, image.height,
                width = 512, height = 880, yawDegrees = yaw,
            )
            println("$name rendered in ${System.currentTimeMillis() - start}ms")
            val buffer = BufferedImage(512, 880, BufferedImage.TYPE_INT_ARGB)
            buffer.setRGB(0, 0, 512, 880, pixels, 0, 512)
            ImageIO.write(buffer, "png", File(out, "$name.png"))
        }
    }
}
