package com.prism.launcher.bookcraft

import kotlin.math.*

/** Local x points toward the free edge, local y follows the moving crease.
 * Reflecting across x=0 folds the original page back onto its printed face.
 */
class PageCurl(width: Float, height: Float, fraction: Float, rtl: Boolean) {
    private val t = fraction.coerceIn(0f, 1f)
    private val bend = sin(PI * t).toFloat()
    private val tilt = atan(0.24f * width / height) * bend
    val angle = (if (rtl) 180f else 0f) + (if (rtl) -1 else 1) * tilt * (180f / PI.toFloat())
    val x = width * (if (rtl) t else 1f - t)
    val y = height / 2f
    val span = hypot(width, height) * 2f
    val radius = min(width * 0.13f, height * 0.16f) * bend
    val foldWidth = min(radius * 2.8f, width * t + height * sin(tilt) / 2f)
}
