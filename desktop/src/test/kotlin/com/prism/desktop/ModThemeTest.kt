package com.prism.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.core.*
import com.prism.desktop.ui.*
import com.prism.launcher.BatteryHistory
import com.prism.launcher.theme.PrismThemes
import java.io.File
import org.junit.Test
import kotlin.test.*

class ModThemeTest {
    @Test fun renderPanels() {
        val old=PrismPlatform.host
        val root=kotlin.io.path.createTempDirectory("theme-test").toFile()
        try {
            PrismPlatform.host=JvmHost(rootOverride=root)
            PrismThemes.install(File(root,"themes"))
            PrismThemes.installDesktopLook()
            val base=PrismThemes.create("Settings custom")
            val custom=PrismThemes.save(base.copy(dark=base.dark.copy(
                palette=base.dark.palette.copy(card=0xff321442L,accent=0xffffbb66L),
                shape=base.dark.shape.copy(card=24)))).getOrThrow()
            val mods=DesktopMods.discover(File(System.getProperty("prism.sample.mods")))
            val time=System.currentTimeMillis()
            val points=listOf(BatteryHistory.Point(time-7200000,75,false),
                BatteryHistory.Point(time-3600000,68,false),BatteryHistory.Point(time,86,true))
            val themes=PrismThemes.all()
            assertTrue(themes.any { it.id==custom.id })
            println("Rendering "+themes.size+" themes")
            for(theme in themes) {
                assertTrue(PrismThemes.select(theme.id))
                val scene=ImageComposeScene(width=640,height=1500,density=Density(1f)) {
                    PrismTheme {
                        Column {
                            ModRow(mods.first(),true,false){}
                            ModRow(mods.last(),false,false){}
                            BatteryContent(DesktopBattery.Reading(86,true,mapOf("Charging" to "Yes")),
                                points,emptyMap(),DesktopBattery.Ranking(false,emptyList()),{},{})
                        }
                    }
                }
                try {
                    val image=scene.render(System.nanoTime())
                    val bytes=requireNotNull(image.encodeToData()).bytes
                    val bitmap=javax.imageio.ImageIO.read(bytes.inputStream())
                    val pixels=bitmap.getRGB(0,0,640,1500,null,0,640)
                    for(color in listOf(0xff219653.toInt(),0xffdf4040.toInt(),theme.dark.palette.card.toInt()))
                        assertTrue(pixels.any { it==color },theme.id+" missing "+color.toUInt().toString(16))
                    if(theme.id==custom.id || theme.id=="xos")
                        File("build/"+theme.id+"-mod-test.png").writeBytes(bytes)
                    image.close()
                } finally { scene.close() }
            }
        } finally {
            PrismPlatform.host=old
            root.deleteRecursively()
        }
    }
}
