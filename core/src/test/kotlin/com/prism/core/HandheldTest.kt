package com.prism.core

import com.prism.core.PrismPlatform
import com.prism.launcher.PrismSettings
import com.prism.launcher.handheld.ControllerProfiles
import com.prism.launcher.handheld.HandheldDetection
import com.prism.launcher.handheld.HandheldKeys
import com.prism.launcher.handheld.HandheldMap
import com.prism.launcher.handheld.HandheldModel
import com.prism.launcher.handheld.HandheldTarget
import com.prism.launcher.handheld.HidGamepad
import com.prism.launcher.handheld.Spot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The handheld console feature, checked without a console.
 *
 * Detection, the saved map and the HID report are all plain functions, which is the point: the parts
 * that can be wrong in a way nobody notices until a game refuses to see a controller are the parts
 * that do not need Android to test.
 */
class HandheldTest {

    @TempDir
    lateinit var temp: File

    private fun installHost() {
        PrismPlatform.host = JvmHost(rootOverride = temp)
    }

    @Test
    fun `a G Cloud is recognised by its build strings`() {
        val device = HandheldDetection.detect(
            manufacturer = "Logitech",
            brand = "Logitech",
            model = "G Cloud",
            deviceName = "gcloud",
            hasGamepad = true,
            hasTelephony = false,
        )
        assertNotNull(device)
        assertEquals(HandheldModel.G_CLOUD, device.model)
        assertTrue(device.isKnownModel)
    }

    @Test
    fun `a named console wins over the gamepad heuristic`() {
        // A G Cloud with a data SIM still has a Logitech build fingerprint, and "no cellular" must
        // not be the thing that decides it.
        val device = HandheldDetection.detect("Logitech", "Logitech", "G Cloud", "gcloud", false, true)
        assertNotNull(device)
        assertEquals(HandheldModel.G_CLOUD, device.model)
    }

    @Test
    fun `an unnamed console is only a console when it has a pad and no radio`() {
        val console = HandheldDetection.detect("Acme", "acme", "Pocket 9", "pocket9", true, false)
        assertNotNull(console)
        assertEquals(HandheldModel.GENERIC, console.model)

        assertNull(HandheldDetection.detect("Samsung", "samsung", "SM-S901U", "r0s", false, true))
        assertNull(HandheldDetection.detect("Samsung", "samsung", "SM-S901U", "r0s", false, false))
    }

    @Test
    fun `a phone with a paired pad is not a handheld`() {
        assertNull(HandheldDetection.detect("Google", "google", "Pixel 8", "shiba", true, true))
    }

    @Test
    fun `every default key has a default target and the map round trips`() {
        installHost()
        val defaults = HandheldMap.load()
        assertEquals(HandheldKeys.DEFAULTS.size, defaults.size, "every shipped button should have a row")
        HandheldKeys.DEFAULTS.forEach { key ->
            assertNotNull(defaults.firstOrNull { it.key.id == key.id }, "no default binding for " + key.label)
        }

        val saved = HandheldMap.setTarget(
            HandheldKeys.A,
            HandheldTarget.Tap(0.25f, 0.75f),
        )
        val reloaded = HandheldMap.load()
        assertEquals(saved.size, reloaded.size)
        val a = reloaded.first { it.key.id == HandheldKeys.A.id }
        assertEquals(HandheldTarget.Tap(0.25f, 0.75f), a.target)

        // The sticks and the D-pad are the two shapes that are not a single point, so they get
        // their own round trip rather than being assumed to work because a tap did.
        HandheldMap.setTarget(HandheldKeys.LEFT_STICK, HandheldTarget.Stick(0.2f, 0.7f, 0.3f))
        HandheldMap.setTarget(
            HandheldKeys.DPAD,
            HandheldTarget.Dpad(up = Spot(0.1f, 0.2f), right = Spot(0.3f, 0.2f)),
        )
        val again = HandheldMap.load()
        assertEquals(
            HandheldTarget.Stick(0.2f, 0.7f, 0.3f),
            again.first { it.key.id == HandheldKeys.LEFT_STICK.id }.target,
        )
        val dpad = again.first { it.key.id == HandheldKeys.DPAD.id }.target as HandheldTarget.Dpad
        assertEquals(Spot(0.1f, 0.2f), dpad.up)
        assertNull(dpad.down)
        assertEquals(Spot(0.3f, 0.2f), dpad.right)
    }

