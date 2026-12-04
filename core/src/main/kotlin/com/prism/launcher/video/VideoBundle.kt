package com.prism.launcher.video

import java.io.File

/**
 * A video model the user supplied themselves, read as the set of files the native loader takes.
 *
 * ## Why this exists
 *
 * A clip model is not one file. stable-diffusion.cpp is handed a diffusion transformer and, for
 * every family Prism can run, the VAE that decodes it and the text encoder that reads the prompt --
 * Wan and LTX take a T5, HunyuanVideo takes a Qwen LLM beside its ByT5, AnimateDiff takes an SD 1.5
 * base plus a motion module. Prism's own downloads arrange those under fixed names in a folder, and
 * VideoCraft knew how to open those and nothing else.
 *
 * So a model the user brought themselves was refused no matter what it was: a complete Wan folder,
 * a hand-arranged LTX bundle, even a transformer sitting beside its VAE was "not a runnable video
 * model", because the check was really "is this one of Prism's own downloads". The importer offered
 * "a video model may be a GGUF file or a safetensors folder holding its encoder, decoder and
 * shards" and then nothing could ever satisfy it.
 *
 * This reads a folder the way the native loader does: by role. Names win when they are the roles
 * (`vae.safetensors`, `t5xxl.gguf`), and otherwise the ordinary file names a model repository uses
 * are matched (`t5xxl_fp16.safetensors`, `clip_vision_h.safetensors`).
 *
 * ## What it does not do
 *
 * It does not invent parts. A bundle is runnable only when the files a clip actually needs are
 * there, and [problem] names the ones that are missing -- a folder holding only the transformer gets
 * "needs its VAE and text encoder", not a render that dies inside the native loader with no
 * explanation.
 */
object VideoBundle {

    /** The roles the native video call understands, in the order a bundle reads them. */
    private val ROLES = listOf("diffusion", "model", "high_noise", "vae", "t5xxl", "llm", "clip_vision", "motion")

    /** Container formats stable-diffusion.cpp loads. */
    private val EXTENSIONS = setOf("gguf", "safetensors", "bin", "ckpt")

    /**
     * The parts of one clip model, as role -> file.
     *
     * [root] is the folder the loader reads companions from, which is also the folder the user has
     * to add a missing part to.
     */
    data class Bundle(val root: File, val roles: Map<String, File>) {

        /** "role=path" entries, the form the native video call takes. */
        fun components(): List<String> = roles.map { (role, file) -> "$role=" + file.absolutePath }

        /** The transformer itself, whatever role it was stored under. */
        val transformer: File? get() = roles["diffusion"] ?: roles["model"]
    }

