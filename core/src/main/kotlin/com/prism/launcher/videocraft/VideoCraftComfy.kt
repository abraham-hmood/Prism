package com.prism.launcher.videocraft

import com.prism.core.json.JSONArray
import com.prism.core.json.JSONObject
import com.prism.launcher.PrismSettings
import java.io.File
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * VideoCraft's ComfyUI hand-off.
 *
 * The file this builds is the body of a POST to ComfyUI's `/prompt` endpoint, not a UI-format
 * workflow: `prompt` is the API graph (node id -> class_type + inputs, links as [node, slot]) and
 * `extra_data.prism` carries everything that made the graph. That split is deliberate. ComfyUI's
 * graph cannot reproduce Prism's per-shot retry loop, reference histogram match or exact model
 * choices, but the planner and audio stages are universal nodes in the graph and the metadata still
 * lets a user see and reproduce the rest.
 *
 * FRAMES turns the plan into an image model graph, a RIFE interpolation pass and a video combine.
 * VIDEO uses the selected clip model for whole-shot takes and skips the frame chain, exactly as the
 * engine does. The plan is the project's own when it has one; otherwise it is the deterministic plan
 * VideoCraft itself falls back to, so an export made before the first render still contains a
 * complete story bible, cast, locations and shot list. The metadata marks which one it is.
 */
object VideoCraftComfy {

    private const val FORMAT = "prism.videocraft.comfyui/1"
    private const val NEGATIVE =
        "blurry, low quality, watermark, text, logo, distorted anatomy, extra limbs, " +
            "inconsistent face, flicker, duplicate character"

    data class Export(val fileName: String, val json: String)

    fun build(
        project: VideoCraftProject,
        mode: String,
        characterInjection: Boolean,
    ): Export {
        val clip = mode == VideoCraftModels.MODE_VIDEO
        val plan = plan(project)
        val graph = graph(project, mode, plan)
        val body = JSONObject()
            .put("client_id", "prism-videocraft-${project.id}")
            .put("prompt", graph)
            .put("extra_data", JSONObject().put("prism", metadata(project, mode, characterInjection, plan)))
        return Export(fileName(project), body.toString(2))
    }

    // ── The plan ────────────────────────────────────────────────────────────────

    private data class Plan(
        val bible: StoryBible,
        val scenes: List<Scene>,
        val shots: Map<Scene, List<Shot>>,
        val source: String,
    ) {
        val allShots: List<Shot> get() = scenes.flatMap { shots[it].orEmpty() }
    }

    private fun plan(project: VideoCraftProject): Plan {
        val planned = project.bible != null && project.scenes.isNotEmpty() &&
            project.scenes.all { scene -> project.shots.any { it.sceneNumber == scene.number } }
        val bible = project.bible ?: VideoCraftPlanner.fallbackBible(project)
        val scenes = project.scenes.ifEmpty { VideoCraftPlanner.fallbackScenes(project, bible) }
        val shots = scenes.associateWith { scene ->
            project.shots.filter { it.sceneNumber == scene.number }
                .ifEmpty { VideoCraftPlanner.fallbackShots(project, bible, scene) }
        }
        return Plan(
            bible = bible,
            scenes = scenes,
            shots = shots,
            source = if (planned) "project" else "deterministic-fallback-preview",
        )
    }

    // ── The API graph ───────────────────────────────────────────────────────────

