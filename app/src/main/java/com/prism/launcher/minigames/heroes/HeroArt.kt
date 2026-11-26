package com.prism.launcher.minigames.heroes

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.LruCache
import com.prism.launcher.heroes.Build
import com.prism.launcher.heroes.Character
import com.prism.launcher.heroes.Emblem
import com.prism.launcher.heroes.Gender
import com.prism.launcher.heroes.HeroEmergencies
import com.prism.launcher.heroes.HeroPortraits
import com.prism.launcher.heroes.Look
import com.prism.launcher.heroes.Mask
import com.prism.launcher.heroes.Scar
import com.prism.launcher.heroes.ScarKind
import com.prism.launcher.heroes.Side
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Everything Heroes draws: each character's look, the emblems on their chests, the pins that mark
 * emergencies, and the scars emergencies leave on the map.
 *
 * ## Looks, and portraits
 *
 * A character's look is painted here from their [Look]: suit and accent colours, build, cape, mask
 * and emblem. That is the icon on the map until the player has had the active image model paint the
 * character's photoreal portrait ([HeroPortraits]); from then on the portrait is the icon too, so a
 * villain's map icon is the same face as their profile.
 */
object HeroArt {

    private val busts = LruCache<String, Bitmap>(260)
    private val portraits = LruCache<String, Bitmap>(48)
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val loading = ConcurrentHashMap.newKeySet<String>()
    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-heroes-art").apply { isDaemon = true } }

    /** The painted portrait if there is one, loading it in the background the first time. */
    fun portrait(c: Character, loaded: () -> Unit): Bitmap? {
        portraits.get(c.id)?.let { return it }
        if (c.id in missing || !loading.add(c.id)) return null
        loader.execute {
            val bitmap = loadPortrait(c)
            if (bitmap != null) portraits.put(c.id, bitmap) else missing.add(c.id)
            loading.remove(c.id)
            if (bitmap != null) loaded()
        }
        return null
    }

    /** The app's assets, for the portraits bundled with it. Set when the game view is created. */
    @Volatile var assets: AssetManager? = null

    /** Whether [c] has a bundled photo portrait. */
    fun hasBundled(c: Character): Boolean =
        runCatching { assets?.open(HeroPortraits.bundled(c))?.use { true } ?: false }.getOrDefault(false)

