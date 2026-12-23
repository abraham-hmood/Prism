package com.prism.desktop

import org.junit.Test
import kotlin.test.*

class DesktopBatteryTest {
    @Test fun localPowerAndAppUsage() {
        val sample=DesktopBattery.read()
        if(sample!=null) assertTrue(sample.level in 0..100)
        val ranking=DesktopBattery.ranking()
        println("Battery detected="+(sample!=null)+", energy report="+ranking.energy+", apps="+ranking.apps.size)
        assertTrue(ranking.apps.size<=20)
        assertTrue(ranking.apps.all { it.path.isNotBlank() && it.value>0 && it.value.isFinite() })
        assertTrue(ranking.apps.zipWithNext().all { (a,b) -> a.value>=b.value })
    }
}