    private class Graph(
        private val project: VideoCraftProject,
        private val mode: String,
        private val plan: Plan,
    ) {
        private val nodes = JSONObject()
        private var nextId = 1
        private val clip = mode == VideoCraftModels.MODE_VIDEO

        fun prompt(): JSONObject {
            // THE PLANNER IS PART OF THE GRAPH, not a note beside it. TextGenerateV2 is ComfyUI's
            // built-in text-generation node; CLIPLoader supplies the text model. The bible feeds
            // the scene planner through system_prompt, and the scene plan feeds each shot planner.
            // PreviewAny is an output node, so ComfyUI actually executes the planning branch.
            val textLoader = add(
                "CLIPLoader",
                "Text model — ${textComfyName()}",
                JSONObject().put("clip_name", textComfyName())
                    .put("type", clipTypeFor())
                    .put("device", "default"),
            )
            val biblePlan = plannerNode(
                textLoader,
                "Planner — story bible",
                biblePrompt(project),
                PLANNER_SYSTEM,
                900,
                project.seed,
            )
            preview("Planned story bible", biblePlan)
            val scenePlan = plannerNode(
                textLoader,
                "Planner — scenes",
                plannerScenesPrompt(project),
                link(biblePlan, 0),
                1200,
                project.seed + 1,
            )
            preview("Planned scenes", scenePlan)
            for (scene in plan.scenes) {
                val shotPlan = plannerNode(
                    textLoader,
                    "Planner — scene ${scene.number} shots",
                    plannerShotsPrompt(project, scene),
                    link(scenePlan, 0),
                    900,
                    project.seed + 2 + scene.number,
                )
                preview("Planned shots — scene ${scene.number}", shotPlan)
            }

            val loader = add(
                "CheckpointLoaderSimple",
                if (clip) "Video model — ${comfyName(project, VideoCraftModels.Kind.VIDEO, "video")}"
                else "Image model — ${comfyName(project, VideoCraftModels.Kind.IMAGE, "image")}",
                JSONObject().put(
                    "ckpt_name",
                    comfyName(
                        project,
                        if (clip) VideoCraftModels.Kind.VIDEO else VideoCraftModels.Kind.IMAGE,
                        if (clip) "PUT_VIDEO_MODEL_HERE.safetensors" else "PUT_IMAGE_MODEL_HERE.safetensors",
                    ),
                ),
            )
            val negative = add(
                "CLIPTextEncode",
                "Negative prompt",
                JSONObject().put("text", NEGATIVE).put("clip", link(loader, 1)),
            )

            val decoded = mutableListOf<String>()
            for ((sceneIndex, scene) in plan.scenes.withIndex()) {
                val shots = plan.shots[scene].orEmpty()
                for ((shotIndex, shot) in shots.withIndex()) {
                    val prompt = if (clip) clipPrompt(project, scene, shot)
                    else keyframePrompt(project, plan.bible, scene, shot, 0)
                    val positive = add(
                        "CLIPTextEncode",
                        "Scene ${scene.number}, shot ${shot.number} — prompt",
                        JSONObject().put("text", prompt).put("clip", link(loader, 1)),
                    )
                    val frames = if (clip) 1 else plannedKeyframes(project, shot)
                    val latent = add(
                        "EmptyLatentImage",
                        "Scene ${scene.number}, shot ${shot.number} — latent",
                        JSONObject().put("width", project.width)
                            .put("height", project.height)
                            .put("batch_size", frames),
                    )
                    val sampler = add(
                        "KSampler",
                        "Scene ${scene.number}, shot ${shot.number} — sample",
                        JSONObject().put("model", link(loader, 0))
                            .put("positive", link(positive, 0))
                            .put("negative", link(negative, 0))
                            .put("latent_image", link(latent, 0))
                            .put("seed", seed(project, sceneIndex, shotIndex, 0))
                            .put("steps", project.imageSteps.coerceIn(1, 150))
                            .put("cfg", project.imageGuidance.toDouble())
                            .put("sampler_name", "euler")
                            .put("scheduler", "normal")
                            .put("denoise", 1.0),
                    )
                    val decodedNode = add(
                        "VAEDecode",
                        "Scene ${scene.number}, shot ${shot.number} — decode",
                        JSONObject().put("samples", link(sampler, 0)).put("vae", link(loader, 2)),
                    )
                    if (!clip) {
                        add(
                            "SaveImage",
                            "Scene ${scene.number}, shot ${shot.number} — keyframes",
                            JSONObject().put("images", link(decodedNode, 0))
                                .put("filename_prefix", "${prefix(project)}/scene-${scene.number}-shot-${shot.number}"),
                        )
                    }
                    decoded += decodedNode
                }
            }

            // The frames chain fills the gaps between keyframes exactly as the engine does, with
            // RIFE. The clip chain already produced whole takes, so it has nothing to interpolate.
            val imageNodes = if (clip) decoded else decoded.map { id ->
                add(
                    "RIFE VFI",
                    "Interpolate — ${videoTypeLabel(project)}",
                    JSONObject().put("frames", link(id, 0))
                        .put("ckpt_name", interpolationName(project))
                        .put("clear_cache_after_n_frames", 10)
                        .put("multiplier", multiplier(project))
                        .put("fast_mode", true)
                        .put("ensemble", true)
                        .put("scale_factor", 1.0),
                )
            }

            var assembled = imageNodes.firstOrNull()
            for (id in imageNodes.drop(1)) {
                assembled = add(
                    "ImageBatch",
                    "Assemble the film",
                    JSONObject().put("image1", link(assembled ?: id, 0)).put("image2", link(id, 0)),
                )
            }
            if (assembled == null) {
                assembled = add(
                    "EmptyImage",
                    "No planned shots",
                    JSONObject().put("width", project.width).put("height", project.height)
                        .put("batch_size", 1).put("color", 0),
                )
            }

            val combine = JSONObject().put("images", link(assembled, 0))
                .put("frame_rate", project.fps)
                .put("loop_count", 0)
                .put("filename_prefix", prefix(project))
                .put("format", "video/h264-mp4")
                .put("pingpong", false)
                .put("save_output", true)
            soundtrack(project, plan, clip)?.let { audio -> combine.put("audio", link(audio, 0)) }
            add("VHS_VideoCombine", "Save the film", combine)
            return nodes
        }

        private fun plannerNode(
            textLoader: String,
            title: String,
            prompt: String,
            system: Any,
            maxLength: Int,
            seed: Long,
        ): String {
            val inputs = JSONObject()
                .put("clip", link(textLoader, 0))
                .put("prompt", prompt)
                .put("max_length", maxLength)
                .put("sampling_mode", "on")
                .put("temperature", project.temperature.coerceIn(0.01f, 2f).toDouble())
                .put("top_k", 64)
                .put("top_p", 0.95)
                .put("min_p", 0.05)
                .put("seed", seed.coerceAtLeast(0L))
                .put("thinking", false)
            if (system is JSONArray) inputs.put("system_prompt", system)
            else inputs.put("system_prompt", system.toString())
            return add("TextGenerateV2", title, inputs)
        }

        private fun preview(title: String, source: String) {
            add("PreviewAny", title, JSONObject().put("source", link(source, 0)))
        }

        /**
         * The universal audio branch.
         *
         * ByteDanceSeedAudio is ComfyUI's built-in universal audio generator: one prompt can carry
         * dialogue, music, ambience and effects. VideoCraft keeps those as separate stages, so the
         * graph uses one node for dialogue, one for music and one for ambience, then applies the
         * creator's three volume levels and merges them. The clip chain is score-only by definition,
         * so it gets EmptyAudio instead of a speech or music node.
         */
        private fun soundtrack(project: VideoCraftProject, plan: Plan, clip: Boolean): String? {
            val tracks = mutableListOf<String>()
            if (clip) {
                tracks += add(
                    "EmptyAudio",
                    "Score-only silence",
                    JSONObject().put("duration", project.durationSeconds.toDouble())
                        .put("sample_rate", 24_000)
                        .put("channels", 1),
                )
            } else {
                if (!project.noDialogue && plan.allShots.any { shot -> shot.dialogue.any { it.text.isNotBlank() } }) {
                    val speech = audioNode("Speech — dialogue", speechPrompt(project, plan), project.seed)
                    tracks += volumeNode(speech, project.dialogueVolume, "Dialogue level")
                }
                if (project.musicVolume > 0.001f) {
                    val music = audioNode("Audio — music", musicPrompt(project, plan), project.seed + 1)
                    tracks += volumeNode(music, project.musicVolume, "Music level")
                }
                if (project.ambienceVolume > 0.001f) {
                    val ambience = audioNode("Audio — ambience", ambiencePrompt(project, plan), project.seed + 2)
                    tracks += volumeNode(ambience, project.ambienceVolume, "Ambience level")
                }
                if (tracks.isEmpty()) {
                    tracks += add(
                        "EmptyAudio",
                        "Silent soundtrack",
                        JSONObject().put("duration", project.durationSeconds.toDouble())
                            .put("sample_rate", 24_000)
                            .put("channels", 1),
                    )
                }
            }
            var mix = tracks.firstOrNull()
            for (id in tracks.drop(1)) {
                mix = add(
                    "AudioMerge",
                    "Mix soundtrack",
                    JSONObject().put("audio1", link(mix ?: id, 0))
                        .put("audio2", link(id, 0))
                        .put("merge_method", "add"),
                )
            }
            return mix
        }

        private fun audioNode(title: String, prompt: String, seed: Long): String = add(
            "ByteDanceSeedAudio",
            title,
            JSONObject().put("text_prompt", prompt.take(3000))
                .put("reference_mode", "text only")
                .put("sample_rate", "24000")
                .put("speech_rate", 0)
                .put("loudness_rate", 0)
                .put("pitch_rate", 0)
                .put("seed", seed.coerceIn(0L, 2_147_483_647L))
                .put("model", "seed-audio-1.0-multilingual"),
        )

        private fun volumeNode(audio: String, gain: Float, title: String): String {
            val db = if (gain <= 0.001f) -100
            else (20.0 * log10(gain.toDouble())).roundToInt().coerceIn(-100, 100)
            return add(
                "AudioAdjustVolume",
                title,
                JSONObject().put("audio", link(audio, 0)).put("volume", db),
            )
        }

        private fun add(classType: String, title: String, inputs: JSONObject): String {
            val id = (nextId++).toString()
            nodes.put(
                id,
                JSONObject()
                    .put("class_type", classType)
                    .put("inputs", inputs)
                    .put("_meta", JSONObject().put("title", title)),
            )
            return id
        }

        private fun link(id: String, slot: Int): JSONArray = JSONArray(listOf(id, slot))
    }

