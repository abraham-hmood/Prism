package com.prism.launcher.vr

import com.prism.launcher.PrismSettings

/**
 * VR_IMPLEMENTATION.md, Phase 7 — the accessibility switches, in one place.
 *
 * Each of these changes behaviour that already exists rather than adding a parallel mode:
 *
 *  * **One hand** — [VrPointer] ignores the left controller and the left hand, so a person with one
 *    usable arm gets no accidental second pointer. Typing is unaffected: the Writer keyboard takes
 *    every fingertip it can see.
 *  * **Seated** — the arc is lowered by the renderer (`nativeSeated`) instead of the user craning up
 *    from a chair. Standing and seated arc heights are the only two numbers.
 *  * **Reduced motion** — the carousel settles into the nearest slot when the drag ends
 *    (`VrPanels.snapCarousel`) rather than stopping at an arbitrary angle, so there is no drifting
 *    view to track.
 *  * **Hold to select** — a page press has to be held for [HOLD_MS] before the DOWN is dispatched,
 *    which is the difference between a tremor and a tap. It deliberately does not apply to typing.
 */
object VrComfort {

    val oneHand: Boolean get() = PrismSettings.getVrOneHand()

    val seated: Boolean get() = PrismSettings.getVrSeated()

    val reducedMotion: Boolean get() = PrismSettings.getVrReducedMotion()

    val holdToSelect: Boolean get() = PrismSettings.getVrHoldToSelect()

    /** How long a press must last before it becomes a selection when [holdToSelect] is on. */
    const val HOLD_MS = 600L
}
