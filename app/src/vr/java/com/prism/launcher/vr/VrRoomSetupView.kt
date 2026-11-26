package com.prism.launcher.vr

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * VR_IMPLEMENTATION.md, Phase 8 — "room setup on first run: 'This is my desk', 'This is my wall'."
 *
 * A panel, because the stage has no other place to put a question. It lists the planes the headset's
 * room understanding found, with the desk-sized surface first, and each one is a button: press it and
 * the workspace is anchored to that plane. Nothing is guessed silently — the user can see the size and
 * distance of what they are choosing — and "Forget this room" undoes it.
 *
 * A headset with no scene understanding is told so, rather than shown an empty list that looks like a
 * bug.
 */
class VrRoomSetupView(
    private val activity: Activity,
    private val onDone: () -> Unit,
) : LinearLayout(activity) {

    private val handler = Handler(Looper.getMainLooper())
    private val list = LinearLayout(activity)
    private val status = TextView(activity)

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.rgb(18, 18, 20))
        setPadding(28, 24, 28, 24)

        addView(
            TextView(activity).apply {
                text = "Your room"
                textSize = 24f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            },
        )
        addView(
            TextView(activity).apply {
                text = "Prism can put its windows on the desk you actually sit at, and they will be " +
                    "there again next time. Pick a surface below."
                textSize = 13f
                setTextColor(Color.rgb(190, 190, 198))
                setPadding(0, 6, 0, 12)
            },
        )

        status.textSize = 12f
        status.setTextColor(Color.rgb(150, 210, 170))
        status.setPadding(0, 0, 0, 10)
        addView(status)

        list.orientation = VERTICAL
        val scroll = ScrollView(activity).apply {
            addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        addView(button("Look for surfaces again") { lookForSurfaces() })
        addView(
            button("Forget this room") {
                VrRoom.forget()
                status.text = "Forgotten. Prism is back in its own space."
                refresh()
            },
        )
        addView(button("Done") { onDone() })

        refresh()
        // One query when it opens, so a user who has never set the room up does not have to press a
        // button to find out whether their headset can do this at all. The first asks are usually a
        // frame or two before the session can answer, so they are retried rather than reported as a
        // headset that cannot see the room.
        lookForSurfaces()
    }

    private var tries = 0

    private fun lookForSurfaces() {
        if (VrRoom.available() && VrRoom.query()) {
            status.text = "Looking…"
            handler.postDelayed({ refresh() }, 1500L)
            return
        }
        if (tries++ < 5) {
            status.text = "Waiting for the headset's room understanding…"
            handler.postDelayed({ lookForSurfaces() }, 1200L)
            return
        }
        status.text = "This headset has no room understanding, so Prism stays in its own space."
    }

    private fun button(label: String, onClick: () -> Unit): Button = Button(activity).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = 8 }
    }

    /** Rebuilds the list from whatever the runtime has answered so far. */
    private fun refresh() {
        list.removeAllViews()
        if (!VrRoom.available()) {
            status.text = "This headset has no room understanding, so Prism stays in its own space."
            return
        }
        val planes = VrRoom.planes()
        if (planes.isEmpty()) {
            status.text = "No surfaces yet. Look around the room for a moment, then look again."
            // The first query of a session can land before the renderer has a frame time to locate
            // the planes against, so it is asked again rather than left looking empty.
            if (tries++ < 5) handler.postDelayed({ lookForSurfaces() }, 1200L)
            return
        }
        val desk = VrRoom.bestDesk()
        status.text = "${planes.size} surfaces found"
        val ordered = planes.sortedWith(
            compareByDescending<VrRoom.Plane> { it.kind == VrRoom.Kind.SURFACE }
                .thenBy { it.distanceM },
        )
        for (plane in ordered) {
            val suggested = plane == desk
            val role = when {
                suggested -> "This is my desk"
                plane.kind == VrRoom.Kind.SURFACE -> "Use this surface"
                else -> "This is my wall"
            }
            list.addView(
                button("$role — ${plane.label}, ${plane.describe()}") {
                    status.text = if (VrRoom.anchorTo(plane)) {
                        "Anchored. The windows will come back to this spot."
                    } else {
                        "This headset would not anchor that surface."
                    }
                },
            )
        }
    }
}