    private fun graph(project: VideoCraftProject, mode: String, plan: Plan): JSONObject =
        Graph(project, mode, plan).prompt()

    // ── Metadata: everything the graph cannot say ──────────────────────────────

    private fun metadata(
        project: VideoCraftProject,
        mode: String,
        characterInjection: Boolean,
        plan: Plan,
    ): JSONObject {
        val clip = mode == VideoCraftModels.MODE_VIDEO
        val models = JSONObject().put("text", textModel())
        if (clip) {
            models.put("video", model("video", VideoCraftModels.Kind.VIDEO))
        } else {
            models.put("image", model("image", VideoCraftModels.Kind.IMAGE))
            models.put("frameInterpolator", model("frameInterpolator", VideoCraftModels.Kind.INTERPOLATION))
            models.put("audio", model("audio", VideoCraftModels.Kind.AUDIO_GEN).put("comfyNode", "ByteDanceSeedAudio"))
            models.put("speech", model("speech", VideoCraftModels.Kind.SPEECH).put("comfyNode", "ByteDanceSeedAudio"))
        }

        val parameters = project.toJson()
            .put("characterInjection", characterInjection)
            .put("mode", mode)
            .put("modeLabel", modeLabel(mode))
            // The clip chain has no mouths, so an export from it is score-only whether or not a
            // caller remembered to set the flag before handing the project over.
            .put("noDialogue", clip || project.noDialogue)
            .put("videoTypePhrase", VideoCraftStyles.phraseFor(project.videoType))

        val pipeline = JSONArray()
        pipeline.put(
            stage(
                1, "story_bible", "text", models.optJSONObject("text"),
                "The text model writes the film's logline, visual style, palette, characters and locations.",
                JSONObject().put("temperature", project.temperature.toDouble())
                    .put("maxTokens", 900)
                    .put("prompt", biblePrompt(project)),
            ),
        )
        pipeline.put(
            stage(
                2, "scene_breakdown", "text", models.optJSONObject("text"),
                "The text model turns the bible into timed scenes, capped by maxScenes.",
                JSONObject().put("maxScenes", project.maxScenes)
                    .put("requestedScenes", requestedScenes(project))
                    .put("temperature", project.temperature.toDouble())
                    .put("prompt", scenesPrompt(project, plan.bible)),
            ),
        )
        pipeline.put(
            stage(
                3, "shot_planning", "text", models.optJSONObject("text"),
                if (clip) "Every scene's shot list is planned up front, then the text model is released before clip sampling."
                else "Each scene's shot list is planned when the scene is reached; a killed render keeps the shots it already paid for.",
                JSONObject().put("adaptive", project.adaptive)
                    .put("manualClipsPerScene", project.manualClipsPerScene)
                    .put("maxShotsPerScene", if (project.adaptive) 6 else min(8, project.manualClipsPerScene))
                    .put("temperature", project.temperature.toDouble())
                    .put("dialogue", !project.noDialogue)
                    .put("shots", plan.shots.values.flatten().size),
            ),
        )
        if (clip) {
            pipeline.put(
                stage(
                    4, "clip_generation", "video", models.optJSONObject("video"),
                    "The selected clip model draws each shot as one take. No image model, interpolator, character cutout or speech model is opened.",
                    JSONObject().put("width", project.width)
                        .put("height", project.height)
                        .put("fps", project.fps)
                        .put("steps", project.imageSteps)
                        .put("guidance", project.imageGuidance.toDouble())
                        .put("seed", project.seed)
                        .put("shots", plan.allShots.size)
                        .put("promptRule", "project prompt + shot description + scene location"),
                ),
            )
            pipeline.put(
                stage(
                    5, "score_bed", "native", null,
                    "The take plays over VideoCraft's score-only bed; dialogue is disabled for this chain.",
                    JSONObject().put("noDialogue", true)
                        .put("fps", project.fps)
                        .put("comfyNode", "EmptyAudio"),
                ),
            )
        } else {
            pipeline.put(
                stage(
                    4, "reference_images", "image", models.optJSONObject("image"),
                    "Character sheets and location stills anchor palette, light and framing for every later keyframe.",
                    JSONObject().put("referencePrompts", JSONArray(VideoCraftPlanner.referencePrompts(project, plan.bible).map { (key, prompt) ->
                        JSONObject().put("key", key).put("prompt", prompt)
                    })),
                ),
            )
            if (characterInjection) {
                pipeline.put(
                    stage(
                        5, "character_injection", "image", models.optJSONObject("image"),
                        "Each cast member's reference is matted to a cutout and composited into the starter frame before img2img.",
                        JSONObject().put("enabled", true)
                            .put("characters", JSONArray(plan.bible.characters.map { it.name }))
                            .put("minimumDenoise", 0.55),
                    ),
                )
            }
            pipeline.put(
                stage(
                    if (characterInjection) 6 else 5,
                    "keyframes", "image", models.optJSONObject("image"),
                    "Each shot is asked for at its motion-scaled keyframe count, then scored against the shot and retried up to three times below the CLIP threshold.",
                    JSONObject().put("width", project.width)
                        .put("height", project.height)
                        .put("fps", project.fps)
                        .put("keyframesPerSecond", project.keyframesPerSecond)
                        .put("adaptive", project.adaptive)
                        .put("manualKeyframesPerClip", project.manualKeyframesPerClip)
                        .put("denoise", project.denoise)
                        .put("steps", project.imageSteps)
                        .put("guidance", project.imageGuidance)
                        .put("clipThreshold", project.clipThreshold)
                        .put("seed", project.seed)
                        .put("promptRule", "Film still + camera + motion + location + cast + bible style + requested treatment + look + keyframe number"),
                ),
            )
            pipeline.put(
                stage(
                    if (characterInjection) 7 else 6,
                    "interpolation", "interpolation", models.optJSONObject("frameInterpolator"),
                    "The interpolator fills the frames between keyframes at the chosen quality.",
                    JSONObject().put("quality", project.interpolationQuality)
                        .put("fps", project.fps)
                        .put("keyframesPerSecond", project.keyframesPerSecond)
                        .put("multiplier", multiplier(project)),
                ),
            )
            pipeline.put(
                stage(
                    if (characterInjection) 8 else 7,
                    "speech_synthesis", "speech", models.optJSONObject("speech"),
                    if (project.noDialogue) "Skipped: this is a score-only film."
                    else "Each dialogue line is spoken once per render and cached by the engine; the universal graph performs one ByteDanceSeedAudio speech pass.",
                    JSONObject().put("noDialogue", project.noDialogue)
                        .put("autoVoices", project.autoVoices)
                        .put("voiceIds", JSONArray(project.voiceIds))
                        .put("lines", plan.allShots.sumOf { it.dialogue.size }),
                ),
            )
            pipeline.put(
                stage(
                    if (characterInjection) 9 else 8,
                    "soundtrack", "audio", models.optJSONObject("audio"),
                    "Dialogue, per-scene ambience and music are rendered by the universal ByteDanceSeedAudio node, levelled with AudioAdjustVolume, and overlaid with AudioMerge.",
                    JSONObject().put("audioScope", project.audioScope)
                        .put("dialogueVolume", project.dialogueVolume.toDouble())
                        .put("musicVolume", project.musicVolume.toDouble())
                        .put("ambienceVolume", project.ambienceVolume.toDouble())
                        .put("noDialogue", project.noDialogue)
                        .put("comfyNodes", JSONArray(listOf("ByteDanceSeedAudio", "AudioAdjustVolume", "AudioMerge"))),
                ),
            )
        }
        pipeline.put(
            stage(
                if (clip) 6 else if (characterInjection) 10 else 9,
                "assembly", "native", null,
                "Frames are muxed with the soundtrack at the film's frame rate and resolution.",
                JSONObject().put("width", project.width)
                    .put("height", project.height)
                    .put("fps", project.fps)
                    .put("durationSeconds", project.durationSeconds.toDouble())
                    .put("outputPath", project.outputPath),
            ),
        )

        return JSONObject()
            .put("format", FORMAT)
            .put("exporter", "Prism VideoCraft")
            .put("generatedAt", System.currentTimeMillis())
            .put("mode", mode)
            .put("modeLabel", modeLabel(mode))
            .put(
                "comfyui",
                JSONObject().put("endpoint", "POST /prompt")
                    .put("body", "This file")
                    .put("promptFormat", "API format: top-level node id -> { class_type, inputs }; links are [sourceNodeId, outputSlot]")
                    .put("requiredCustomNodes", if (clip) JSONArray(listOf("ComfyUI-VideoHelperSuite (VHS_VideoCombine)"))
                    else JSONArray(listOf("ComfyUI-Frame-Interpolation (RIFE VFI)", "ComfyUI-VideoHelperSuite (VHS_VideoCombine)")))
                    .put(
                        "universalNodes",
                        JSONArray(
                            listOf(
                                "TextGenerateV2 — story bible, scenes and shots",
                                "CLIPLoader — text model",
                                "ByteDanceSeedAudio — speech, music and ambience",
                                "AudioAdjustVolume — dialogue/music/ambience levels",
                                "AudioMerge — soundtrack mix",
                                "EmptyAudio — the clip chain's score-only silence",
                                "PreviewAny — planner output",
                            ),
                        ),
                    )
                    .put(
                        "note",
                        if (clip) {
                            "The planner runs through TextGenerateV2 and PreviewAny. The clip chain is score-only, so EmptyAudio is muxed into VHS_VideoCombine.audio. The saved Prism models are listed in models and pipeline for users who want to replace the universal nodes with their own loaders."
                        } else {
                            "The picture and sound branches are one graph: the planner runs through TextGenerateV2 and PreviewAny, speech/music/ambience run through ByteDanceSeedAudio and are mixed into VHS_VideoCombine.audio. The saved Prism models are listed in models and pipeline for users who want to replace the universal nodes with their own loaders."
                        },
                    ),
            )
            .put("parameters", parameters)
            .put("models", models)
            .put("plan", planJson(project, plan))
            .put("planner", plannerJson(project, plan))
            .put("pipeline", pipeline)
    }

