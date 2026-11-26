package com.prism.launcher.science

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Paints a core [Sketch] list onto an Android canvas. */
object SketchPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val path = Path()

    fun draw(canvas: Canvas, items: List<Sketch>) {
        for (item in items) when (item) {
            is Sketch.Path -> {
                val xy = item.xy
                if (xy.size < 4) continue
                path.reset()
                path.moveTo(xy[0], xy[1])
                var i = 2
                while (i < xy.size) { path.lineTo(xy[i], xy[i + 1]); i += 2 }
                if (item.closed) path.close()
                if (item.fill != 0) { fill.color = item.fill; canvas.drawPath(path, fill) }
                if (item.stroke != 0) { stroke.color = item.stroke; stroke.strokeWidth = item.width; canvas.drawPath(path, stroke) }
            }
            is Sketch.Circle -> {
                if (item.fill != 0) { fill.color = item.fill; canvas.drawCircle(item.x, item.y, item.r, fill) }
                if (item.stroke != 0) { stroke.color = item.stroke; stroke.strokeWidth = item.width; canvas.drawCircle(item.x, item.y, item.r, stroke) }
            }
            is Sketch.Text -> {
                text.color = item.color
                text.textSize = item.size
                text.typeface = if (item.bold) bold else Typeface.DEFAULT
                text.textAlign = when (item.align) { -1 -> Paint.Align.LEFT; 1 -> Paint.Align.RIGHT; else -> Paint.Align.CENTER }
                canvas.drawText(item.text, item.x, item.y, text)
            }
        }
    }
}

/**
 * A small animated 3D stage: drag to orbit, pinch to zoom. [scene] is asked for strokes each frame
 * with the time in seconds.
 */
class Scene3DView(context: Context) : View(context) {

    var scene: (Float) -> List<Stroke3> = { emptyList() }
    val camera = Camera3()
    var backdrop = 0xFF080C18.toInt()
    /** Drawn in the bottom-left corner, small. */
    var caption: String = ""

    private val density = resources.displayMetrics.density
    private val start = SystemClock.uptimeMillis()
    private var lastX = 0f
    private var lastY = 0f
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99B8C4DA.toInt() }

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            camera.zoomBy(detector.scaleFactor)
            return true
        }
    })

    init {
        contentDescription = "3D view. Drag to turn it, pinch to zoom."
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(backdrop)
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        SketchPainter.draw(canvas, Render3.draw(scene(t), camera, width.toFloat(), height.toFloat(), density))
        if (caption.isNotEmpty()) {
            captionPaint.textSize = 10f * density
            canvas.drawText(caption, 8f * density, height - 8f * density, captionPaint)
        }
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (!scaler.isInProgress && event.pointerCount == 1) {
                camera.orbit(event.x - lastX, event.y - lastY)
                lastX = event.x; lastY = event.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val keep = if (event.actionIndex == 0) 1 else 0
                lastX = event.getX(keep); lastY = event.getY(keep)
            }
        }
        return true
    }
}

/** Plays the String Lab's tones: one short static buffer at a time. */
object TonePlayer {
    private var track: AudioTrack? = null

    fun play(samples: ShortArray, sampleRate: Int = 22050) {
        stop()
        val t = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        }.getOrNull() ?: return
        t.write(samples, 0, samples.size)
        t.play()
        track = t
    }

    fun stop() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}
