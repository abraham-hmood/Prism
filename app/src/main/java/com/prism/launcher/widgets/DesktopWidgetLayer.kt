package com.prism.launcher.widgets

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.prism.launcher.DesktopItem
import com.prism.launcher.DesktopShortcutStore
import com.prism.launcher.PrismDirection
import com.prism.launcher.nora.IosUi
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * Draws the widgets on one desktop page, on top of the icon grid.
 *
 * ## Why a layer over the grid rather than widgets inside it
 *
 * The grid is a RecyclerView with a GridLayoutManager, and a GridLayoutManager can make an item
 * wider but not taller -- `spanSizeLookup` returns a column count and nothing else. A 2x2 widget,
 * and a resize handle dragged downwards, cannot be expressed in it at all. The alternative was to
 * replace the grid with a custom cell layout, which is what a launcher normally does, but that grid
 * also carries drag-to-reorder, drops from the app drawer and the delete zone, and rewriting it
 * would have put all three at risk for a feature that does not need them rewritten.
 *
 * So the grid keeps owning WHERE THINGS ARE and this layer owns WHAT A WIDGET LOOKS LIKE. The cells
 * a widget covers are real entries in the same 24-cell list as every icon ([DesktopItem.Widget] and
 * [DesktopItem.Occupied]), so "is this cell free" has exactly one answer and every existing
 * behaviour keeps working unchanged.
 *
 * ## Gestures
 *
 * A long press selects the widget: eight dots appear (four corners, two sides, top and bottom) and
 * a small Replace/Delete popup opens. The selection is a mode of this layer rather than a system
 * drag. A drag on one of the dots resizes the widget; a drag anywhere else on the selected widget
 * moves it. Both dismiss the popup on the first touch. The new geometry is committed on release,
 * through [DesktopShortcutStore.reflowWidget], so the cells it grows into are taken from neighbours
 * in one atomic rewrite rather than one cell at a time.
 *
 * ## Geometry comes from the grid's own children
 *
 * Cell rectangles are read from the RecyclerView's laid-out child views rather than computed from
 * width/4 and height/6. The grid has padding, its rows are sized by their content, and a computed
 * guess drifts from where the icons actually are -- which shows up as a widget sitting a few pixels
 * out of alignment with everything around it.
 */