    private fun planJson(project: VideoCraftProject, plan: Plan): JSONObject {
        val refs = JSONObject()
        project.references.forEach { (key, path) -> refs.put(key, path) }
        return JSONObject()
            .put("source", plan.source)
            .put("note", if (plan.source == "project") "The project's saved plan; this is what the render used."
            else "A deterministic preview of the plan VideoCraft uses when the text model is unavailable. The active text model writes the real bible and shot lists when the render starts.")
            .put("bible", plan.bible.toJson())
            .put("scenes", JSONArray(plan.scenes.map { it.toJson() }))
            .put("shots", JSONArray(plan.allShots.map { it.toJson() }))
            .put("clips", JSONArray(project.clips.map { it.toJson() }))
            .put("references", refs)
    }

    private fun plannerJson(project: VideoCraftProject, plan: Plan): JSONObject {
        val shotPrompts = JSONArray()
        for (scene in plan.scenes) {
            shotPrompts.put(
                JSONObject().put("scene", scene.number)
                    .put("prompt", shotsPrompt(project, plan.bible, scene)),
            )
        }
        return JSONObject()
            .put("system", PLANNER_SYSTEM)
            .put("bibleSchema", BIBLE_SCHEMA)
            .put("scenesSchema", SCENES_SCHEMA)
            .put("shotsSchema", SHOTS_SCHEMA)
            .put("biblePrompt", biblePrompt(project))
            .put("scenesPrompt", scenesPrompt(project, plan.bible))
            .put("shotPrompts", shotPrompts)
            .put("referencePrompts", JSONArray(VideoCraftPlanner.referencePrompts(project, plan.bible).map { (key, prompt) ->
                JSONObject().put("key", key).put("prompt", prompt)
            }))
    }

