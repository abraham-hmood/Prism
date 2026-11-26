package com.prism.launcher.display

/**
 * Where a stereoscopic mirror goes when the receiving device has an XR stage.
 *
 * `PrismApp` installs the wireless display's callbacks once, for both flavours, and the phone's
 * answer to a mirror is [DisplayReceiverActivity] — a flat full-screen window. That is the right
 * answer on a phone. On a headset it is the wrong one: it would put a 2D copy of the other device's
 * screen inside a panel beside Prism's own pages, which is exactly the "two pages side by side" a
 * stereoscopic display is supposed to stop being.
 *
 * The VR flavour therefore registers a handler here at startup. When a mirror arrives marked
 * `stereo` and a handler exists, the handler takes it and PrismApp opens nothing: the headset draws
 * the far screen itself, per eye, with everything else out of the frame. Returning false means "not
 * mine", and the flat receiver opens as it always did.
 *
 * A small interface rather than a direct call because `app/src/main` is compiled for the phone too,
 * where the VR classes do not exist. Nothing here knows what OpenXR is.
 */
object StereoViewer {

    /**
     * Takes a stereoscopic stream: the host and port of the mirror socket, its token, the frame size
     * it announced, and the far device's name. Returns true when it has taken the stream.
     */
    @Volatile
    var handler: ((host: String, port: Int, token: String, width: Int, height: Int, from: String) -> Boolean)? = null
}