    /**
     * [c]'s photo portrait, blocking: the one painted on this phone if there is one, otherwise the
     * one bundled with the app, otherwise null (and the drawn bust stands in).
     */
    fun loadPortrait(c: Character): Bitmap? {
        val file = HeroPortraits.file(c)
        if (file.isFile && file.length() > 0) runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()?.let { return it }
        return runCatching { assets?.open(HeroPortraits.bundled(c))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
    }

    /** Forget what is known about [c]'s portrait, after a new one is painted. */
    fun forgetPortrait(c: Character) {
        portraits.remove(c.id)
        missing.remove(c.id)
    }

    /** The character's painted look, [size] pixels square. */
    fun bust(c: Character, size: Int): Bitmap {
        val key = "${c.id}@$size"
        busts.get(key)?.let { return it }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawBust(Canvas(bitmap), c, size.toFloat())
        busts.put(key, bitmap)
        return bitmap
    }

    private fun shade(colour: Int, factor: Float): Int {
        val r = (Color.red(colour) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(colour) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(colour) * factor).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun lighten(colour: Int, amount: Float): Int = Color.rgb(
        (Color.red(colour) + (255 - Color.red(colour)) * amount).toInt(),
        (Color.green(colour) + (255 - Color.green(colour)) * amount).toInt(),
        (Color.blue(colour) + (255 - Color.blue(colour)) * amount).toInt(),
    )

    private fun drawBust(canvas: Canvas, c: Character, s: Float) {
        val look = c.look
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Backdrop: a night sky lit in the character's accent colour.
        paint.shader = RadialGradient(s * 0.5f, s * 0.38f, s * 0.75f, shade(look.accent, 0.55f), shade(look.suit, 0.12f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, s, s, paint)
        paint.shader = null
        if (look.glow) {
            paint.color = (look.accent and 0x00FFFFFF) or 0x55000000
            paint.maskFilter = BlurMaskFilter(s * 0.12f, BlurMaskFilter.Blur.NORMAL)
            canvas.drawCircle(s * 0.5f, s * 0.6f, s * 0.36f, paint)
            paint.maskFilter = null
        }

        val width = when (look.build) { Build.SLIM -> 0.62f; Build.ATHLETIC -> 0.74f; Build.BULKY -> 0.9f } * s
        val shoulderY = s * 0.7f
        val cx = s * 0.5f

        // Cape, behind everything.
        if (look.cape) {
            paint.color = shade(look.accent, 0.7f)
            val cape = Path().apply {
                moveTo(cx - width * 0.42f, shoulderY - s * 0.02f)
                lineTo(cx - width * 0.62f, s * 1.02f)
                lineTo(cx + width * 0.62f, s * 1.02f)
                lineTo(cx + width * 0.42f, shoulderY - s * 0.02f)
                close()
            }
            canvas.drawPath(cape, paint)
        }

        // Torso and shoulders, lit from the upper left.
        val torso = Path().apply {
            moveTo(cx - width / 2f, s * 1.02f)
            lineTo(cx - width / 2f, shoulderY + s * 0.1f)
            quadTo(cx - width / 2f, shoulderY, cx - width * 0.24f, shoulderY - s * 0.02f)
            lineTo(cx + width * 0.24f, shoulderY - s * 0.02f)
            quadTo(cx + width / 2f, shoulderY, cx + width / 2f, shoulderY + s * 0.1f)
            lineTo(cx + width / 2f, s * 1.02f)
            close()
        }
        paint.shader = LinearGradient(cx - width / 2, shoulderY, cx + width / 2, s, lighten(look.suit, 0.25f), shade(look.suit, 0.55f), Shader.TileMode.CLAMP)
        canvas.drawPath(torso, paint)
        paint.shader = null
        // A belt or collar line in the accent colour.
        paint.color = look.accent
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = s * 0.018f
        canvas.drawLine(cx - width * 0.24f, shoulderY - s * 0.01f, cx + width * 0.24f, shoulderY - s * 0.01f, paint)
        paint.style = Paint.Style.FILL

        // Emblem.
        paint.color = look.accent
        drawEmblem(canvas, look.emblem, cx, s * 0.86f, s * 0.085f, paint)

        // Neck and head.
        val skin = Look.SKIN[look.skin]
        val headColour = if (look.mask == Mask.FULL) look.suit else skin
        paint.color = shade(headColour, 0.85f)
        canvas.drawRect(cx - s * 0.06f, s * 0.5f, cx + s * 0.06f, shoulderY, paint)
        val head = RectF(cx - s * 0.15f, s * 0.2f, cx + s * 0.15f, s * 0.58f)

        // Hair behind the head (long hair falls to the shoulders).
        val hairShown = look.hair != 0 && look.mask !in setOf(Mask.HELMET, Mask.FULL, Mask.HOOD, Mask.COWL)
        if (hairShown && c.gender == Gender.FEMALE) {
            paint.color = look.hair
            canvas.drawRoundRect(RectF(head.left - s * 0.04f, head.top + s * 0.02f, head.right + s * 0.04f, shoulderY + s * 0.04f), s * 0.12f, s * 0.12f, paint)
        }
        if (look.mask == Mask.HOOD) {
            paint.color = shade(look.suit, 0.6f)
            canvas.drawOval(RectF(head.left - s * 0.06f, head.top - s * 0.06f, head.right + s * 0.06f, head.bottom + s * 0.1f), paint)
        }
        paint.shader = RadialGradient(cx - s * 0.05f, s * 0.33f, s * 0.24f, lighten(headColour, 0.15f), shade(headColour, 0.8f), Shader.TileMode.CLAMP)
        canvas.drawOval(head, paint)
        paint.shader = null
        if (look.mask == Mask.HOOD) {
            // The hood's shadow across the top of the face.
            paint.color = 0x88000000.toInt()
            canvas.drawArc(RectF(head.left, head.top, head.right, head.bottom - s * 0.1f), 180f, 180f, true, paint)
        }

        if (hairShown) {
            paint.color = look.hair
            canvas.drawArc(RectF(head.left - s * 0.01f, head.top - s * 0.03f, head.right + s * 0.01f, head.top + s * 0.22f), 180f, 180f, true, paint)
        }

        // Masks.
        val eyeY = s * 0.38f
        when (look.mask) {
            Mask.DOMINO -> {
                paint.color = shade(look.suit, 0.6f)
                canvas.drawRoundRect(RectF(head.left + s * 0.01f, eyeY - s * 0.04f, head.right - s * 0.01f, eyeY + s * 0.04f), s * 0.04f, s * 0.04f, paint)
            }
            Mask.COWL -> {
                paint.color = look.suit
                canvas.drawArc(RectF(head.left - s * 0.01f, head.top - s * 0.02f, head.right + s * 0.01f, head.bottom - s * 0.04f), 175f, 190f, true, paint)
                canvas.drawRect(head.left, head.top + s * 0.1f, head.right, eyeY + s * 0.05f, paint)
                if (look.emblem == Emblem.WING) {
                    // Pointed ears for the night-creature types.
                    canvas.drawPath(Path().apply {
                        moveTo(head.left + s * 0.02f, head.top + s * 0.06f); lineTo(head.left + s * 0.03f, head.top - s * 0.08f); lineTo(head.left + s * 0.1f, head.top + s * 0.02f); close()
                        moveTo(head.right - s * 0.02f, head.top + s * 0.06f); lineTo(head.right - s * 0.03f, head.top - s * 0.08f); lineTo(head.right - s * 0.1f, head.top + s * 0.02f); close()
                    }, paint)
                }
            }
            Mask.HELMET -> {
                paint.color = look.suit
                canvas.drawArc(RectF(head.left - s * 0.03f, head.top - s * 0.03f, head.right + s * 0.03f, head.bottom + s * 0.02f), 160f, 220f, true, paint)
                paint.color = look.accent
                canvas.drawRect(cx - s * 0.012f, head.top - s * 0.03f, cx + s * 0.012f, head.top + s * 0.12f, paint)
                paint.color = 0xEE000000.toInt()
                canvas.drawRoundRect(RectF(head.left + s * 0.03f, eyeY - s * 0.03f, head.right - s * 0.03f, eyeY + s * 0.03f), s * 0.02f, s * 0.02f, paint)
            }
            Mask.VISOR -> {
                paint.color = look.accent
                paint.maskFilter = BlurMaskFilter(s * 0.02f, BlurMaskFilter.Blur.SOLID)
                canvas.drawRoundRect(RectF(head.left - s * 0.01f, eyeY - s * 0.035f, head.right + s * 0.01f, eyeY + s * 0.035f), s * 0.03f, s * 0.03f, paint)
                paint.maskFilter = null
            }
            Mask.HORNS -> {
                paint.color = shade(look.accent, 0.8f)
                canvas.drawPath(Path().apply {
                    moveTo(head.left + s * 0.04f, head.top + s * 0.06f); quadTo(head.left - s * 0.08f, head.top - s * 0.04f, head.left - s * 0.02f, head.top - s * 0.14f)
                    quadTo(head.left + s * 0.02f, head.top - s * 0.02f, head.left + s * 0.1f, head.top + s * 0.03f); close()
                    moveTo(head.right - s * 0.04f, head.top + s * 0.06f); quadTo(head.right + s * 0.08f, head.top - s * 0.04f, head.right + s * 0.02f, head.top - s * 0.14f)
                    quadTo(head.right - s * 0.02f, head.top - s * 0.02f, head.right - s * 0.1f, head.top + s * 0.03f); close()
                }, paint)
            }
            else -> Unit
        }

        // Eyes.
        if (look.mask != Mask.VISOR && look.mask != Mask.HELMET) {
            val lens = look.mask == Mask.FULL || look.mask == Mask.COWL
            paint.color = when {
                look.glow -> lighten(look.accent, 0.4f)
                lens -> Color.WHITE
                else -> Color.rgb(30, 24, 20)
            }
            if (look.glow) paint.maskFilter = BlurMaskFilter(s * 0.015f, BlurMaskFilter.Blur.SOLID)
            val ew = if (lens) s * 0.045f else s * 0.022f
            canvas.drawOval(RectF(cx - s * 0.075f - ew, eyeY - s * 0.016f, cx - s * 0.075f + ew, eyeY + s * 0.016f), paint)
            canvas.drawOval(RectF(cx + s * 0.075f - ew, eyeY - s * 0.016f, cx + s * 0.075f + ew, eyeY + s * 0.016f), paint)
            paint.maskFilter = null
        }
        // Mouth: villains smirk.
        if (look.mask != Mask.FULL) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = s * 0.01f
            paint.color = shade(skin, 0.55f)
            val my = s * 0.49f
            if (c.side == Side.VILLAIN) canvas.drawArc(RectF(cx - s * 0.05f, my - s * 0.03f, cx + s * 0.06f, my + s * 0.02f), 10f, 120f, false, paint)
            else canvas.drawLine(cx - s * 0.04f, my, cx + s * 0.04f, my, paint)
            paint.style = Paint.Style.FILL
        }
    }

    /** One emblem, centred on (cx, cy), roughly [r] in radius, in [paint]'s colour. */
    fun drawEmblem(canvas: Canvas, emblem: Emblem, cx: Float, cy: Float, r: Float, paint: Paint) {
        val p = Path()
        fun star(points: Int, inner: Float) {
            for (i in 0 until points * 2) {
                val a = -PI / 2 + i * PI / points
                val rr = if (i % 2 == 0) r else r * inner
                val x = cx + (cos(a) * rr).toFloat()
                val y = cy + (sin(a) * rr).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
        }
        val stroke = Paint(paint).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.22f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        when (emblem) {
            Emblem.STAR -> star(5, 0.45f)
            Emblem.SUN -> { canvas.drawCircle(cx, cy, r * 0.5f, paint); star(12, 0.6f); canvas.drawPath(p, stroke); return }
            Emblem.SNOW -> {
                for (i in 0 until 3) {
                    val a = i * PI / 3
                    canvas.drawLine(cx - (cos(a) * r).toFloat(), cy - (sin(a) * r).toFloat(), cx + (cos(a) * r).toFloat(), cy + (sin(a) * r).toFloat(), stroke)
                }
                return
            }
            Emblem.BOLT -> p.apply {
                moveTo(cx + r * 0.25f, cy - r); lineTo(cx - r * 0.45f, cy + r * 0.1f); lineTo(cx - r * 0.02f, cy + r * 0.1f)
                lineTo(cx - r * 0.3f, cy + r); lineTo(cx + r * 0.5f, cy - r * 0.2f); lineTo(cx + r * 0.05f, cy - r * 0.2f); close()
            }
            Emblem.WING -> p.apply {
                moveTo(cx, cy - r * 0.2f)
                quadTo(cx - r * 0.5f, cy - r * 0.9f, cx - r * 1.2f, cy - r * 0.4f)
                quadTo(cx - r * 0.9f, cy, cx - r * 1.1f, cy + r * 0.4f)
                quadTo(cx - r * 0.5f, cy + r * 0.1f, cx, cy + r * 0.6f)
                quadTo(cx + r * 0.5f, cy + r * 0.1f, cx + r * 1.1f, cy + r * 0.4f)
                quadTo(cx + r * 0.9f, cy, cx + r * 1.2f, cy - r * 0.4f)
                quadTo(cx + r * 0.5f, cy - r * 0.9f, cx, cy - r * 0.2f); close()
            }
            Emblem.WEB -> {
                for (i in 0 until 8) {
                    val a = i * PI / 4
                    canvas.drawLine(cx, cy, cx + (cos(a) * r).toFloat(), cy + (sin(a) * r).toFloat(), Paint(stroke).apply { strokeWidth = r * 0.1f })
                }
                canvas.drawCircle(cx, cy, r * 0.45f, Paint(stroke).apply { strokeWidth = r * 0.1f })
                canvas.drawCircle(cx, cy, r * 0.85f, Paint(stroke).apply { strokeWidth = r * 0.1f })
                return
            }
            Emblem.SHIELD -> p.apply {
                moveTo(cx - r, cy - r * 0.8f); lineTo(cx + r, cy - r * 0.8f); lineTo(cx + r * 0.9f, cy + r * 0.1f)
                quadTo(cx + r * 0.6f, cy + r * 0.8f, cx, cy + r); quadTo(cx - r * 0.6f, cy + r * 0.8f, cx - r * 0.9f, cy + r * 0.1f); close()
            }
            Emblem.FLAME, Emblem.DROP -> p.apply {
                moveTo(cx, cy - r)
                quadTo(cx + r * (if (emblem == Emblem.FLAME) 0.2f else 0.9f), cy - r * 0.1f, cx + r * 0.7f, cy + r * 0.3f)
                quadTo(cx + r * 0.6f, cy + r, cx, cy + r)
                quadTo(cx - r * 0.6f, cy + r, cx - r * 0.7f, cy + r * 0.3f)
                quadTo(cx - r * (if (emblem == Emblem.FLAME) 0.5f else 0.9f), cy - r * 0.1f, cx, cy - r); close()
            }
            Emblem.EYE -> {
                p.moveTo(cx - r, cy); p.quadTo(cx, cy - r * 0.9f, cx + r, cy); p.quadTo(cx, cy + r * 0.9f, cx - r, cy); p.close()
                canvas.drawPath(p, paint)
                canvas.drawCircle(cx, cy, r * 0.32f, Paint(paint).apply { color = Color.BLACK })
                return
            }
            Emblem.HAMMER -> {
                canvas.drawRect(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy - r * 0.2f, paint)
                canvas.drawRect(cx - r * 0.15f, cy - r * 0.2f, cx + r * 0.15f, cy + r, paint)
                return
            }
            Emblem.ARROW -> {
                canvas.drawLine(cx - r * 0.8f, cy + r * 0.8f, cx + r * 0.6f, cy - r * 0.6f, stroke)
                p.moveTo(cx + r, cy - r); p.lineTo(cx + r * 0.2f, cy - r * 0.75f); p.lineTo(cx + r * 0.75f, cy - r * 0.2f); p.close()
            }
            Emblem.LEAF, Emblem.FEATHER -> {
                p.moveTo(cx - r * 0.8f, cy + r * 0.8f)
                p.quadTo(cx - r * 0.8f, cy - r * 0.8f, cx + r * 0.8f, cy - r * 0.8f)
                p.quadTo(cx + r * 0.8f, cy + r * 0.8f, cx - r * 0.8f, cy + r * 0.8f); p.close()
                canvas.drawPath(p, paint)
                canvas.drawLine(cx - r * 0.8f, cy + r * 0.8f, cx + r * 0.5f, cy - r * 0.5f, Paint(stroke).apply { color = shade(paint.color, 0.5f); strokeWidth = r * 0.08f })
                return
            }
            Emblem.WAVE -> {
                p.moveTo(cx - r, cy)
                p.cubicTo(cx - r * 0.5f, cy - r * 0.8f, cx - r * 0.1f, cy + r * 0.8f, cx + r * 0.3f, cy)
                p.cubicTo(cx + r * 0.5f, cy - r * 0.4f, cx + r * 0.8f, cy - r * 0.4f, cx + r, cy)
                canvas.drawPath(p, stroke)
                return
            }
            Emblem.MOON -> {
                p.addCircle(cx, cy, r, Path.Direction.CW)
                val cut = Path().apply { addCircle(cx + r * 0.45f, cy - r * 0.2f, r * 0.85f, Path.Direction.CW) }
                p.op(cut, Path.Op.DIFFERENCE)
            }
            Emblem.SKULL -> {
                canvas.drawCircle(cx, cy - r * 0.15f, r * 0.75f, paint)
                canvas.drawRoundRect(RectF(cx - r * 0.45f, cy + r * 0.3f, cx + r * 0.45f, cy + r), r * 0.15f, r * 0.15f, paint)
                val hole = Paint(paint).apply { color = Color.BLACK }
                canvas.drawCircle(cx - r * 0.3f, cy - r * 0.1f, r * 0.2f, hole)
                canvas.drawCircle(cx + r * 0.3f, cy - r * 0.1f, r * 0.2f, hole)
                return
            }
            Emblem.ATOM -> {
                val thin = Paint(stroke).apply { strokeWidth = r * 0.1f }
                for (i in 0 until 3) {
                    canvas.save(); canvas.rotate(i * 60f, cx, cy)
                    canvas.drawOval(RectF(cx - r, cy - r * 0.35f, cx + r, cy + r * 0.35f), thin)
                    canvas.restore()
                }
                canvas.drawCircle(cx, cy, r * 0.18f, paint)
                return
            }
            Emblem.CROWN -> p.apply {
                moveTo(cx - r, cy + r * 0.6f); lineTo(cx - r, cy - r * 0.5f); lineTo(cx - r * 0.5f, cy); lineTo(cx, cy - r * 0.8f)
                lineTo(cx + r * 0.5f, cy); lineTo(cx + r, cy - r * 0.5f); lineTo(cx + r, cy + r * 0.6f); close()
            }
            Emblem.CLAW -> {
                for (i in -1..1) {
                    val q = Path().apply { moveTo(cx + i * r * 0.5f - r * 0.2f, cy - r); quadTo(cx + i * r * 0.5f + r * 0.3f, cy, cx + i * r * 0.5f - r * 0.1f, cy + r) }
                    canvas.drawPath(q, Paint(stroke).apply { strokeWidth = r * 0.18f })
                }
                return
            }
            Emblem.GEAR -> { star(10, 0.75f); p.addCircle(cx, cy, r * 0.3f, Path.Direction.CCW); p.fillType = Path.FillType.EVEN_ODD }
            Emblem.DIAMOND -> p.apply { moveTo(cx, cy - r); lineTo(cx + r * 0.75f, cy); lineTo(cx, cy + r); lineTo(cx - r * 0.75f, cy); close() }
            Emblem.SPIRAL -> {
                for (i in 0..40) {
                    val a = i * 0.4
                    val rr = r * i / 40f
                    val x = cx + (cos(a) * rr).toFloat(); val y = cy + (sin(a) * rr).toFloat()
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                canvas.drawPath(p, Paint(stroke).apply { strokeWidth = r * 0.14f })
                return
            }
            Emblem.HOURGLASS -> p.apply {
                moveTo(cx - r * 0.8f, cy - r); lineTo(cx + r * 0.8f, cy - r); lineTo(cx, cy); close()
                moveTo(cx - r * 0.8f, cy + r); lineTo(cx + r * 0.8f, cy + r); lineTo(cx, cy); close()
            }
            Emblem.NOTE -> {
                canvas.drawOval(RectF(cx - r * 0.7f, cy + r * 0.3f, cx + r * 0.1f, cy + r), paint)
                canvas.drawRect(cx - r * 0.02f, cy - r, cx + r * 0.12f, cy + r * 0.65f, paint)
                canvas.drawLine(cx + r * 0.05f, cy - r, cx + r * 0.7f, cy - r * 0.6f, stroke)
                return
            }
            Emblem.MOUNTAIN -> p.apply { moveTo(cx - r, cy + r * 0.7f); lineTo(cx - r * 0.25f, cy - r * 0.7f); lineTo(cx + r * 0.15f, cy); lineTo(cx + r * 0.45f, cy - r * 0.4f); lineTo(cx + r, cy + r * 0.7f); close() }
            Emblem.HEART -> p.apply {
                moveTo(cx, cy + r * 0.9f)
                cubicTo(cx - r * 1.4f, cy - r * 0.1f, cx - r * 0.6f, cy - r * 1.1f, cx, cy - r * 0.35f)
                cubicTo(cx + r * 0.6f, cy - r * 1.1f, cx + r * 1.4f, cy - r * 0.1f, cx, cy + r * 0.9f); close()
            }
            Emblem.CROSS -> { canvas.drawRect(cx - r * 0.25f, cy - r, cx + r * 0.25f, cy + r, paint); canvas.drawRect(cx - r, cy - r * 0.25f, cx + r, cy + r * 0.25f, paint); return }
            Emblem.PAW -> {
                canvas.drawOval(RectF(cx - r * 0.5f, cy - r * 0.05f, cx + r * 0.5f, cy + r * 0.8f), paint)
                for (i in 0 until 4) {
                    val a = PI + 0.4 + i * 0.75
                    canvas.drawCircle(cx + (cos(a) * r * 0.75).toFloat(), cy - r * 0.15f + (sin(a) * r * 0.75).toFloat(), r * 0.2f, paint)
                }
                return
            }
            Emblem.ORB -> {
                canvas.drawCircle(cx, cy, r * 0.85f, paint)
                canvas.drawCircle(cx - r * 0.25f, cy - r * 0.25f, r * 0.25f, Paint(paint).apply { color = lighten(paint.color, 0.7f) })
                return
            }
            Emblem.HORNS -> p.apply {
                moveTo(cx - r * 0.2f, cy + r * 0.5f); quadTo(cx - r * 1.2f, cy, cx - r * 0.8f, cy - r); quadTo(cx - r * 0.6f, cy - r * 0.1f, cx, cy + r * 0.2f)
                quadTo(cx + r * 0.6f, cy - r * 0.1f, cx + r * 0.8f, cy - r); quadTo(cx + r * 1.2f, cy, cx + r * 0.2f, cy + r * 0.5f); close()
            }
        }
        canvas.drawPath(p, paint)
    }

    // ---- Map marks -----------------------------------------------------------------------------

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /**
     * A character's map icon: their portrait when one has been painted, their painted look until
     * then, in a ring of their side's colour, with a health arc.
     */
    fun drawIcon(canvas: Canvas, c: Character, x: Float, y: Float, radius: Float, health: Float, ai: Boolean, side: Side = c.side, loaded: () -> Unit) {
        val portrait = portrait(c, loaded)
        val source = portrait ?: bust(c, 128)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val matrix = Matrix()
        val scale = (radius * 2f) / minOf(source.width, source.height)
        matrix.setScale(scale, scale)
        // Portraits are taller than wide: centre on the upper third, where the face is.
        val dy = if (portrait != null) -(source.height * scale - radius * 2f) * 0.2f else 0f
        matrix.postTranslate(x - radius - (source.width * scale - radius * 2f) / 2f, y - radius + dy)
        shader.setLocalMatrix(matrix)
        iconPaint.shader = shader
        canvas.drawCircle(x, y, radius, iconPaint)
        iconPaint.shader = null
        val colour = if (side == Side.HERO) Color.rgb(10, 132, 255) else Color.rgb(255, 69, 58)
        ringPaint.color = Color.WHITE
        ringPaint.strokeWidth = radius * 0.22f
        canvas.drawCircle(x, y, radius, ringPaint)
        ringPaint.color = if (ai) (colour and 0x00FFFFFF) or 0x99000000.toInt() else colour
        ringPaint.strokeWidth = radius * 0.14f
        canvas.drawCircle(x, y, radius, ringPaint)
        ringPaint.color = when {
            health > 60f -> Color.rgb(48, 209, 88)
            health > 25f -> Color.rgb(255, 214, 10)
            else -> Color.rgb(255, 59, 48)
        }
        ringPaint.strokeWidth = radius * 0.16f
        canvas.drawArc(RectF(x - radius * 1.28f, y - radius * 1.28f, x + radius * 1.28f, y + radius * 1.28f), 135f, 270f * (health / 100f).coerceIn(0f, 1f), false, ringPaint)
    }

    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pinText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }

    /** An emergency pin: a bubble on a tail, coloured by severity, carrying the number. */
    fun drawPin(canvas: Canvas, x: Float, y: Float, severity: Int, unit: Float, pulse: Float, villain: Boolean, selected: Boolean) {
        val colour = HeroEmergencies.colourOf(severity)
        val r = unit * (if (selected) 16f else 13f)
        val cy = y - r - unit * 9f
        if (severity >= 60 || pulse > 0f) {
            pinPaint.color = (colour and 0x00FFFFFF) or ((0x70 * (1f - pulse)).toInt().coerceIn(0, 255) shl 24)
            canvas.drawCircle(x, cy, r * (1.2f + pulse * 1.3f), pinPaint)
        }
        pinPaint.color = 0x40000000
        canvas.drawOval(RectF(x - unit * 6f, y - unit * 2f, x + unit * 6f, y + unit * 2f), pinPaint)
        val body = Path().apply {
            addCircle(x, cy, r, Path.Direction.CW)
            val tail = Path().apply { moveTo(x - r * 0.55f, cy + r * 0.6f); lineTo(x, y); lineTo(x + r * 0.55f, cy + r * 0.6f); close() }
            op(tail, Path.Op.UNION)
        }
        pinPaint.color = Color.WHITE
        canvas.save(); canvas.scale(1.12f, 1.12f, x, cy); canvas.drawPath(body, pinPaint); canvas.restore()
        pinPaint.color = colour
        canvas.drawPath(body, pinPaint)
        if (villain) {
            pinPaint.color = Color.rgb(28, 28, 30)
            canvas.drawCircle(x + r * 0.78f, cy - r * 0.78f, r * 0.42f, pinPaint)
            pinPaint.color = Color.rgb(255, 69, 58)
            drawEmblem(canvas, Emblem.SKULL, x + r * 0.78f, cy - r * 0.78f, r * 0.28f, pinPaint)
        }
        pinText.textSize = r * (if (severity >= 100) 0.85f else 1.0f)
        pinText.color = if (severity in 20..55) Color.rgb(28, 28, 30) else Color.WHITE
        canvas.drawText(severity.toString(), x, cy + pinText.textSize * 0.36f, pinText)
    }

    /** The radius [drawPin] uses for hit testing, above the anchor point. */
    fun pinCentreOffset(unit: Float): Float = unit * 13f + unit * 9f

    private val scarPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapes = LruCache<String, Path>(1200)

    /** An irregular blob of unit radius, the same shape for the same scar every frame. */
    private fun blob(seed: Int, lobes: Int, roughness: Float): Path {
        val key = "b$seed:$lobes"
        shapes.get(key)?.let { return it }
        val random = Random(seed)
        val n = 28
        val radii = FloatArray(n) { 1f - roughness * random.nextFloat() }
        val p = Path()
        for (i in 0..n) {
            val a = 2 * PI * i / n
            val wobble = 1f + 0.12f * sin(a * lobes + seed).toFloat()
            val rr = radii[i % n] * wobble
            val x = (cos(a) * rr).toFloat()
            val y = (sin(a) * rr).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        shapes.put(key, p)
        return p
    }

    /** One scar at (x, y) with a radius of [r] pixels. Small ones become a dot so the map stays legible. */
    fun drawScar(canvas: Canvas, scar: Scar, x: Float, y: Float, r: Float, unit: Float) {
        val random = Random(scar.seed)
        if (r < unit * 2.5f && scar.kind != ScarKind.MARK) {
            scarPaint.style = Paint.Style.FILL
            scarPaint.color = (tint(scar.kind) and 0x00FFFFFF) or 0xAA000000.toInt()
            canvas.drawCircle(x, y, unit * 2.5f, scarPaint)
            return
        }
        canvas.save()
        canvas.translate(x, y)
        scarPaint.style = Paint.Style.FILL
        when (scar.kind) {
            ScarKind.MARK -> {
                canvas.restore()
                scarPaint.color = HeroEmergencies.colourOf(scar.severity)
                drawEmblem(canvas, Emblem.STAR, x, y, unit * 4f, scarPaint)
                return
            }
            ScarKind.SCORCH, ScarKind.SMOKE, ScarKind.SHADOW, ScarKind.TOXIC, ScarKind.FLOOD, ScarKind.FROST -> {
                val (outer, inner) = when (scar.kind) {
                    ScarKind.SCORCH -> 0x6A3A2410 to 0xB0140C08.toInt()
                    ScarKind.SMOKE -> 0x55606066 to 0x8030303A.toInt()
                    ScarKind.SHADOW -> 0x702A1040 to 0xC00A0410.toInt()
                    ScarKind.TOXIC -> 0x6040C040 to 0xA0208020.toInt()
                    ScarKind.FLOOD -> 0x602A7AD8 to 0x901A50B0.toInt()
                    else -> 0x70C8EEFF to 0xA0E8FAFF.toInt()
                }
                canvas.save(); canvas.scale(r, r)
                scarPaint.color = outer
                canvas.drawPath(blob(scar.seed, 3, 0.3f), scarPaint)
                canvas.scale(0.6f, 0.6f)
                scarPaint.color = inner
                canvas.drawPath(blob(scar.seed + 1, 4, 0.35f), scarPaint)
                canvas.restore()
                when (scar.kind) {
                    ScarKind.SCORCH -> repeat(9) {
                        scarPaint.color = if (it % 3 == 0) 0xFFFF7A1A.toInt() else 0xCC2A1A10.toInt()
                        canvas.drawCircle((random.nextFloat() - 0.5f) * r * 1.2f, (random.nextFloat() - 0.5f) * r * 1.2f, unit * (1f + random.nextFloat() * 1.5f), scarPaint)
                    }
                    ScarKind.TOXIC -> repeat(8) {
                        scarPaint.color = 0xAA9CFF4A.toInt()
                        canvas.drawCircle((random.nextFloat() - 0.5f) * r * 1.1f, (random.nextFloat() - 0.5f) * r * 1.1f, unit * (1f + random.nextFloat() * 2f), scarPaint)
                    }
                    ScarKind.FLOOD -> {
                        scarPaint.style = Paint.Style.STROKE; scarPaint.strokeWidth = unit; scarPaint.color = 0x80BFE6FF.toInt()
                        canvas.drawCircle(0f, 0f, r * 0.35f, scarPaint); canvas.drawCircle(0f, 0f, r * 0.7f, scarPaint)
                    }
                    ScarKind.FROST -> {
                        scarPaint.color = 0xDDFFFFFF.toInt()
                        repeat(6) { drawEmblem(canvas, Emblem.SNOW, (random.nextFloat() - 0.5f) * r * 1.2f, (random.nextFloat() - 0.5f) * r * 1.2f, unit * 3f, scarPaint) }
                    }
                    else -> Unit
                }
            }
            ScarKind.CRATER -> {
                scarPaint.color = 0x803A3026.toInt()
                canvas.drawCircle(0f, 0f, r, scarPaint)
                scarPaint.color = 0xC0141210.toInt()
                canvas.drawCircle(0f, 0f, r * 0.62f, scarPaint)
                scarPaint.style = Paint.Style.STROKE; scarPaint.strokeWidth = r * 0.08f; scarPaint.color = 0x90A08E78.toInt()
                canvas.drawCircle(0f, 0f, r * 0.66f, scarPaint)
                scarPaint.style = Paint.Style.FILL
                repeat(10) {
                    val a = random.nextDouble() * 2 * PI
                    val d = r * (0.8f + random.nextFloat() * 0.5f)
                    scarPaint.color = 0xB0544638.toInt()
                    canvas.drawCircle((cos(a) * d).toFloat(), (sin(a) * d).toFloat(), unit * (1f + random.nextFloat() * 2f), scarPaint)
                }
            }
            ScarKind.RUBBLE, ScarKind.DEBRIS, ScarKind.GLASS -> {
                canvas.save(); canvas.scale(r, r)
                scarPaint.color = when (scar.kind) { ScarKind.GLASS -> 0x40A0E0FF; ScarKind.DEBRIS -> 0x40806040; else -> 0x50706860 }
                canvas.drawPath(blob(scar.seed, 5, 0.4f), scarPaint)
                canvas.restore()
                repeat(16) {
                    val px = (random.nextFloat() - 0.5f) * r * 1.6f
                    val py = (random.nextFloat() - 0.5f) * r * 1.6f
                    val sz = unit * (1.5f + random.nextFloat() * 3f)
                    scarPaint.color = when (scar.kind) {
                        ScarKind.GLASS -> 0xCCD8F4FF.toInt()
                        ScarKind.DEBRIS -> listOf(0xCC8A6A40.toInt(), 0xCC5A5A5A.toInt(), 0xCCB04A2A.toInt())[it % 3]
                        else -> 0xCC8A8478.toInt()
                    }
                    if (scar.kind == ScarKind.GLASS) {
                        canvas.drawPath(Path().apply { moveTo(px, py - sz); lineTo(px + sz * 0.6f, py + sz); lineTo(px - sz * 0.5f, py + sz * 0.4f); close() }, scarPaint)
                    } else {
                        canvas.save(); canvas.rotate(random.nextFloat() * 90f, px, py)
                        canvas.drawRect(px - sz / 2, py - sz / 2, px + sz / 2, py + sz / 2, scarPaint)
                        canvas.restore()
                    }
                }
            }
            ScarKind.CRACKS, ScarKind.BURN -> {
                scarPaint.style = Paint.Style.STROKE
                scarPaint.strokeCap = Paint.Cap.ROUND
                if (scar.kind == ScarKind.BURN) {
                    scarPaint.style = Paint.Style.FILL; scarPaint.color = 0x30FFE14A
                    canvas.drawCircle(0f, 0f, r * 0.8f, scarPaint)
                    scarPaint.style = Paint.Style.STROKE
                }
                scarPaint.color = if (scar.kind == ScarKind.BURN) 0xD0201810.toInt() else 0xD0302820.toInt()
                repeat(7) {
                    var a = random.nextDouble() * 2 * PI
                    var px = 0f
                    var py = 0f
                    scarPaint.strokeWidth = unit * 1.6f
                    repeat(5) { step ->
                        a += (random.nextDouble() - 0.5) * 0.9
                        val len = r * (0.15f + random.nextFloat() * 0.12f)
                        val nx = px + (cos(a) * len).toFloat()
                        val ny = py + (sin(a) * len).toFloat()
                        canvas.drawLine(px, py, nx, ny, scarPaint)
                        px = nx; py = ny
                        scarPaint.strokeWidth = unit * (1.6f - step * 0.25f).coerceAtLeast(0.5f)
                    }
                }
                scarPaint.style = Paint.Style.FILL
            }
            ScarKind.GROWTH -> {
                canvas.save(); canvas.scale(r, r)
                scarPaint.color = 0x4A2E8A2E
                canvas.drawPath(blob(scar.seed, 6, 0.35f), scarPaint)
                canvas.restore()
                scarPaint.style = Paint.Style.STROKE; scarPaint.strokeWidth = unit * 1.6f; scarPaint.color = 0xDD2E7A2A.toInt()
                repeat(6) {
                    val a = random.nextDouble() * 2 * PI
                    val path = Path().apply {
                        moveTo(0f, 0f)
                        quadTo((cos(a + 0.6) * r * 0.5).toFloat(), (sin(a + 0.6) * r * 0.5).toFloat(), (cos(a) * r).toFloat(), (sin(a) * r).toFloat())
                    }
                    canvas.drawPath(path, scarPaint)
                }
                scarPaint.style = Paint.Style.FILL; scarPaint.color = 0xDD5ABF3A.toInt()
                repeat(14) { canvas.drawCircle((random.nextFloat() - 0.5f) * r * 1.6f, (random.nextFloat() - 0.5f) * r * 1.6f, unit * 1.6f, scarPaint) }
            }
            ScarKind.RIFT -> {
                scarPaint.color = 0x509A3AE0
                canvas.drawOval(RectF(-r, -r * 0.6f, r, r * 0.6f), scarPaint)
                scarPaint.color = 0xC0200830.toInt()
                canvas.drawOval(RectF(-r * 0.7f, -r * 0.12f, r * 0.7f, r * 0.12f), scarPaint)
            }
        }
        if (scar.villain) {
            scarPaint.style = Paint.Style.STROKE
            scarPaint.strokeWidth = unit * 1.2f
            scarPaint.color = 0xAAFF453A.toInt()
            scarPaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(unit * 4f, unit * 3f), 0f)
            canvas.drawCircle(0f, 0f, r * 1.05f, scarPaint)
            scarPaint.pathEffect = null
            scarPaint.style = Paint.Style.FILL
        }
        canvas.restore()
    }

    private fun tint(kind: ScarKind): Int = when (kind) {
        ScarKind.SCORCH -> 0x2A1A10; ScarKind.SMOKE -> 0x50505A; ScarKind.FLOOD -> 0x2A6AD0; ScarKind.CRATER -> 0x302820
        ScarKind.FROST -> 0xBEEBFF; ScarKind.TOXIC -> 0x40A040; ScarKind.RUBBLE -> 0x7A7266; ScarKind.CRACKS -> 0x302820
        ScarKind.BURN -> 0x8A7A20; ScarKind.GROWTH -> 0x2E8A2E; ScarKind.DEBRIS -> 0x806040; ScarKind.SHADOW -> 0x2A1040
        ScarKind.GLASS -> 0x9AD8FF; ScarKind.RIFT -> 0x7A2AD0; ScarKind.MARK -> 0xFFD60A
    }
}