    // ── Planner text, mirroring VideoCraftPlanner ──────────────────────────────

    private const val PLANNER_SYSTEM =
        "You are Prism's film planner. You reply with a single JSON object and nothing else.\n" +
            "Never use markdown fences, commentary, or trailing commas. All durations are seconds as numbers.\n" +
            "The visual style, character descriptions and locations you invent must be concrete enough to be drawn."

    private const val BIBLE_SCHEMA = """
{
  "logline": "one sentence",
  "style": "visual style, lens, lighting, colour treatment",
  "palette": ["#RRGGBB", "#RRGGBB", "#RRGGBB", "#RRGGBB"],
  "characters": [
    {"name": "short name", "description": "fixed visual description: age, build, face, hair, clothing, distinguishing features",
     "palette": ["#RRGGBB"],
     "gender": "female | male", "nationality": "where they are from",
     "language": "the language they speak", "ethnicity": "their ethnicity"}
  ],
  "locations": [
    {"name": "short name", "description": "fixed visual description: architecture, terrain, time of day, weather, light", "palette": ["#RRGGBB"]}
  ]
}
"""

    private const val SCENES_SCHEMA = """
{
  "scenes": [
    {"number": 1, "slug": "short title", "location": "location name from the bible",
     "characters": ["character name from the bible"], "mood": "one or two words",
     "summary": "one sentence of action", "duration": 4.0}
  ]
}
"""

