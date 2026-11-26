package com.prism.launcher.videocraft

import com.prism.core.JvmHost
import com.prism.core.PlatformHost
import com.prism.core.PrismPlatform
import com.prism.core.json.JSONObject
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoCraftComfyTest {

    private lateinit var previous: PlatformHost
    private lateinit var dir: File

    @BeforeTest
    fun host() {
        previous = PrismPlatform.host
        dir = File(System.getProperty("java.io.tmpdir"), "prism-comfy-${System.nanoTime()}")
        dir.mkdirs()
        PrismPlatform.host = JvmHost(rootOverride = dir)
    }

    @AfterTest
    fun restore() {
        PrismPlatform.host = previous
        dir.deleteRecursively()
    }

    private fun project() = VideoCraftProject(
        prompt = "A traveller crosses a flooded valley at dusk",
        style = "35mm, desaturated teal and amber",
        videoType = "Cinematic",
        durationSeconds = 12f,
        width = 256,
        height = 144,
        fps = 12,
        keyframesPerSecond = 3f,
        seed = 42L,
        maxScenes = 2,
    )

    private fun payload(export: VideoCraftComfy.Export): JSONObject = JSONObject(export.json)

    private fun classes(graph: JSONObject): Set<String> {
        val out = mutableSetOf<String>()
        val keys = graph.keys()
        while (keys.hasNext()) {
            val node = graph.optJSONObject(keys.next()) ?: continue
            out += node.optString("class_type")
        }
        return out
    }

    private fun node(graph: JSONObject, classType: String): JSONObject? {
        val keys = graph.keys()
        while (keys.hasNext()) {
            val node = graph.optJSONObject(keys.next()) ?: continue
            if (node.optString("class_type") == classType) return node
        }
        return null
    }

    private fun count(graph: JSONObject, classType: String): Int {
        var found = 0
        val keys = graph.keys()
        while (keys.hasNext()) {
            val node = graph.optJSONObject(keys.next()) ?: continue
            if (node.optString("class_type") == classType) found++
        }
        return found
    }

    @Test
    fun `frames export carries the planner, plan and five model families`() {
        val body = payload(VideoCraftComfy.build(project(), VideoCraftModels.MODE_FRAMES, false))
        val prism = body.getJSONObject("extra_data").getJSONObject("prism")
        val graph = body.getJSONObject("prompt")
        val models = prism.getJSONObject("models")

        assertEquals("frames", prism.optString("mode"))
        assertTrue(models.has("text"))
        assertTrue(models.has("image"))
        assertTrue(models.has("frameInterpolator"))
        assertTrue(models.has("audio"))
        assertTrue(models.has("speech"))
        assertFalse(models.has("video"))

        val plan = prism.getJSONObject("plan")
        assertTrue(plan.getJSONObject("bible").optJSONArray("characters")!!.length() > 0)
        assertTrue(plan.getJSONArray("scenes").length() > 0)
        assertTrue(plan.getJSONArray("shots").length() > 0)
        assertEquals(
            "story_bible",
            prism.getJSONArray("pipeline").getJSONObject(0).optString("stage"),
        )

        val nodeClasses = classes(graph)
        assertTrue(nodeClasses.contains("CheckpointLoaderSimple"))
        assertTrue(nodeClasses.contains("KSampler"))
        assertTrue(nodeClasses.contains("RIFE VFI"))
        assertTrue(nodeClasses.contains("VHS_VideoCombine"))
        assertTrue(nodeClasses.contains("CLIPLoader"))
        assertTrue(nodeClasses.contains("TextGenerateV2"))
        assertTrue(nodeClasses.contains("PreviewAny"))
        assertTrue(nodeClasses.contains("ByteDanceSeedAudio"))
        assertTrue(nodeClasses.contains("AudioAdjustVolume"))
        assertTrue(nodeClasses.contains("AudioMerge"))
        assertFalse(nodeClasses.contains("EmptyAudio"))
        assertEquals(plan.getJSONArray("scenes").length() + 2, count(graph, "TextGenerateV2"))
        assertEquals(plan.getJSONArray("scenes").length() + 2, count(graph, "PreviewAny"))
        val audioCount = count(graph, "ByteDanceSeedAudio")
        assertTrue(audioCount >= 1)
        assertEquals(audioCount, count(graph, "AudioAdjustVolume"))
        assertEquals(audioCount - 1, count(graph, "AudioMerge"))
        assertTrue(node(graph, "VHS_VideoCombine")!!.getJSONObject("inputs").optJSONArray("audio") != null)
    }

    @Test
    fun `video export uses the clip chain and only its two models`() {
        val body = payload(VideoCraftComfy.build(project(), VideoCraftModels.MODE_VIDEO, false))
        val prism = body.getJSONObject("extra_data").getJSONObject("prism")
        val models = prism.getJSONObject("models")
        val graph = body.getJSONObject("prompt")
        val nodeClasses = classes(graph)

        assertEquals("video", prism.optString("mode"))
        assertTrue(models.has("text"))
        assertTrue(models.has("video"))
        assertFalse(models.has("image"))
        assertFalse(models.has("frameInterpolator"))
        assertFalse(models.has("audio"))
        assertFalse(models.has("speech"))
        assertFalse(nodeClasses.contains("RIFE VFI"))
        assertTrue(nodeClasses.contains("VHS_VideoCombine"))
        assertTrue(nodeClasses.contains("CLIPLoader"))
        assertTrue(nodeClasses.contains("TextGenerateV2"))
        assertTrue(nodeClasses.contains("EmptyAudio"))
        assertFalse(nodeClasses.contains("ByteDanceSeedAudio"))
        assertEquals(1, count(graph, "EmptyAudio"))
        assertEquals(0, count(graph, "AudioMerge"))
        assertTrue(node(graph, "VHS_VideoCombine")!!.getJSONObject("inputs").optJSONArray("audio") != null)
        assertTrue(prism.getJSONObject("parameters").optBoolean("noDialogue"))
    }
}
