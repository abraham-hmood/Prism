package com.prism.launcher.heroes

import com.prism.core.PrismPlatform
import com.prism.launcher.messaging.ImageGeneration
import com.prism.launcher.messaging.ImageGenerator
import com.prism.launcher.messaging.ImageSize
import com.prism.launcher.messaging.PrismText
import com.prism.launcher.podcasts.PodcastStudio
import com.prism.launcher.podcasts.PodcastWriter
import com.prism.launcher.speech.PrismSpeaker
import com.prism.launcher.speech.VoiceCatalog
import com.prism.launcher.speech.VoiceChoices
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Banter between characters on the job, written by the active text model and spoken by the active
 * speech engine, each character in their own voice.
 *
 * It only happens when BOTH are set up. A game that half-worked -- words in bubbles nobody says, or
 * a voice reading a canned line -- would be worse than a quiet one, so without both it is off and the
 * game says why.
 */
object HeroBanter {

    data class Line(val speaker: Character, val text: String)

    /** Empty when banter can happen; otherwise what is missing, in words. */
    fun missing(): List<String> = runCatching { PodcastStudio.missingRequirements(needsWriter = true) }
        .getOrElse { listOf(it.message ?: "Banter is unavailable.") }

    fun available(): Boolean = missing().isEmpty()

    /**
     * A stable voice for [c] from the active engine's English voices, matched to the character's
     * gender where the engine says. Same character, same voice, every session.
     */
    fun voiceFor(c: Character): String {
        val all = runCatching { VoiceCatalog.all() }.getOrDefault(emptyList()).filter { !it.cloned }
        val active = runCatching { com.prism.launcher.speech.engines.SpeechEngineStore.active().id }.getOrNull()
        val engine = all.filter { it.engineId == active }.ifEmpty { all.filter { it.engineId == "kokoro" } }.ifEmpty { all }
        val english = engine.filter { it.language.contains("English", ignoreCase = true) }.ifEmpty { engine }
        val gendered = when (c.gender) {
            Gender.FEMALE -> english.filter { it.female == true }
            Gender.MALE -> english.filter { it.female == false }
            Gender.NEUTRAL -> english
        }.ifEmpty { english }
        if (gendered.isEmpty()) return VoiceChoices.resolve("")
        val pick = Math.floorMod(c.id.hashCode(), gendered.size)
        return gendered.sortedBy { it.id }[pick].id
    }

    /** Asks the text model for a short exchange. Null when it could not write one. */
    fun write(cast: List<Character>, situation: String): List<Line>? {
        if (cast.size < 2) return null
        val system = """
            You write radio chatter between costumed heroes and villains in a city-dispatch game.
            Each character speaks in their own voice, true to their biography. Keep it light, quick and in character.
            Reply with exactly ${cast.size + 1} lines and nothing else, each formatted as NAME: words.
            Each line is under 20 words. No narration, no stage directions, no emojis.
        """.trimIndent()
        val user = buildString {
            appendLine("Characters:")
            cast.forEach { appendLine("- ${it.name} (${it.primary.label}): ${it.bio}") }
            appendLine()
            appendLine("Situation: $situation")
            append("Write the chatter now.")
        }
        val reply = runCatching { PrismText.complete(system, user, 220, 0.9f) }.getOrNull() ?: return null
        if (PodcastWriter.looksLikeFailure(reply)) return null
        val byName = cast.associateBy { it.name.lowercase() }
        val lines = reply.lines().mapNotNull { raw ->
            val line = raw.trim().trimStart('-', '*', ' ').replace("**", "")
            val colon = line.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            val name = line.substring(0, colon).trim().lowercase()
            val speaker = byName[name] ?: byName.entries.firstOrNull { name.contains(it.key) || it.key.contains(name) }?.value
                ?: return@mapNotNull null
            val text = line.substring(colon + 1).trim().trim('"')
            if (text.isBlank()) null else Line(speaker, text.take(200))
        }
        return lines.takeIf { it.size >= 2 }
    }

    /**
     * Says [lines] one after another, each in its speaker's voice. [onLine] fires as each starts so
     * the map can show the bubble over the right head. Blocking; call from a worker thread.
     */
    fun speak(lines: List<Line>, cancelled: AtomicBoolean, onLine: (Line?) -> Unit) {
        for (line in lines) {
            if (cancelled.get()) break
            val voice = voiceFor(line.speaker)
            runCatching { VoiceChoices.ensureInstalled(voice) }
            onLine(line)
            val done = CountDownLatch(1)
            PrismSpeaker.speakAs(line.text, voice) { done.countDown() }
            done.await(30, TimeUnit.SECONDS)
        }
        onLine(null)
    }
}

/**
 * Photoreal portraits, painted by the active image model and kept on disk.
 *
 * A launcher cannot ship two hundred photographs of characters who do not exist, and should not
 * pretend to. What it can do is describe each one precisely -- suit colours, mask, emblem, build --
 * and let the image model the player chose paint them, once each, on request.
 */
object HeroPortraits {

    private fun dir(): File = File(PrismPlatform.host.dataDir(), "heroes/portraits").apply { mkdirs() }

    fun file(c: Character): File = File(dir(), "${c.id}.png")
    fun has(c: Character): Boolean = file(c).let { it.isFile && it.length() > 0 }

