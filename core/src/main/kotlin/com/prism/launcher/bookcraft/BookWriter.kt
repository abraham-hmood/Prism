package com.prism.launcher.bookcraft

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.core.json.JSONObject
import com.prism.launcher.messaging.ImageGeneration
import com.prism.launcher.messaging.CloudAiService
import com.prism.launcher.messaging.PrismText
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class Writing(val done: Int, val total: Int, val status: String, val preview: File? = null, val running: Boolean = true)

object BookWriter {
    val styles = listOf("Comic book", "Manga", "Manhua", "Manhwa", "Ero-manga", "19-geum", "19x", "18+")
    val state = MutableStateFlow(Writing(0,1,"",running = false))
    private val busy = AtomicBoolean()
    fun hasText() = PrismText.available()
    private fun imageEngine(): String? {
        val path = PrismSettings.getLocalImageModelPath()
        if (path.startsWith("cloud:")) return "cloud"
        return ImageGeneration.engineIdForActiveModel()
            ?: PrismSettings.getActiveCloudModel(PrismSettings.KIND_IMAGE)?.let { "cloud" }
    }
    fun available() = hasText() || imageEngine() != null

    const val NOVEL = "Novel"
    fun choices(): List<String> = when {
        imageEngine() == null -> emptyList()
        hasText() -> listOf(NOVEL) + styles
        else -> styles
    }

    private fun artDirection(style: String?) = when (style) {
        "Manga", "Ero-manga" -> "Japanese manga, black and white ink, screentones, expressive line art"
        "Manhwa", "19-geum" -> "Korean manhwa webtoon, vertical panels, pastel colors, elegant clean digital line art"
        "Manhua", "19x" -> "Chinese manhua, delicate brush outlines, vibrant watercolor, luminous color gradients"
        "Comic book", "18+" -> "American comic book, bold ink contours, halftone dots, saturated primary colors"
        else -> "Illustrated novel cover"
    }

    fun generate(prompt: String, pages: Int, style: String?, notify: (Writing) -> Unit) =
        generate(prompt, BookPlan(pages), style, notify)

    fun generate(prompt: String, plan: BookPlan, style: String?, notify: (Writing) -> Unit) {
        val pages = plan.pages
        if (!busy.compareAndSet(false,true)) return
        fun update(value: Writing) {
            state.value = value
            runCatching { notify(value) }
        }
        try {
            val title = plan.title.trim().ifBlank {
                prompt.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(80)
            }
            require(title.isNotBlank()) { "Enter a title or a prompt." }
            val engine = imageEngine()
            val novel = style == null || style == NOVEL
            val text = hasText()
            require(if (novel) text else style in styles && engine != null) { "Select a model in Models first." }
            val premise = listOf(title, prompt.trim()).distinct().filter(String::isNotBlank).joinToString("\n")
            val bible = if (!novel && text) {
                update(Writing(0,pages+1,"Planning characters and story · $pages pages left"))
                StoryBible.create(plan, premise) { done ->
                    update(Writing(0,pages+1,"Planning scenes · $done/$pages ready"))
                }
            } else null
            update(Writing(0,pages+1,"Preparing cover · $pages pages left"))
            val visual = artDirection(style)
            Library.save(title) {
                author = "BookCraft"
                bible?.let { File(dir, "story.json").writeText(it.save(plan)) }
                File(dir,"chapters.txt").writeText((1..pages).filter {
                    it == 1 || plan.act(it) != plan.act(it-1)
                }.joinToString("\n"))
                fun draw(file: File, instructions: String) {
                    check(engine != null && ImageGeneration.byId(engine) != null) { "Selected image engine is unavailable." }
                    val request = listOfNotNull(visual, premise, instructions, bible?.looks, style?.let { "Style: $it" })
                        .joinToString("\n")
                    val image = if (engine == "cloud") {
                        // CPU-backed endpoints can spend several minutes on a single page.
                        val model = checkNotNull(PrismSettings.getActiveCloudModel(PrismSettings.KIND_IMAGE))
                        val result = CloudAiService.fetchImageResult(
                            model.baseUrl, model.apiKey, request, model.modelId, timeoutMs = 600_000
                        )
                        checkNotNull(result.image) { result.detail.ifBlank { "Image generation failed" } }
                    } else {
                        val current = state.value
                        val result = ImageGeneration.generate(request, engineId = engine, onProgress = { fraction ->
                            val percent = (fraction * 100).toInt()
                            update(current.copy(status = "${current.status} · $percent%"))
                        })
                        checkNotNull(result.image) { result.error ?: "Image generation failed" }
                    }
                    check(PrismPlatform.images.encodePng(image,file)) { "Unable to save illustration" }
                }
                val cover = File(dir,"cover.png")
                if (engine != null) draw(cover,"Portrait book cover, single scene, striking composition.")
                else runCatching { searchCover(title)?.let { picture(it,true) } }
                var preview = cover.takeIf(File::exists) ?: File(dir,"title.txt").apply { writeText(title) }
                var previous = ""
                for (i in 1..pages) {
                    val act = plan.act(i)
                    update(Writing(i,pages+1,"Cover ready · chapter $act/${plan.chapters} · page $i/$pages",preview))
                    if (novel) {
                        previous = StoryBible.prose(i,plan,premise,previous)
                        preview = next("txt").apply { writeText(previous) }
                    } else {
                        preview = next()
                        val scene = bible?.scenes?.get(i-1) ?: when (i) {
                            pages -> "resolution, close-up"
                            1 -> "opening, establishing shot"
                            else -> "rising action, medium shot"
                        }
                        draw(preview, "One scene, page $i of $pages, act $act. $scene")
                    }
                    if (i == pages) update(Writing(pages,pages+1,"Saving $pages pages",preview))
                }
            }
            update(state.value.copy(done=pages+1,status="Cover and $pages pages saved",running=false))
        } catch (e: Exception) {
            update(state.value.copy(status=e.message ?: "Generation failed",preview=null,running=false))
        } finally {
            busy.set(false)
        }
    }

    private val http by lazy { OkHttpClient.Builder().callTimeout(10,TimeUnit.SECONDS).build() }
    private fun searchCover(title: String): ByteArray? {
        fun fetch(url: String): ByteArray? {
            val request = Request.Builder().url(url).header("User-Agent","PrismBookCraft/1.0").build()
            return http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                if (body.source().request(5_000_001)) return null
                body.bytes()
            }
        }
        val words = title.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 3 }.take(4).joinToString(" ").ifBlank { title }
        if (words.isEmpty()) return null
        val query = URLEncoder.encode("$words filetype:bitmap","UTF-8")
        val result = fetch("https://commons.wikimedia.org/w/api.php?action=query&format=json&formatversion=2" +
            "&generator=search&gsrnamespace=6&gsrlimit=5&gsrsearch=$query&prop=imageinfo&iiprop=url&iiurlwidth=640") ?: return null
        val pages = JSONObject(result.toString(Charsets.UTF_8)).getJSONObject("query").getJSONArray("pages")
        for (i in 0 until pages.length()) {
            val url = pages.getJSONObject(i).getJSONArray("imageinfo").getJSONObject(0).optString("thumburl")
            if (url.startsWith("https://upload.wikimedia.org/") || url.startsWith("https://thumb.wikimedia.org/")) {
                fetch(url)?.let { return it }
            }
        }
        return null
    }
}
