package com.prism.desktop.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.prism.launcher.bookcraft.PageCurl

internal fun Modifier.curlPage(progress: () -> Float, rtl: Boolean, paper: Color) = drawWithContent {
    val t = progress()
    if (t <= 0f) {
        drawRect(paper)
        drawContent()
        return@drawWithContent
    }
    if (t >= 1f || size.isEmpty()) return@drawWithContent
    val fold = PageCurl(size.width, size.height, t, rtl)
    val half = fold.span
    val radius = fold.radius.coerceAtLeast(0.1f)
    val edge = -fold.foldWidth
    val canvas = drawContext.canvas

    fun crease() {
        canvas.translate(fold.x, fold.y)
        canvas.rotate(fold.angle)
    }
    fun sheet() {
        canvas.rotate(-fold.angle)
        canvas.translate(-fold.x, -fold.y)
    }

    canvas.save()
    crease()
    canvas.save()
    canvas.clipRect(-half, -half, 0f, half)
    sheet()
    drawRect(paper)
    drawContent()
    canvas.restore()

    drawRect(Brush.horizontalGradient(listOf(Color(0x66000000), Color.Transparent), 0f, radius),
        Offset(0f,-half), Size(radius,2*half))
    drawRect(Brush.horizontalGradient(listOf(Color.Transparent,Color(0x68000000)), edge-radius, edge),
        Offset(edge-radius,-half), Size(radius,2*half))

    canvas.clipRect(edge, -half, 0f, half)
    canvas.scale(-1f, 1f)
    sheet()
    canvas.clipRect(0f, 0f, size.width, size.height)
    drawRect(paper)
    drawContent()
    drawRect(paper.copy(alpha=0.90f))
    crease()
    canvas.scale(-1f, 1f)
    drawRect(Brush.horizontalGradient(
        0f to Color(0x55000000), 0.35f to Color(0x12FFFFFF),
        0.78f to Color(0x55FFFFFF), 1f to Color(0x66000000),
        startX=edge, endX=0f
    ), Offset(edge,-half), Size(-edge,2*half))
    canvas.restore()
}