    /** Empty when a portrait can be painted, otherwise why not. */
    fun unavailableReason(): String =
        if (ImageGeneration.preferred()?.availability() is ImageGenerator.Availability.Ready) ""
        else ImageGeneration.unavailableReason().ifBlank { "No image model is active. Choose one on the Models page." }

    /**
     * A photograph, not a drawing: a real adult person in the character's costume, described the way
     * a photographer would (camera, lens, skin), never the way an illustrator would. The character's
     * name and story stay out of it -- they add nothing a camera could see, and keep the picture from
     * drifting towards any existing comic character.
     *
     * It must fit CLIP's 77 tokens: Stable Diffusion's text encoder reads no further, and a longer prompt
     * either loses its photographic half (cut off) or, encoded in chunks, dilutes the costume until the
     * person is in street clothes. So the costume comes first and every phrase is short.
     */
    fun prompt(c: Character): String {
        val look = c.look
        val age = 24 + (c.id.hashCode() and 0x7fffffff) % 26
        val person = when (c.gender) { Gender.FEMALE -> "woman"; Gender.MALE -> "man"; Gender.NEUTRAL -> "person" }
        val build = when (look.build) { Build.SLIM -> "lean"; Build.ATHLETIC -> "athletic"; Build.BULKY -> "very muscular" }
        val mask = when (look.mask) {
            Mask.NONE -> "no mask"
            Mask.DOMINO -> "domino eye mask"
            Mask.COWL -> "cowl over the upper face"
            Mask.HELMET -> "sculpted metal helmet"
            Mask.HOOD -> "deep hood"
            Mask.VISOR -> "tinted visor"
            Mask.FULL -> "full-face mask"
            Mask.HORNS -> "horned headpiece"
        }
        return buildString {
            // What a camera would see, never "superhero": the word pulls an image model towards comic iconography and
            // existing characters' logos. The role shows in the expression instead.
            append("RAW photo, waist-up portrait of a real $age-year-old $build $person in a fitted ${colourName(look.suit)} and ")
            append("${colourName(look.accent)} tactical bodysuit with seams and panels, ")
            // On the collar, not the chest: a chest emblem on a caped hero drags an image model towards existing logos.
            append("plain chest, small ${look.emblem.name.lowercase().replace('_', ' ')} pin at the collar, ")
            append(mask)
            if (look.cape) append(", heavy cloak")
            if (look.hair != 0) append(", ${colourName(look.hair)} hair")
            if (look.glow) append(", glowing ${c.primary.label.lowercase()} energy around the hands")
            append(if (c.side == Side.HERO) ", resolute expression" else ", menacing expression")
            append(", skin pores, night city bokeh, 85mm photo, film grain")
        }
    }

    /**
     * What the picture must not be: anything drawn, or any existing character's trademark. Short for the same
     * 77-token reason, and naming no characters: a list of famous heroes here pushes every portrait away from
     * looking like a costumed hero at all.
     */
    const val NEGATIVE_PROMPT = "cartoon, illustration, anime, drawing, painting, 3d render, cgi, doll, plastic skin, deformed face, " +
        "extra limbs, text, watermark, logo, chest emblem, letter on chest, s shield, bat symbol, blurry"

    /** Where a portrait painted with the app sits in the APK's assets, when one was bundled. */
    fun bundled(c: Character): String = "heroes/portraits/${c.id}.webp"

    /** Paints [c]'s portrait with the active image model. Returns an error, or null on success. Blocking. */
    fun paint(c: Character, onProgress: (Float) -> Unit = {}): String? {
        val reason = unavailableReason()
        if (reason.isNotBlank()) return reason
        val result = ImageGeneration.generate(prompt(c), onProgress = onProgress, size = ImageSize(512, 640))
        val image = result.image ?: return result.error ?: "The image model returned nothing."
        val target = file(c)
        val tmp = File(target.parentFile, target.name + ".tmp")
        if (!PrismPlatform.images.encodePng(image, tmp)) return "The portrait could not be saved."
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) return "The portrait could not be saved."
        }
        return null
    }

    fun cancel() = ImageGeneration.cancelCurrent()

    /** A plain-English name for a colour, because image models understand "crimson" better than a hex code. */
    fun colourName(argb: Int): String {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max < 45) return "black"
        if (max - min < 24) return when {
            max > 215 -> "white"
            max > 150 -> "silver"
            else -> "charcoal grey"
        }
        val hue = when (max) {
            r -> ((g - b) / (max - min).toFloat() * 60f + 360f) % 360f
            g -> (b - r) / (max - min).toFloat() * 60f + 120f
            else -> (r - g) / (max - min).toFloat() * 60f + 240f
        }
        val dark = max < 120
        val name = when {
            hue < 12 || hue >= 345 -> "red"
            hue < 35 -> "orange"
            hue < 55 -> if (dark) "bronze" else "gold"
            hue < 70 -> "yellow"
            hue < 160 -> "green"
            hue < 200 -> "teal"
            hue < 250 -> "blue"
            hue < 290 -> "purple"
            else -> "magenta"
        }
        return if (dark && name != "bronze") "dark $name" else name
    }
}