    private const val SHOTS_SCHEMA = """
{
  "shots": [
    {"number": 1, "description": "what the camera sees, concrete and drawable",
     "camera": "wide | medium | close | tracking | low angle | aerial", "motion": "static | slow | moderate | fast | extreme",
     "duration": 2.5,
     "dialogue": [{"speaker": "name", "text": "spoken line", "start": 0.0, "duration": 1.5}],
     "ambience": "rain on metal, distant traffic", "music": "low strings, slow pulse"}
  ]
}
"""

    private fun biblePrompt(project: VideoCraftProject): String = buildString {
        appendLine("Create the story bible for a ${project.durationSeconds.roundToInt()}-second film.")
        appendLine("Prompt: ${project.prompt}")
        if (project.style.isNotBlank()) appendLine("Requested style: ${project.style}")
        appendLine("Return JSON matching exactly this schema:")
        appendLine(BIBLE_SCHEMA)
        appendLine("Use 1-3 characters and 1-4 locations. Give every character and location a seed-friendly visual description.")
        appendLine("Fill gender, nationality, language and ethnicity for each character: they decide which voice speaks that part.")
    }

    private fun scenesPrompt(project: VideoCraftProject, bible: StoryBible): String = buildString {
        val wanted = requestedScenes(project)
        appendLine("Write $wanted scenes for this film. Their durations must add up to ${project.durationSeconds} seconds.")
        appendLine("Story bible: ${bible.toJson()}")
        appendLine("Prompt: ${project.prompt}")
        appendLine("Return JSON matching exactly this schema:")
        appendLine(SCENES_SCHEMA)
        appendLine("Use only the characters and locations named in the bible.")
    }

    private fun shotsPrompt(project: VideoCraftProject, bible: StoryBible, scene: Scene): String = buildString {
        val wanted = if (project.adaptive) {
            max(1, min(6, (scene.duration / 3f).roundToInt()))
        } else {
            max(1, min(8, project.manualClipsPerScene))
        }
        appendLine("Write $wanted shots for scene ${scene.number}: ${scene.slug}.")
        appendLine("Its duration is ${scene.duration} seconds; the shot durations must add up to that.")
        appendLine("Location: ${scene.location}. Character(s): ${scene.characters.joinToString()}.")
        appendLine("Mood: ${scene.mood}. Action: ${scene.summary}. Visual style: ${bible.style}.")
        appendLine("Return JSON matching exactly this schema:")
        appendLine(SHOTS_SCHEMA)
        if (project.noDialogue) {
            appendLine("This film has NO spoken dialogue: leave every shot's dialogue array empty.")
        } else {
            appendLine("Give at least one shot a spoken line when a character is present; otherwise leave dialogue empty.")
        }
    }

    private fun requestedScenes(project: VideoCraftProject): Int =
        max(1, min(project.maxScenes, max(1, (project.durationSeconds / 5f).roundToInt())))

    // The graph prompts below deliberately omit the fallback plan: the preceding node supplies
    // the generated bible or scene plan through TextGenerateV2's system_prompt input.
    private fun plannerScenesPrompt(project: VideoCraftProject): String = buildString {
        appendLine("Using the story bible supplied in the system prompt, write ${requestedScenes(project)} scenes for this film.")
        appendLine("Their durations must add up to ${project.durationSeconds} seconds.")
        appendLine("Prompt: ${project.prompt}")
        appendLine("Return JSON matching exactly this schema:")
        appendLine(SCENES_SCHEMA)
        appendLine("Use only the characters and locations named in the bible.")
    }