    @Test
    fun `a key added by pressing it survives a save and reload`() {
        installHost()
        val pressed = HandheldKeys.fromPressedCode(195)
        assertEquals("Button 8", pressed.label)
        HandheldMap.add(pressed)

        val saved = HandheldMap.load()
        val row = saved.firstOrNull { it.key.id == pressed.id }
        assertNotNull(row, "the button pressed on the console was not kept")
        assertEquals(195, row.key.code)
        assertEquals("Button 8", row.key.label)

        HandheldMap.remove(pressed)
        assertNull(HandheldMap.load().firstOrNull { it.key.id == pressed.id })
    }

    @Test
    fun `a shipped key keeps Prism's own label after a reword`() {
        installHost()
        // A map written by an older build, with a label that no longer matches.
        val raw = """{"version":1,"keys":[{"id":"a","label":"Old A","code":96,"kind":"BUTTON",""" +
            """"target":{"kind":"tap","x":0.5,"y":0.5}}]}"""
        PrismSettings.setHandheldKeyMap(raw)
        val row = HandheldMap.load().first()
        assertEquals("A", row.key.label)
    }

    @Test
    fun `no keys decodes to the defaults rather than an empty screen`() {
        installHost()
        PrismSettings.setHandheldKeyMap("")
        assertEquals(HandheldKeys.DEFAULTS.size, HandheldMap.load().size)
        PrismSettings.setHandheldKeyMap("{ this is not json")
        assertEquals(HandheldKeys.DEFAULTS.size, HandheldMap.load().size)
    }

    @Test
    fun `the HID report is four axes, a hat and sixteen buttons`() {
        val centre = HidGamepad.report()
        assertEquals(HidGamepad.REPORT_BYTES, centre.size)
        assertEquals(128.toByte(), centre[0], "the left stick should rest at 128")
        assertEquals(HidGamepad.HAT_NEUTRAL.toByte(), centre[4], "the D-pad should report as centred")
        assertEquals(0.toByte(), centre[5])
        assertEquals(0.toByte(), centre[6])

        val pressed = HidGamepad.report(
            leftX = -1f,
            rightY = 1f,
            hat = 2,
            buttons = (1 shl 0) or (1 shl 12),
        )
        assertEquals(1.toByte(), pressed[0])
        assertEquals(255.toByte(), pressed[3])
        assertEquals(2.toByte(), pressed[4])
        assertEquals(0x01.toByte(), pressed[5])
        assertEquals(0x10.toByte(), pressed[6])
    }

    @Test
    fun `every profile advertises a name and the same descriptor`() {
        assertTrue(ControllerProfiles.ALL.size >= 4)
        ControllerProfiles.ALL.forEach { profile ->
            assertTrue(profile.sdpName.isNotBlank(), profile.id + " has no advertised name")
            assertEquals(HidGamepad.DESCRIPTOR.size, profile.descriptor().size)
        }
        // A stored id that no longer exists must not leave the server advertising nothing.
        assertEquals(ControllerProfiles.GENERIC, ControllerProfiles.byId("nonsense"))
    }

    @Test
    fun `a stick cannot be pinched smaller than it can be used`() {
        val tiny = HandheldTarget.Stick(0.5f, 0.5f, 0.001f)
        assertEquals(0.04f, tiny.clampedRadius)
        val huge = HandheldTarget.Stick(0.5f, 0.5f, 9f)
        assertEquals(0.6f, huge.clampedRadius)
    }
}
