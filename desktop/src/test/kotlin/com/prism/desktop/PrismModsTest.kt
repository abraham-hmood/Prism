package com.prism.desktop

import com.prism.core.*
import com.prism.launcher.*
import com.prism.launcher.minigames.*
import java.io.File
import org.junit.Test
import kotlin.test.*

class PrismModsTest {
    @Test fun samplePackages() {
        val old=PrismPlatform.host
        val root=kotlin.io.path.createTempDirectory("mod-test").toFile()
        val host=JvmHost(rootOverride=root)
        PrismPlatform.host=host
        try {
            val samples=File(System.getProperty("prism.sample.mods"))
            for(file in listOf("gentle.jar","quiet.jar")) DesktopMods.install(File(samples,file))
            val items=DesktopMods.refresh()
            assertEquals(2,items.size)
            assertTrue(items.none { PrismMods.enabled(it.entry) })
            val gentle=items.single { it.entry.name=="Gentle Pong" }.entry
            val quiet=items.single { it.entry.name=="Quiet Arcade" }.entry
            fun speed()=Pong.newGame(42).let { kotlin.math.abs(it.ballVx) }
            fun audible()=MinigameMusic.renderBar("pong",0.5f,0).any { it.toInt()!=0 }
            assertEquals(5.2,speed(),0.001)
            assertTrue(audible())
            assertTrue(PrismMods.enable(gentle,host))
            assertEquals(3.0,speed(),0.001)
            assertTrue(audible())
            assertTrue(PrismMods.enable(quiet,host))
            assertFalse(audible())
            PrismMods.disable(gentle)
            assertEquals(5.2,speed(),0.001)
            assertFalse(audible())
            val original=items.single { it.entry==quiet }.jar
            original.appendBytes(byteArrayOf(0))
            DesktopMods.refresh()
            assertTrue(audible())
            assertFalse(PrismMods.enable(quiet,host))
            val replacement=DesktopMods.refresh().single { it.entry.id==quiet.id }.entry
            assertFalse(PrismMods.enabled(replacement))
            assertTrue(PrismMods.enable(replacement,host))
            original.delete()
            DesktopMods.refresh()
            assertTrue(audible())
            var calls=0
            val fake=PrismMods.Entry("fake","Settings","1") {
                calls++
                java.util.function.BiFunction { event,_ -> when(event) {
                    "settings" -> setOf("inference_threads","agentic_tools_enabled")
                    "setting.inference_threads" -> 1
                    "setting.agentic_tools_enabled" -> true
                    "page.desktop" -> "GAMES"
                    else -> null
                } }
            }
            PrismMods.reconcile(listOf(fake),host)
            assertEquals(0,calls)
            PrismSettings.setInferenceThreads(4)
            PrismSettings.setAgenticToolsEnabled(false)
            assertTrue(PrismMods.enable(fake,host))
            assertEquals(1,PrismSettings.getInferenceThreads())
            assertFalse(PrismSettings.getAgenticToolsEnabled())
            assertEquals("GAMES",PrismMods.route("page.desktop","WALLET"))
            PrismMods.disable(fake)
            assertEquals(4,PrismSettings.getInferenceThreads())
        } finally {
            PrismMods.reconcile(emptyList(),host)
            PrismPlatform.host=old
            root.deleteRecursively()
        }
    }
}