class DesktopWidgetLayer(
    context: Context,
    private val grid: RecyclerView,
    private val store: DesktopShortcutStore,
    private val pageIndex: Int,
    private val cellCount: Int,
    private val onChanged: () -> Unit,
) : FrameLayout(context) {

    private val columns = DesktopShortcutStore.COLUMNS
    private val rows = cellCount / columns

    /**
     * The grid as this layer last read it.
     *
     * Held rather than re-read because onLayout runs on every pass and readGrid touches a file.
     * Updated by [refresh] and by anything here that writes.
     */
    private var cells: List<DesktopItem?> = emptyList()

    /**
     * The pixel size each widget was last told it had.
     *
     * The reason this exists is a feedback loop that took the whole launcher down: onLayout called
     * updateAppWidgetOptions on every pass, that made the provider push a new RemoteViews, that
     * caused another layout, and so on -- five thousand widget updates and a main thread with no
     * time left for anything else. Telling a widget its size only when the size has actually changed
     * breaks the cycle.
     */
    private val appliedSizes = HashMap<Int, Pair<Int, Int>>()

    private enum class Handle { NW, N, NE, E, SE, S, SW, W }
    private enum class Gesture { NONE, MOVE, RESIZE }

    private var selectedIndex = -1
    private var selectedRect = Rect()
    private var previewRect: Rect? = null
    private var gesture = Gesture.NONE
    private var activeHandle: Handle? = null

    private var startX = 0f
    private var startY = 0f
    private var startLeft = 0
    private var startTop = 0
    private var startSpanX = 1
    private var startSpanY = 1
    private var previewIndex = -1
    private var previewSpanX = 1
    private var previewSpanY = 1

    private var menuPopup: PopupWindow? = null
    private var replacePopup: PopupWindow? = null

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        style = Paint.Style.STROKE
        strokeWidth = max(1f, resources.displayMetrics.density)
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66000000
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
    }

    private val handleRadius = 5.5f * resources.displayMetrics.density
    private val touchSlop = 24f * resources.displayMetrics.density

    init {
        // Transparent to touches except while a widget is selected: the icon grid is underneath
        // and has to keep receiving everything else.
        setWillNotDraw(false)
        isClickable = false
        isFocusable = false
    }

    /** Rebuilds every widget view from the stored grid. */
    fun refresh() {
        dismissPopups()
        removeAllViews()
        appliedSizes.clear()
        val next = store.readGrid(cellCount)
        cells = next

        for (index in cells.indices) {
            val widget = cells[index] as? DesktopItem.Widget ?: continue
            val info = PrismWidgetHost.providerInfo(context, widget.appWidgetId)
            if (info == null) {
                // The provider is gone -- the app was uninstalled while the widget sat here. Clear
                // the cells rather than leaving a hole nothing can fill or explain.
                val mutable = cells.toMutableList()
                DesktopShortcutStore.clearWidget(mutable, index)
                store.writeGrid(mutable)
                cells = mutable
                PrismWidgetHost.releaseId(context, widget.appWidgetId)
                onChanged()
                continue
            }

            val host = runCatching {
                PrismWidgetHost.createView(context, widget.appWidgetId, info)
            }.getOrNull() ?: continue

            host.setAppWidget(widget.appWidgetId, info)
            addView(host, LayoutParams(1, 1))
            host.tag = index

            // On the host view rather than on this layer: a widget's own content has to keep
            // receiving taps, and a long press is the one gesture RemoteViews content almost never
            // claims, so it is the one that can be borrowed without breaking the widget.
            host.setOnLongClickListener {
                selectWidget(index)
                true
            }
        }

        if (cells.getOrNull(selectedIndex) !is DesktopItem.Widget) selectedIndex = -1
        updateSelectionState()
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (child in children()) {
            val index = child.tag as? Int ?: continue
            val widget = cells.getOrNull(index) as? DesktopItem.Widget ?: continue
            val rect = cellRect(index, widget.spanX, widget.spanY) ?: continue

            // MEASURED BEFORE IT IS LAID OUT. layout() sets a view's bounds but not its measured
            // size, and an AppWidgetHostView lays its RemoteViews content out against the measured
            // size -- so without this the widget sat at exactly the right position, at the right
            // size, drawing a 1x1 pixel version of itself, which looks identical to a widget that
            // silently failed to load.
            child.measure(
                MeasureSpec.makeMeasureSpec(rect.width(), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(rect.height(), MeasureSpec.EXACTLY),
            )
            child.layout(rect.left, rect.top, rect.right, rect.bottom)

            // Only when it changed. See [appliedSizes] for the loop this avoids.
            val size = rect.width() to rect.height()
            if (appliedSizes[widget.appWidgetId] != size) {
                appliedSizes[widget.appWidgetId] = size
                val density = resources.displayMetrics.density
                PrismWidgetHost.applySize(
                    context, child as AppWidgetHostView, widget.appWidgetId,
                    (rect.width() / density).toInt(), (rect.height() / density).toInt(),
                )
            }
        }
        refreshSelectionRect()
    }

    private fun children(): List<View> = (0 until childCount).map { getChildAt(it) }

    /**
     * The pixel rectangle covering [spanX] x [spanY] cells from [index].
     *
     * Null when the grid has not laid out that cell yet, which happens on the first pass and
     * whenever a cell is scrolled out of view -- the caller skips rather than guessing.
     */
    private fun cellRect(index: Int, spanX: Int, spanY: Int): Rect? {
        val manager = grid.layoutManager ?: return null
        val first = manager.findViewByPosition(index) ?: return null

        val lastColumn = index % columns + spanX - 1
        val lastRow = index / columns + spanY - 1
        val lastIndex = lastRow * columns + lastColumn

        val last = manager.findViewByPosition(lastIndex)
        val leftEdge = first.left + grid.left
        val topEdge = first.top + grid.top
        return if (last != null) {
            Rect(leftEdge, topEdge, last.right + grid.left, last.bottom + grid.top)
        } else {
            // The far corner is not laid out (a tall widget near the bottom). Extrapolate from the
            // first cell, which is exact as long as cells are uniform -- and in this grid they are.
            Rect(
                leftEdge, topEdge,
                leftEdge + first.width * spanX,
                topEdge + first.height * spanY,
            )
        }
    }

    // ── Selection and the popup ─────────────────────────────────────────────

    private fun selectWidget(index: Int) {
        if (cells.getOrNull(index) !is DesktopItem.Widget) return
        if (selectedIndex == index) {
            showMenu(index)
            return
        }
        dismissPopups()
        selectedIndex = index
        previewRect = null
        gesture = Gesture.NONE
        refreshSelectionRect()
        updateSelectionState()
        invalidate()
        showMenu(index)
    }

    private fun updateSelectionState() {
        val selected = selectedIndex >= 0
        isClickable = selected
        if (!selected) {
            selectedRect.setEmpty()
            previewRect = null
            gesture = Gesture.NONE
        }
    }

    private fun refreshSelectionRect() {
        if (selectedIndex < 0) {
            selectedRect.setEmpty()
            return
        }
        val widget = cells.getOrNull(selectedIndex) as? DesktopItem.Widget
        if (widget == null) {
            selectedIndex = -1
            selectedRect.setEmpty()
            updateSelectionState()
            return
        }
        cellRect(selectedIndex, widget.spanX, widget.spanY)?.let { selectedRect.set(it) }
    }

    private fun showMenu(index: Int) {
        if (cells.getOrNull(index) !is DesktopItem.Widget) return
        menuPopup?.dismiss()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = popupBackground()
            elevation = dp(14f).toFloat()
            minimumWidth = dp(210f)
            setPadding(0, dp(6f), 0, dp(6f))
        }
        card.addView(TextView(context).apply {
            text = "Widget"
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(dp(18f), dp(7f), dp(18f), dp(7f))
        })
        card.addView(View(context).apply {
            setBackgroundColor(IosUi.separator(context))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, max(1, dp(0.5f)))
        })
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(action("Replace", IosUi.accent(context)) {
            menuPopup?.dismiss()
            showReplace(index)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(action("Delete", IosUi.destructive(context)) {
            menuPopup?.dismiss()
            remove(index)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        card.addView(actions)
        PrismDirection.apply(card)

        val popup = PopupWindow(card, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            // NOT FOCUSABLE: a focused popup swallows the first touch outside its bounds, which
            // would make the user lift their finger once before a resize handle could move. The
            // layer dismisses this popup itself on the next ACTION_DOWN.
            isFocusable = false
            elevation = dp(14f).toFloat()
        }
        popup.setOnDismissListener { if (menuPopup === popup) menuPopup = null }
        menuPopup = popup
        val anchor = hostFor(index)
        if (anchor != null) {
            popup.showAsDropDown(anchor, dp(8f), dp(8f), Gravity.TOP or Gravity.START)
        } else {
            popup.showAtLocation(this, Gravity.CENTER, 0, 0)
        }
    }

    private fun showReplace(index: Int) {
        val widget = cells.getOrNull(index) as? DesktopItem.Widget ?: return
        val current = PrismWidgetHost.providerInfo(context, widget.appWidgetId)
        val providers = PrismWidgetHost.installedProviders(context)
            .filter { it.provider != current?.provider }

        replacePopup?.dismiss()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = popupBackground()
            elevation = dp(14f).toFloat()
            minimumWidth = dp(280f)
            setPadding(0, dp(8f), 0, dp(8f))
        }
        card.addView(TextView(context).apply {
            text = "Replace with"
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(dp(18f), dp(8f), dp(18f), dp(8f))
        })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (providers.isEmpty()) {
            list.addView(TextView(context).apply {
                text = "No other widgets are installed."
                textSize = 14f
                setTextColor(IosUi.secondaryLabel(context))
                setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            })
        } else {
            for (provider in providers) {
                list.addView(providerRow(provider) {
                    replacePopup?.dismiss()
                    replaceWith(index, provider)
                })
            }
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            addView(list, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        card.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.addView(View(context).apply {
            setBackgroundColor(IosUi.separator(context))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, max(1, dp(0.5f)))
        })
        card.addView(action("Cancel", IosUi.secondaryLabel(context)) {
            replacePopup?.dismiss()
            clearSelection()
        })
        PrismDirection.apply(card)

        val popup = PopupWindow(card, dp(300f), LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = false
            elevation = dp(14f).toFloat()
        }
        popup.setOnDismissListener { if (replacePopup === popup) replacePopup = null }
        replacePopup = popup
        val anchor = hostFor(index)
        if (anchor != null) {
            popup.showAsDropDown(anchor, dp(8f), dp(8f), Gravity.TOP or Gravity.START)
        } else {
            popup.showAtLocation(this, Gravity.CENTER, 0, 0)
        }
    }

    private fun providerRow(provider: AppWidgetProviderInfo, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val icon = runCatching {
            provider.loadIcon(context, resources.displayMetrics.densityDpi)
        }.getOrNull()
        row.addView(ImageView(context).apply {
            setImageDrawable(icon)
            if (icon == null) setImageResource(android.R.drawable.ic_menu_view)
            setColorFilter(IosUi.label(context))
        }, LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { rightMargin = dp(12f) })
        row.addView(TextView(context).apply {
            text = runCatching {
                provider.loadLabel(context.packageManager).toString()
            }.getOrNull().orEmpty().ifBlank { provider.provider.flattenToShortString() }
            textSize = 15f
            setTextColor(IosUi.label(context))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun replaceWith(index: Int, provider: AppWidgetProviderInfo) {
        val activity = findActivity() ?: run {
            Toast.makeText(context, "Replacing a widget needs the launcher", Toast.LENGTH_SHORT).show()
            return
        }
        val widget = cells.getOrNull(index) as? DesktopItem.Widget ?: return
        clearSelection()
        val started = runCatching {
            WidgetPlacement.replace(
                activity, widget.appWidgetId, provider, pageIndex, index,
                widget.spanX, widget.spanY,
            ) {
                onChanged()
                refresh()
            }
        }.getOrElse {
            Toast.makeText(context, "Could not replace the widget: ${it.message}", Toast.LENGTH_LONG).show()
            false
        }
        if (!started) {
            Toast.makeText(context, "This device would not allow the widget to be replaced", Toast.LENGTH_SHORT).show()
        }
    }

    private fun action(label: String, color: Int, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(color)
            setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun popupBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(16f).toFloat()
        setColor(IosUi.cardBackground(context))
        setStroke(max(1, dp(0.5f)), IosUi.separator(context))
    }

    private fun hostFor(index: Int): View? =
        children().firstOrNull { (it.tag as? Int) == index }

    // ── Touch: select, move, resize ─────────────────────────────────────────

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (selectedIndex < 0) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // The first touch after a long press is what moves or resizes. The popup belongs to
            // that long press, so it goes away before the gesture starts -- the same rule whether
            // the finger landed on a dot or on the widget body.
            dismissPopups()
            return true
        }
        return gesture != Gesture.NONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectedIndex < 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dismissPopups()
                val handle = handleAt(event.x, event.y)
                if (handle != null) {
                    beginGesture(Gesture.RESIZE, event, handle)
                    return true
                }
                if (selectedRect.contains(event.x.toInt(), event.y.toInt())) {
                    beginGesture(Gesture.MOVE, event, null)
                    return true
                }
                // A tap outside the selected widget leaves selection mode. It is consumed so the
                // icon underneath is not launched by the same tap that dismissed the handles.
                clearSelection()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture == Gesture.NONE) return false
                updatePreview(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (gesture == Gesture.NONE) return false
                commitPreview()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelGesture()
                return true
            }
        }
        return false
    }

    private fun beginGesture(kind: Gesture, event: MotionEvent, handle: Handle?) {
        gesture = kind
        activeHandle = handle
        startX = event.x
        startY = event.y
        startLeft = selectedIndex % columns
        startTop = selectedIndex / columns
        val widget = cells.getOrNull(selectedIndex) as? DesktopItem.Widget ?: return
        startSpanX = widget.spanX
        startSpanY = widget.spanY
        previewIndex = selectedIndex
        previewSpanX = widget.spanX
        previewSpanY = widget.spanY
        previewRect = null
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate()
    }

    private fun updatePreview(x: Float, y: Float) {
        val unit = unitRect() ?: return
        if (unit.width() <= 0 || unit.height() <= 0) return
        val touchColumn = floor((x - unit.left) / unit.width()).toInt()
        val touchRow = floor((y - unit.top) / unit.height()).toInt()
        val startTouchColumn = floor((startX - unit.left) / unit.width()).toInt()
        val startTouchRow = floor((startY - unit.top) / unit.height()).toInt()

        var left = startLeft
        var top = startTop
        var spanX = startSpanX
        var spanY = startSpanY
        val handle = activeHandle

        if (gesture == Gesture.MOVE) {
            left = (startLeft + touchColumn - startTouchColumn).coerceIn(0, columns - spanX)
            top = (startTop + touchRow - startTouchRow).coerceIn(0, rows - spanY)
        } else if (gesture == Gesture.RESIZE && handle != null) {
            val right = startLeft + startSpanX - 1
            val bottom = startTop + startSpanY - 1
            if (handle == Handle.W || handle == Handle.NW || handle == Handle.SW) {
                val newLeft = touchColumn.coerceIn(0, right)
                spanX = right - newLeft + 1
                left = newLeft
            }
            if (handle == Handle.E || handle == Handle.NE || handle == Handle.SE) {
                val newRight = touchColumn.coerceIn(left, columns - 1)
                spanX = newRight - left + 1
            }
            if (handle == Handle.N || handle == Handle.NW || handle == Handle.NE) {
                val newTop = touchRow.coerceIn(0, bottom)
                spanY = bottom - newTop + 1
                top = newTop
            }
            if (handle == Handle.S || handle == Handle.SW || handle == Handle.SE) {
                val newBottom = touchRow.coerceIn(top, rows - 1)
                spanY = newBottom - top + 1
            }
        }

        val index = top * columns + left
        if (index == previewIndex && spanX == previewSpanX && spanY == previewSpanY) {
            previewRect = cellRect(index, spanX, spanY)
        } else {
            previewIndex = index
            previewSpanX = spanX
            previewSpanY = spanY
            previewRect = cellRect(index, spanX, spanY)
            invalidate()
        }
    }

    private fun commitPreview() {
        val index = previewIndex
        val spanX = previewSpanX
        val spanY = previewSpanY
        val oldIndex = selectedIndex
        val old = cells.getOrNull(oldIndex) as? DesktopItem.Widget
        cancelGesture()
        if (old == null || index < 0 || (index == oldIndex && spanX == old.spanX && spanY == old.spanY)) {
            return
        }
        val reflowed = DesktopShortcutStore.reflowWidget(cells, oldIndex, index, spanX, spanY)
        if (reflowed == null) {
            Toast.makeText(context, "No room for a ${spanX}x$spanY widget", Toast.LENGTH_SHORT).show()
            invalidate()
            return
        }
        store.writeGrid(reflowed)
        cells = reflowed
        selectedIndex = index
        onChanged()
        refresh()
        invalidate()
    }

    private fun cancelGesture() {
        gesture = Gesture.NONE
        activeHandle = null
        previewRect = null
        previewIndex = -1
        previewSpanX = 1
        previewSpanY = 1
        parent?.requestDisallowInterceptTouchEvent(false)
        invalidate()
    }

    private fun unitRect(): Rect? = cellRect(0, 1, 1)

    private fun handleAt(x: Float, y: Float): Handle? {
        if (selectedRect.isEmpty) return null
        var best: Handle? = null
        var bestDistance = touchSlop
        for ((handle, point) in handlePoints(selectedRect)) {
            val distance = max(abs(x - point.x), abs(y - point.y))
            if (distance <= bestDistance) {
                bestDistance = distance
                best = handle
            }
        }
        return best
    }

    private fun handlePoints(rect: Rect): List<Pair<Handle, PointF>> {
        val left = rect.left.toFloat()
        val top = rect.top.toFloat()
        val right = rect.right.toFloat()
        val bottom = rect.bottom.toFloat()
        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f
        return listOf(
            Handle.NW to PointF(left, top),
            Handle.N to PointF(centerX, top),
            Handle.NE to PointF(right, top),
            Handle.E to PointF(right, centerY),
            Handle.SE to PointF(right, bottom),
            Handle.S to PointF(centerX, bottom),
            Handle.SW to PointF(left, bottom),
            Handle.W to PointF(left, centerY),
        )
    }

    // ── Drawing ─────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = previewRect ?: selectedRect.takeIf { selectedIndex >= 0 && !it.isEmpty }
        if (rect == null) return
        canvas.drawRect(
            rect.left - 1f, rect.top - 1f, rect.right + 1f, rect.bottom + 1f, shadowPaint,
        )
        canvas.drawRect(rect, framePaint)
        for ((_, point) in handlePoints(rect)) {
            canvas.drawCircle(point.x, point.y, handleRadius + 1f, handleEdgePaint)
            canvas.drawCircle(point.x, point.y, handleRadius, handlePaint)
        }
    }

    /** Removes a widget and releases its id. */
    fun remove(index: Int) {
        val mutable = store.readGrid(cellCount).toMutableList()
        val widget = mutable.getOrNull(index) as? DesktopItem.Widget ?: return
        DesktopShortcutStore.clearWidget(mutable, index)
        store.writeGrid(mutable)
        cells = mutable
        PrismWidgetHost.releaseId(context, widget.appWidgetId)
        clearSelection()
        onChanged()
        refresh()
    }

    private fun clearSelection() {
        dismissPopups()
        selectedIndex = -1
        previewRect = null
        gesture = Gesture.NONE
        activeHandle = null
        selectedRect.setEmpty()
        updateSelectionState()
        invalidate()
    }

    private fun dismissPopups() {
        menuPopup?.dismiss()
        menuPopup = null
        replacePopup?.dismiss()
        replacePopup = null
    }

    /** Which widget, if any, covers a point in this layer's coordinates. */
    fun widgetIndexAt(x: Float, y: Float): Int {
        for (child in children()) {
            if (x >= child.left && x < child.right && y >= child.top && y < child.bottom) {
                return child.tag as? Int ?: -1
            }
        }
        return -1
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

    private fun dp(value: Float): Int = IosUi.dp(context, value)

    private fun findActivity(): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }
}