    private fun plannerShotsPrompt(project: VideoCraftProject, scene: Scene): String = buildString {
        val wanted = if (project.adaptive) {
            max(1, min(6, (scene.duration / 3f).roundToInt()))
        } else {
            max(1, min(8, project.manualClipsPerScene))
        }
        appendLine("Using the scene plan supplied in the system prompt, write $wanted shots for scene ${scene.number}: ${scene.slug}.")
        appendLine("The scene duration is ${scene.duration} seconds; the shot durations must add up to that.")
        appendLine("Return JSON matching exactly this schema:")
        appendLine(SHOTS_SCHEMA)
        if (project.noDialogue) {
            appendLine("This film has NO spoken dialogue: leave every shot's dialogue array empty.")
        } else {
            appendLine("Give at least one shot a spoken line when a character is present; otherwise leave dialogue empty.")
        }
    }

    // ── Prompts for the universal audio nodes ──────────────────────────────────

    private fun speechPrompt(project: VideoCraftProject, plan: Plan): String = buildString {
        append("Speak the following dialogue for a ${project.durationSeconds.roundToInt()}-second film. ")
        append("Use a distinct, natural voice for each named speaker; match the character descriptions. ")
        for (character in plan.bible.characters) {
            val voice = listOf(character.gender, character.language, character.nationality, character.ethnicity)
                .filter { it.isNotBlank() }
                .joinToString(", ")
            append(character.name)
            if (voice.isNotEmpty()) append(" ($voice)")
            append(": ${character.description}. ")
        }
        for (shot in plan.allShots) {
            for (line in shot.dialogue) {
                if (line.text.isBlank()) continue
                append("${line.speaker}: \"${line.text}\" at ${line.start} seconds for ${line.duration} seconds. ")
            }
        }
        append("Do not add narration or dialogue that is not written here.")
    }

    private fun musicPrompt(project: VideoCraftProject, plan: Plan): String = buildString {
        append("Create a continuous cinematic music bed for a ${project.durationSeconds.roundToInt()}-second film. ")
        append("Visual style: ${plan.bible.style}. ")
        append("Keep the score under the dialogue and let it continue across scene changes. ")
        for (scene in plan.scenes) {
            val music = plan.shots[scene].orEmpty().map { it.music }.filter { it.isNotBlank() }.distinct()
            append("Scene ${scene.number} (${scene.slug}, ${scene.mood}): ${music.joinToString("; ").ifBlank { "restrained score" }}. ")
        }
    }

    private fun ambiencePrompt(project: VideoCraftProject, plan: Plan): String = buildString {
        append("Create seamless location ambience for a ${project.durationSeconds.roundToInt()}-second film. ")
        append("No dialogue, no music, no narration. ")
        for (scene in plan.scenes) {
            val ambience = plan.shots[scene].orEmpty().map { it.ambience }.filter { it.isNotBlank() }.distinct()
            append("Scene ${scene.number} (${scene.location}): ${ambience.joinToString("; ").ifBlank { "quiet room tone" }}. ")
        }
    }

    // ── Prompts the engine sends to the image/clip models ──────────────────────

    private fun keyframePrompt(
        project: VideoCraftProject,
        bible: StoryBible,
        scene: Scene,
        shot: Shot,
        key: Int,
    ): String {
        val location = bible.locations.firstOrNull { it.name == scene.location }
        val cast = bible.characters.filter { scene.characters.contains(it.name) }
        val style = bible.style.ifBlank { project.style }
        return buildString {
            append("Film still: ${shot.description}. ")
            append("Camera: ${shot.camera}. Motion: ${shot.motion.label}. ")
            if (location != null) append("Location: ${location.name}, ${location.description}. ")
            if (cast.isNotEmpty()) {
                append("Characters: ")
                append(cast.joinToString("; ") { "${it.name} — ${it.description}" })
                append(". ")
            }
            if (style.isNotBlank()) append("Visual style: $style. ")
            if (project.style.isNotBlank() && project.style != style) {
                append("Requested treatment: ${project.style}. ")
            }
            val look = VideoCraftStyles.phraseFor(project.videoType)
            if (look.isNotEmpty()) append("Format: $look. ")
            append("Keyframe ${key + 1}; consistent faces, wardrobe, palette and light across shots.")
        }
    }

    private fun clipPrompt(project: VideoCraftProject, scene: Scene, shot: Shot): String = buildString {
        append(project.prompt.trim().trimEnd('.'))
        append(". ")
        shot.description.trim().takeIf { it.isNotEmpty() }?.let { append(it.trimEnd('.')).append(". ") }
        scene.location.trim().takeIf { it.isNotEmpty() }?.let { append("At ").append(it).append('.') }
    }.trim()

    // ── Model and schedule facts ────────────────────────────────────────────────

