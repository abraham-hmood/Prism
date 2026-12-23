package com.prism.core

import com.prism.launcher.BatteryHistory
import kotlin.test.*

class BatteryHistoryTest {
    private val root=kotlin.io.path.createTempDirectory("battery-check").toFile()
    private val original=PrismPlatform.host
    @BeforeTest fun start() { PrismPlatform.host=JvmHost(rootOverride=root) }
    @AfterTest fun finish() {
        PrismPlatform.host=original
        root.deleteRecursively()
    }

    @Test fun historyIsBoundedAcrossRestarts() {
        val start=BatteryHistory.DAY*2
        assertTrue(BatteryHistory.record(-1,false,start).isEmpty())
        BatteryHistory.record(60,false,start)
        val first=BatteryHistory.record(58,true,start+2000)
        assertEquals(1,first.size)
        assertEquals(58,first.single().level)
        assertTrue(first.single().plugged)
        BatteryHistory.record(59,true,start+300000)
        PrismPlatform.host=JvmHost(rootOverride=root)
        assertEquals(listOf(58,59),BatteryHistory.record(101,false,start+600000).map { it.level })
        val next=BatteryHistory.record(80,false,start+BatteryHistory.DAY+3000)
        assertEquals(listOf(59,80),next.map { it.level })
        assertEquals(1,BatteryHistory.record(50,false,start).size)
    }

    @Test fun ranksAppEnergyAndSkipsUnrelatedStats() {
        val report="""
            Uid u0a23: 4.52 ( cpu=3.45 )
            Uid u0a23: 2
            Uid u1a7: 3.2e1
            Uid 1000: 0
            Screen: 48
            Uid 10144: 1.2
            Uid u0a11: unknown
        """
        assertEquals(listOf(110007 to 32.0,10023 to 4.52,10144 to 1.2),BatteryHistory.consumers(report))
    }

    @Test fun onlyAttributesObservedUnpluggedLoss() {
        val samples=listOf(BatteryHistory.Point(0,90,false), BatteryHistory.Point(100,86,false),
            BatteryHistory.Point(200,82,true),BatteryHistory.Point(300,80,false),
            BatteryHistory.Point(4000000,30,false))
        val events=listOf(10L to "one",60L to "two",85L to null)
        assertEquals(listOf("one" to 2.0,"two" to 1.0),BatteryHistory.foregroundDrops(samples,events))
    }

    @Test fun savingPreferencesStayIndependent() {
        assertFalse(BatteryHistory.chargeOnly)
        BatteryHistory.chargeOnly=true
        BatteryHistory.quietDiscovery=true
        BatteryHistory.blockPoolWork=true
        PrismPlatform.host=JvmHost(rootOverride=root)
        assertTrue(BatteryHistory.chargeOnly)
        assertTrue(BatteryHistory.quietDiscovery)
        assertTrue(BatteryHistory.blockPoolWork)
        assertFalse(BatteryHistory.quietLocation)
        assertFalse(BatteryHistory.slowMirror)
    }
}