    /**
     * The bundle [path] names, or null when it is not a video model at all.
     *
     * [path] may be the folder itself (an import of a safetensors pipeline) or one file inside it
     * (an import of a single transformer). A file names its own folder, because that is where its
     * VAE and text encoder are expected to live -- the same layout Prism's downloads use.
     */
    fun of(path: String): Bundle? {
        if (path.isBlank()) return null
        val file = File(path)
        val root = when {
            file.isDirectory -> file
            file.isFile -> file.parentFile ?: return null
            else -> return null
        }
        val candidates = root.listFiles { candidate ->
            candidate.isFile && candidate.extension.lowercase() in EXTENSIONS
        }?.sortedBy { it.name } ?: return null
        if (candidates.isEmpty()) return null

        val roles = LinkedHashMap<String, File>()
        // EXACT ROLE NAMES FIRST. A folder arranged for Prism -- or one of Prism's own downloads --
        // needs no guessing, and a file called `vae.safetensors` is never the transformer.
        for (role in ROLES) {
            candidates.firstOrNull { it.nameWithoutExtension.equals(role, ignoreCase = true) }
                ?.let { roles[role] = it }
        }
        // THEN THE NAMES REPOSITORIES ACTUALLY PUBLISH, for companions only: `t5xxl_fp16`,
        // `clip_vision_h`, `ltx_vae`. The transformer is decided below, so a model whose own name
        // contains one of these words cannot be mistaken for a companion.
        for (candidate in candidates) {
            if (candidate in roles.values) continue
            val role = keywordRole(candidate.nameWithoutExtension) ?: continue
            if (role !in roles) roles[role] = candidate
        }

        if ("diffusion" !in roles && "model" !in roles) {
            // THE FILE THE USER POINTED AT IS THE TRANSFORMER. Otherwise the largest unclaimed
            // checkpoint is: a folder's biggest file is its model, not its tokenizer or its VAE.
            val loose = candidates.filter { it !in roles.values }
            val transformer = file.takeIf { it.isFile && it.extension.lowercase() in EXTENSIONS }
                ?: loose.maxByOrNull { it.length() }
                ?: return null
            // WHICH ROLE THE LOOSE FILE PLAYS IS WHAT IT SITS BESIDE. A base checkpoint with a
            // motion module is AnimateDiff's `model`; a transformer with a VAE or text encoder is
            // `diffusion`, because a full checkpoint carries its own decoder and needs neither. A
            // lone GGUF is a transformer (that is how clip models are published); a lone
            // safetensors pipeline is treated as a checkpoint and reported as an image model
            // until its encoder and decoder arrive.
            val needsEncoder = roles.containsKey("vae") || roles.containsKey("t5xxl") || roles.containsKey("llm")
            val role = when {
                roles.containsKey("motion") -> "model"
                needsEncoder -> "diffusion"
                transformer.extension.lowercase() == "gguf" -> "diffusion"
                else -> "model"
            }
            roles[role] = transformer
        }

        return Bundle(root, roles.toList().sortedBy { (role, _) -> ROLES.indexOf(role) }.toMap())
    }

    /**
     * What [bundle] still needs before a clip can be drawn, or null when every part is there.
     *
     * The sentence is written to follow "The selected video model (...)" in the gate, and it names
     * the role file rather than the family, because the fix is to put a file in a folder.
     */
    fun problem(bundle: Bundle): String? {
        val roles = bundle.roles
        val where = bundle.root.absolutePath
        // ANIMATEDIFF IS TWO FILES AND NO VAE: the motion module is applied to an SD 1.5 base,
        // which carries its own decoder.
        if (roles.containsKey("motion")) {
            return if (roles.containsKey("model")) null
            else "needs its base checkpoint: put the Stable Diffusion model beside motion.safetensors in $where."
        }
        if (!roles.containsKey("diffusion")) {
            return if (roles.containsKey("model")) {
                "is a Stable Diffusion checkpoint, not a clip model. Import it as an Image model."
            } else {
                "has no clip transformer in $where."
            }
        }
        val missing = ArrayList<String>(2)
        if (!roles.containsKey("vae")) missing += "its VAE (vae.safetensors)"
        // EVERY TRANSFORMER PRISM RUNS READS ITS PROMPT THROUGH A SEPARATE ENCODER: a T5 for Wan
        // and LTX, a Qwen LLM for HunyuanVideo and LingBot. One of the two has to be present.
        if (!roles.containsKey("t5xxl") && !roles.containsKey("llm")) {
            missing += "its text encoder (t5xxl.gguf or llm.gguf)"
        }
        if (missing.isEmpty()) return null
        return "needs " + missing.joinToString(" and ") + "; put them beside " +
            (bundle.transformer?.name ?: "the transformer") + " in $where."
    }

    /** [problem] for a path, or null when it is not a bundle at all. */
    fun problem(path: String): String? = of(path)?.let(::problem)

    /** The role a file name implies, when it is not spelled as one already. */
    private fun keywordRole(name: String): String? {
        val lower = name.lowercase()
        return when {
            lower.contains("motion") || lower.contains("animatediff") -> "motion"
            lower.contains("clip") && lower.contains("vision") -> "clip_vision"
            lower.contains("high") && lower.contains("noise") -> "high_noise"
            lower.contains("vae") -> "vae"
            lower.contains("t5") -> "t5xxl"
            lower.contains("llm") || lower.contains("gemma") -> "llm"
            else -> null
        }
    }
}