    private fun textModel(): JSONObject {
        val mode = runCatching { PrismSettings.getAiMode() }.getOrDefault("")
        val backend = when (mode) {
            PrismSettings.AI_MODE_CLOUD -> "cloud"
            PrismSettings.AI_MODE_LOCAL_CLOUD -> "ollama"
            else -> "local"
        }
        val path = textPath()
        val name = runCatching { VideoCraftModels.summaryText() }.getOrDefault("None selected")
        return JSONObject()
            .put("role", "text")
            .put("kind", "text")
            .put("family", "Language model")
            .put("name", name)
            .put("path", path)
            .put("backend", backend)
            .put("comfyLoader", "CLIPLoader")
            .put("comfyNode", "TextGenerateV2")
            .put("used", true)
            .put("stages", JSONArray(listOf("story_bible", "scene_breakdown", "shot_planning")))
    }

    private fun textPath(): String = runCatching {
        when (PrismSettings.getAiMode()) {
            PrismSettings.AI_MODE_CLOUD -> PrismSettings.getActiveCloudModel()?.modelId.orEmpty()
            PrismSettings.AI_MODE_LOCAL_CLOUD -> PrismSettings.getSelectedOllamaEndpoint()
                ?.let { "${it.host}:${it.port}/${it.model}" }.orEmpty()
            else -> PrismSettings.getLocalAiModelPath()
        }
    }.getOrDefault("")

    private fun textComfyName(): String {
        val mode = runCatching { PrismSettings.getAiMode() }.getOrDefault("")
        if (mode == PrismSettings.AI_MODE_CLOUD || mode == PrismSettings.AI_MODE_LOCAL_CLOUD) {
            return "PUT_TEXT_MODEL_HERE.safetensors"
        }
        val file = File(textPath())
        return file.name.takeIf { it.isNotBlank() } ?: "PUT_TEXT_MODEL_HERE.safetensors"
    }

    private fun clipTypeFor(): String {
        val name = textComfyName().lowercase()
        return when {
            "gemma" in name -> "lumina2"
            "qwen" in name -> "qwen_image"
            "t5" in name -> "sd3"
            "llama" in name -> "hidream"
            "gpt-oss" in name || "gpt_oss" in name -> "lens"
            else -> "lumina2"
        }
    }

    private fun model(role: String, kind: VideoCraftModels.Kind): JSONObject {
        val path = runCatching { VideoCraftModels.activePath(kind) }.getOrDefault("")
        val name = runCatching { VideoCraftModels.summary(kind) }.getOrDefault("None selected")
        return JSONObject()
            .put("role", role)
            .put("kind", kind.type)
            .put("family", kind.label)
            .put("name", name)
            .put("path", path)
            .put("used", true)
    }

    private fun comfyName(project: VideoCraftProject, kind: VideoCraftModels.Kind, fallback: String): String {
        val path = runCatching { VideoCraftModels.activePath(kind) }.getOrDefault("")
        if (path.isBlank() || path == PrismSettings.CLOUD_MODEL_SENTINEL || path.startsWith("builtin:")) {
            return fallback
        }
        val file = File(path)
        return file.name.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun interpolationName(project: VideoCraftProject): String {
        val path = runCatching { VideoCraftModels.activePath(VideoCraftModels.Kind.INTERPOLATION) }
            .getOrDefault("")
        if (path.isBlank() || path == PrismSettings.BUILTIN_INTERPOLATION ||
            path == PrismSettings.CLOUD_MODEL_SENTINEL
        ) {
            return "rife47.pth"
        }
        return File(path).name.takeIf { it.isNotBlank() } ?: "rife47.pth"
    }

    private fun multiplier(project: VideoCraftProject): Int {
        val keysPerSecond = max(0.1f, project.keyframesPerSecond)
        return ceil(project.fps.toDouble() / keysPerSecond.toDouble()).toInt().coerceIn(2, 16)
    }

    private fun plannedKeyframes(project: VideoCraftProject, shot: Shot): Int {
        val frameCount = max(2, (shot.duration * project.fps).roundToInt())
        val wanted = if (project.adaptive) {
            (shot.duration * shot.motion.keyframesPerSecond * (project.keyframesPerSecond / 3.0)).roundToInt()
        } else {
            project.manualKeyframesPerClip
        }
        return wanted.coerceIn(1, min(frameCount, 24))
    }

    private fun seed(project: VideoCraftProject, sceneIndex: Int, shotIndex: Int, key: Int): Long =
        project.seed + sceneIndex * 7919L + shotIndex * 104729L + key * 7331L

    private fun videoTypeLabel(project: VideoCraftProject): String =
        project.videoType.trim().ifBlank { "None" }

    private fun modeLabel(mode: String): String =
        if (mode == VideoCraftModels.MODE_VIDEO) "Text + video" else "Text + image + frames"

    private fun prefix(project: VideoCraftProject): String = "videocraft/${safeStem(project)}"

    private fun fileName(project: VideoCraftProject): String = "${safeStem(project)}-comfyui.json"

    private fun safeStem(project: VideoCraftProject): String {
        val text = project.prompt.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(42)
        return text.ifBlank { project.id }
    }

    private fun stage(
        order: Int,
        name: String,
        modelRole: String,
        model: JSONObject?,
        description: String,
        inputs: JSONObject,
    ): JSONObject = JSONObject()
        .put("order", order)
        .put("stage", name)
        .put("modelRole", modelRole)
        .put("modelName", model?.optString("name").orEmpty())
        .put("description", description)
        .put("inputs", inputs)
}
