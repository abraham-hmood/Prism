package com.prism.core

import com.prism.launcher.bookcraft.Library
import com.prism.launcher.bookcraft.CbzSource
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.*

class BookCraftTest {
    @Test fun chaptersSharePagesAndSceneControlsSetUniformActs() {
        val plan = com.prism.launcher.bookcraft.BookPlan(5,2,"Bus stop")
        assertEquals(listOf(1,1,1,2,2),(1..5).map(plan::act))
        assertEquals("2–3",plan.sceneLabel)
        assertEquals(4,plan.change(2,-1).pages)
        assertEquals(9,plan.change(1,1).pages)
        assertEquals(1,plan.change(0,-4).chapters)
        assertEquals("Bus stop",plan.change(0,1).title)
    }

    @Test fun storyKeepsOneScenePerPageInChapterOrder() {
        val story = com.prism.launcher.bookcraft.StoryBible(
            "Two commuters", "Dark coats", "A chance meeting", listOf("Wait","Talk","Board")
        )
        val json = com.prism.core.json.JSONObject(story.save(com.prism.launcher.bookcraft.BookPlan(3,2)))
        val acts = json.getJSONArray("acts")
        assertEquals(2, acts.length())
        assertEquals(2, acts.getJSONObject(0).getJSONArray("scenes").length())
        assertEquals("Board", acts.getJSONObject(1).getJSONArray("scenes").opt(0))
    }

    private val original = PrismPlatform.host
    private val folder = createTempDirectory("bookcraft").toFile()

    @BeforeTest fun setup() { PrismPlatform.host = JvmHost(rootOverride = folder) }
    @AfterTest fun cleanup() {
        PrismPlatform.host = original
        folder.deleteRecursively()
    }

    private fun png(width: Int) = ByteArrayOutputStream().also {
        val image = java.awt.image.BufferedImage(width, 12, java.awt.image.BufferedImage.TYPE_INT_RGB)
        check(javax.imageio.ImageIO.write(image, "png", it))
    }.toByteArray()

    private fun cbz(path: String): CbzSource {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for (n in listOf(10,2)) {
                out.putNextEntry(ZipEntry("pages/$n.png"))
                out.write(png(n))
                out.closeEntry()
            }
        }
        return CbzSource(path) { bytes.toByteArray().inputStream() }
    }

    @Test fun folderIsOneBookWithOrderedChaptersAndPersistentReadingState() {
        val result = Library.importCbzFolder("Series", listOf(
            cbz("Vol 2/Ch 1.cbz"), cbz("Vol 1/Ch 10.CBZ"), cbz("Vol 1/Ch 2.cbz"),
            CbzSource("Vol 1/broken.cbz") { byteArrayOf().inputStream() },
            CbzSource("ignore.txt") { fail("Not a chapter") }
        ))
        assertEquals(listOf("Vol 1/broken.cbz"),result.skipped)
        val series = Library.books().single()
        assertTrue(series.series)
        val chapters = Library.chapters(series)
        assertEquals(listOf("Vol 1/Ch 2","Vol 1/Ch 10","Vol 2/Ch 1"),chapters.map { it.title })
        assertEquals(2, chapters.first().count)
        assertEquals(2, javax.imageio.ImageIO.read(series.cover!!).width)
        assertEquals(10, javax.imageio.ImageIO.read(chapters.first().page(2)).width)
        chapters[1].markRead()
        assertEquals(listOf(false,true,false), Library.chapters(Library.books().single()).map { it.read })
        val plain = Library.importBook("plain.txt","Plain".byteInputStream()) { fail() }
        assertFalse(plain.series)
        assertEquals(2,Library.books().size)
    }

    @Test fun folderCoverTakesPriorityOverChapterThumbnail() {
        val series = Library.importCbzFolder("Series", listOf(
            cbz("Volume/Chapter.cbz"), CbzSource("cover.PNG") { png(20).inputStream() }
        )).book
        assertEquals(20, javax.imageio.ImageIO.read(series.cover!!).width)
        assertEquals(2, javax.imageio.ImageIO.read(Library.chapters(series).single().cover!!).width)
    }

    @Test fun emptyAndBrokenFoldersDoNotPublishBooks() {
        assertFailsWith<IllegalArgumentException> { Library.importCbzFolder("Empty",emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            Library.importCbzFolder("Broken",listOf(CbzSource("bad.cbz") { "bad".byteInputStream() }))
        }
        assertTrue(Library.books().isEmpty())
    }

    @Test fun epubReadsTheSpineAndMetadata() {
        val data = ByteArrayOutputStream()
        ZipOutputStream(data).use { out ->
            fun entry(path: String, text: String) {
                out.putNextEntry(ZipEntry(path))
                out.write(text.toByteArray())
                out.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfile full-path="OPS/book.opf"/></container>""")
            entry("OPS/book.opf", """<package><metadata><dc:title>Bay</dc:title><dc:creator>Liz</dc:creator></metadata>
                <manifest><item id="a" href="a.html"/><item id="b" href="b.html"/></manifest>
                <spine><itemref idref="b"/><itemref idref="a"/></spine></package>""")
            entry("OPS/a.html", "<p>End</p>")
            entry("OPS/b.html", "<p>Start</p>")
        }
        Library.importBook("test.epub",data.toByteArray().inputStream()) { fail() }
        val book = Library.books().single()
        assertEquals("Bay",book.title)
        assertEquals("Liz",book.author)
        assertEquals("Start",book.page(1).readText())
        assertEquals("End",book.page(2).readText())
    }

    @Test fun failedImportsDoNotPublishDrafts() {
        assertFails { Library.importBook("broken.epub","bad".byteInputStream()) { fail() } }
        assertFails { Library.importBook("empty.txt","".byteInputStream()) { fail() } }
        assertTrue(Library.books().isEmpty())
    }

    @Test fun paginationPreservesUnicode() {
        val text = "a".repeat(849) + "🌊" + "b".repeat(500)
        val book = Library.importBook("water.txt",text.byteInputStream()) { fail() }
        assertEquals(text,book.page(1).readText()+book.page(2).readText())
    }
}
