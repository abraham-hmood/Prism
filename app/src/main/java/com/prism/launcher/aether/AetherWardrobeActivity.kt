package com.prism.launcher.aether

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.aether.look.AetherLook
import com.prism.launcher.aether.look.AetherStyles
import com.prism.launcher.aether.look.AppearanceCatalog
import com.prism.launcher.aether.look.BodyCatalog
import com.prism.launcher.aether.look.BodyShape
import com.prism.launcher.aether.look.Item
import com.prism.launcher.aether.look.RealismStyles
import com.prism.launcher.aether.look.Rgb
import com.prism.launcher.aether.look.Slot
import com.prism.launcher.nora.IosUi

/**
 * Aether's wardrobe: a shop of clothes, makeup, hairstyles and hair colours.
 *
 * Three layouts, each with the same search box:
 *  1. **Home** -- the families (Clothes, Makeup, Hairstyles, Hair Colour), Body, and what she is wearing now.
 *  2. **A family** -- its appearance types (Shirts, Dresses, Shorts … / Eyeshadow, Lipstick …).
 *  3. **Try-on** -- her, full length, wearing the draft look, over the type's items. Tapping an item
 *     puts it on her at once; Save keeps the look.
 *
 * Everything combines: each item fills one slot (a top, a lipstick, a hair colour…), and the draft
 * keeps every slot until it is changed or removed. A dress replaces a separate top and bottom, as it
 * would in a real wardrobe.
 */
@SuppressLint("SetTextI18n")
class AetherWardrobeActivity : PrismBaseActivity() {

    private lateinit var root: FrameLayout
    private var draft: AetherLook = AetherLook.saved()
    private var saved: AetherLook = draft
    private var preview: AetherModelView? = null
    private val stack = ArrayList<() -> View>()
    private val stylePreviews by lazy { AetherStylePreviews(this) }
    private var previewsStarted = false

    private fun dp(v: Float) = IosUi.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(IosUi.groupedBackground(this@AetherWardrobeActivity)) }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (stack.size > 1) {
                    stack.removeAt(stack.size - 1)
                    show(stack[stack.size - 1], push = false)
                } else leave()
            }
        })
        show({ homeView() })
    }

    override fun onResume() {
        super.onResume()
        preview?.onResume()
    }

    override fun onPause() {
        preview?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (previewsStarted) stylePreviews.close()
        super.onDestroy()
    }

    private fun show(builder: () -> View, push: Boolean = true) {
        if (push) stack += builder
        (preview?.parent as? ViewGroup)?.removeView(preview)
        root.removeAllViews()
        root.addView(builder(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun leave() {
        if (draft == saved) { finish(); return }
        AlertDialog.Builder(this).setTitle("Keep this look?")
            .setMessage("You've changed Aether's look but haven't saved it.")
            .setPositiveButton("Save") { _, _ -> save(); finish() }
            .setNegativeButton("Discard") { _, _ -> finish() }
            .setNeutralButton("Keep editing", null).show()
    }

    private fun save() {
        AetherLook.save(draft)
        saved = draft
        toast("Saved. Aether is wearing it now.")
    }

    private fun toast(text: String) = android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show()

    // ── Pieces ─────────────────────────────────────────────────────────────────

    private fun header(title: String, subtitle: String?, back: Boolean): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val statusBar = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(24f) }
        setPadding(dp(16f), statusBar + dp(8f), dp(16f), dp(6f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = if (back) "‹" else "✕"
                textSize = if (back) 32f else 22f
                setTextColor(IosUi.accent(context))
                gravity = Gravity.CENTER
                contentDescription = if (back) "Back" else "Close"
                setOnClickListener { onBackPressedDispatcher.onBackPressed() }
            }, LinearLayout.LayoutParams(dp(44f), dp(44f)))
            addView(TextView(context).apply {
                text = title; textSize = 26f; typeface = Typeface.DEFAULT_BOLD; setTextColor(IosUi.label(context))
                maxLines = 1
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(IosUi.tintedButton(context, "Save").apply {
                setOnClickListener { save() }
                alpha = if (draft == saved) 0.5f else 1f
            })
        })
        if (subtitle != null) addView(TextView(context).apply {
            text = subtitle; textSize = 13f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(4f), 0, 0, dp(4f))
        })
    }

    private fun searchBox(hint: String, onQuery: (String) -> Unit): EditText = EditText(this).apply {
        this.hint = hint
        textSize = 16f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        background = IosUi.fieldBackground(context)
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        setTextColor(IosUi.label(context))
        setHintTextColor(IosUi.tertiaryLabel(context))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { onQuery(s?.toString().orEmpty()) }
        })
    }

    private fun swatch(colour: Rgb, size: Float = 30f): View = View(this).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(android.graphics.Color.rgb((colour.r * 255).toInt(), (colour.g * 255).toInt(), (colour.b * 255).toInt()))
            setStroke(dp(1f), IosUi.separator(context))
        }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    /** A row: optional swatch, title, subtitle, chevron. */
    private fun row(title: String, subtitle: String?, colour: Rgb?, chosen: Boolean = false, onClick: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
            setBackgroundColor(IosUi.cardBackground(context))
            if (colour != null) addView(swatch(colour).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(12f) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = title; textSize = 16f; setTextColor(if (chosen) IosUi.accent(context) else IosUi.label(context))
                    if (chosen) typeface = Typeface.DEFAULT_BOLD
                })
                if (subtitle != null) addView(TextView(context).apply { text = subtitle; textSize = 12.5f; setTextColor(IosUi.secondaryLabel(context)) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply { text = if (chosen) "✓" else "›"; textSize = 20f; setTextColor(if (chosen) IosUi.accent(context) else IosUi.tertiaryLabel(context)) })
            isClickable = true
            setOnClickListener { onClick() }
        }

    /** A RecyclerView of plain rows, for lists that can run to hundreds. */
    private fun listOfRows(): Pair<RecyclerView, RowsAdapter> {
        val adapter = RowsAdapter()
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context)
            this.adapter = adapter
            clipToPadding = false
            setPadding(0, 0, 0, dp(24f))
        }
        return list to adapter
    }

    private inner class RowsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<() -> View> = emptyList()
        fun submit(next: List<() -> View>) { rows = next; notifyDataSetChanged() }
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val host = holder.itemView as FrameLayout
            host.removeAllViews()
            host.addView(rows[position]())
        }
    }

    private fun sectionTitle(text: String): () -> View = {
        IosUi.sectionHeader(this, text.uppercase())
    }

    private fun itemRow(item: Item): () -> View = {
        val subtype = AppearanceCatalog.subtype(item.subtype)
        val chosen = draft.selection[item.slot] == item.id
        row(item.name, subtype?.name, item.swatch, chosen) { tryOn(item) }
    }

    private fun tryOn(item: Item) {
        draft = draft.with(item)
        preview?.setPreviewLook(draft)
        // From a search result, go to the item's own try-on page so she is shown wearing it.
        val top = stack.lastOrNull()
        if (preview?.parent == null || top == null) {
            show({ tryOnView(item.subtype) })
        } else {
            refreshTryOn?.invoke()
        }
    }

    // ── 1. Home ────────────────────────────────────────────────────────────────

    private fun homeView(): View {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val total = AppearanceCatalog.allSubtypes().sumOf { it.items.size }
        column.addView(header("Wardrobe", "${AppearanceCatalog.allSubtypes().size} kinds of thing to change · $total items", back = false))
        column.addView(realismDropdown(), margins())
        val (list, adapter) = listOfRows()
        fun render(query: String) {
            val rows = ArrayList<() -> View>()
            if (query.isBlank()) {
                rows += sectionTitle("Prebuilt styles · ${AetherStyles.all.size}")
                rows += { styleStrip() }
                rows += sectionTitle("Appearance types")
                AppearanceCatalog.families.forEach { family ->
                    rows += { row(family.name, "${family.blurb} · ${family.subtypes.size} types", null) { show({ familyView(family.id) }) } }
                }
                rows += {
                    val changed = draft.body.values.size
                    row("Body", "Face and body · ${BodyCatalog.Region.entries.size} areas" + if (changed > 0) " · $changed changed" else "", null, changed > 0) {
                        show({ bodyView() })
                    }
                }
                rows += sectionTitle("Wearing now")
                val wearing = draft.selection.mapNotNull { (_, id) -> AppearanceCatalog.item(id) }
                if (wearing.isEmpty()) rows += { row("Nothing chosen", null, null) {} }
                wearing.forEach { item -> rows += { row(item.name, item.slot.label, item.swatch) { show({ tryOnView(item.subtype) }) } } }
                if (wearing.any { it.slot.isClothing }) rows += {
                    row("Take everything off", "Every garment, underwear included (hair and makeup stay)", null) {
                        var bare = draft
                        Slot.entries.filter { it.isClothing }.forEach { bare = bare.without(it) }
                        draft = bare
                        render("")
                    }
                }
                rows += { row("Reset to Aether's own look", "Copper curls, black sports bra and leggings (her body is kept)", null) {
                    draft = AetherLook(AppearanceCatalog.defaultLook(), draft.body, draft.realism); render("") } }
            } else {
                val (types, items) = AppearanceCatalog.search(query)
                if (types.isNotEmpty()) rows += sectionTitle("Types")
                types.forEach { t -> rows += { row(t.name, "${t.items.size} items", null) { show({ tryOnView(t.id) }) } } }
                rows += sectionTitle("${items.size}${if (items.size >= 300) "+" else ""} items")
                items.forEach { rows += itemRow(it) }
            }
            adapter.submit(rows)
        }
        column.addView(searchBox("Search clothes, makeup, hair colours and hairstyles") { render(it) }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        render("")
        return column
    }

    /**
     * How she is drawn -- photographic, anime, cartoon, comic, painted... -- and the city around her with her: a
     * dropdown of every [RealismStyles] style, grouped by family. The choice is part of the draft look, saved with it.
     */
    private fun realismDropdown(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(8f), dp(8f), dp(8f))
        background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(IosUi.cardBackground(context)) }
        addView(TextView(context).apply {
            text = "Realism style"; textSize = 15f; setTextColor(IosUi.label(context)); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val styles = RealismStyles.all
        val labels = styles.map { "${it.family} · ${it.name}" }
        val spinner = Spinner(context, Spinner.MODE_DROPDOWN)
        spinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinner.setSelection(styles.indexOfFirst { it.id == draft.realism }.coerceAtLeast(0), false)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = styles[position]
                if (chosen.id == draft.realism) return
                draft = draft.withRealism(chosen.id)
                preview?.setPreviewLook(draft)
                toast("${chosen.name}: ${chosen.blurb}. Save to keep it.")
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        addView(spinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10f) })
    }

    private fun margins() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        setMargins(dp(16f), dp(4f), dp(16f), dp(8f))
    }

    // ── Prebuilt styles ────────────────────────────────────────────────────────

    /** A horizontal strip of every prebuilt style: a render of her in it, and its name. */
    private fun styleStrip(): View {
        previewsStarted = true
        val styles = AetherStyles.all
        val strip = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            clipToPadding = false
            setPadding(dp(12f), dp(4f), dp(12f), dp(8f))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        strip.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = styles.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val card = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(dp(124f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10f) }
                }
                val image = ImageView(parent.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    clipToOutline = true
                    background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(0xFFE9E4DE.toInt()) }
                }
                card.addView(image, LinearLayout.LayoutParams(dp(124f), dp(186f)))
                card.addView(TextView(parent.context).apply {
                    textSize = 12f
                    maxLines = 2
                    setTextColor(IosUi.label(context))
                    setPadding(dp(2f), dp(5f), dp(2f), 0)
                })
                return object : RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val style = styles[position]
                val card = holder.itemView as LinearLayout
                val image = card.getChildAt(0) as ImageView
                (card.getChildAt(1) as TextView).text = style.name
                image.tag = style.id
                image.setImageBitmap(null)
                stylePreviews.request(style) { bitmap: Bitmap -> if (image.tag == style.id) image.setImageBitmap(bitmap) }?.let { image.setImageBitmap(it) }
                card.setOnClickListener { show({ styleView(style) }) }
            }
        }
        return strip
    }

    /** One style on her, full length: wear it as it is, or keep changing it from there. */
    private fun styleView(style: AetherStyles.Style): View {
        draft = style.look.withRealism(draft.realism)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header(style.name, "${style.theme} · drag to turn her · pinch to zoom", back = true))
        val stage = previewView()
        stage.setPreviewLook(draft)
        column.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val wearing = TextView(this).apply {
            textSize = 13f
            setTextColor(IosUi.secondaryLabel(context))
            setPadding(dp(16f), dp(8f), dp(16f), dp(2f))
            text = draft.selection.values.mapNotNull { AppearanceCatalog.item(it)?.name }.take(6).joinToString(" · ")
        }
        column.addView(wearing)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12f), dp(4f), dp(12f), dp(12f)) }
        actions.addView(IosUi.tintedButton(this, "Undo").apply {
            setOnClickListener { draft = saved; preview?.setPreviewLook(draft); onBackPressedDispatcher.onBackPressed() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(IosUi.filledButton(this, "Wear this style").apply { setOnClickListener { save() } },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        column.addView(actions)
        return column
    }

    // ── 2. A family ────────────────────────────────────────────────────────────

    private fun familyView(familyId: String): View {
        val family = AppearanceCatalog.family(familyId) ?: return homeView()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header(family.name, family.blurb, back = true))
        val (list, adapter) = listOfRows()
        fun render(query: String) {
            val rows = ArrayList<() -> View>()
            if (query.isBlank()) {
                family.subtypes.forEach { t ->
                    val first = t.items.firstOrNull()
                    val wearing = draft.selection.values.firstOrNull { it.substringBefore(':') == t.id }?.let { AppearanceCatalog.item(it)?.name }
                    rows += { row(t.name, wearing?.let { "Wearing: $it" } ?: "${t.items.size} items", first?.swatch, wearing != null) { show({ tryOnView(t.id) }) } }
                }
            } else {
                val (types, items) = AppearanceCatalog.search(query, family.id)
                types.forEach { t -> rows += { row(t.name, "${t.items.size} items", null) { show({ tryOnView(t.id) }) } } }
                if (items.isNotEmpty()) rows += sectionTitle("${items.size} items")
                items.forEach { rows += itemRow(it) }
            }
            adapter.submit(rows)
        }
        column.addView(searchBox("Search ${family.name.lowercase()}") { render(it) }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        render("")
        return column
    }

    // ── 3. Try-on ──────────────────────────────────────────────────────────────

    private var refreshTryOn: (() -> Unit)? = null

    private fun previewView(): AetherModelView {
        preview?.let { return it }
        val view = AetherModelView(this)
        view.setBackgroundTint(IosUi.groupedBackground(this))
        view.setAccent(IosUi.accent(this))
        view.setFullBody(true)
        view.setPreviewLook(draft)
        view.activate()
        view.setInteractive(true, animated = false)
        preview = view
        return view
    }

    private fun tryOnView(subtypeId: String): View {
        val subtype = AppearanceCatalog.subtype(subtypeId) ?: return homeView()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header(subtype.name, "Tap to try on · drag to turn her · pinch to zoom", back = true))

        val stage = previewView()
        stage.setPreviewLook(draft)
        column.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f))

        val wearingLine = TextView(this).apply { textSize = 13f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(16f), dp(8f), dp(16f), dp(2f)) }
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12f), dp(4f), dp(12f), dp(4f)) }
        val slot = subtype.items.firstOrNull()?.slot ?: subtype.slot
        // Everything comes off, underwear included: she can be fully nude.
        actions.addView(IosUi.tintedButton(this, "Remove ${slot.label.lowercase()}").apply {
            setOnClickListener {
                draft = draft.without(slot)
                preview?.setPreviewLook(draft)
                refreshTryOn?.invoke()
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(IosUi.tintedButton(this, "Undo changes").apply {
            setOnClickListener { draft = saved; preview?.setPreviewLook(draft); refreshTryOn?.invoke() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(IosUi.filledButton(this, "Save look").apply { setOnClickListener { save(); refreshTryOn?.invoke() } },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(wearingLine)
        column.addView(actions)

        val (list, adapter) = listOfRows()
        var query = ""
        fun render() {
            val current = draft.itemIn(slot)
            wearingLine.text = "${slot.label}: " + (current?.name ?: "none") + if (draft != saved) "  ·  unsaved" else ""
            val items = if (query.isBlank()) subtype.items
                else subtype.items.filter { item -> query.lowercase().split(' ').filter { it.isNotBlank() }.all { item.name.lowercase().contains(it) } }
            adapter.submit(items.map { itemRow(it) })
        }
        refreshTryOn = { render() }
        column.addView(searchBox("Search ${subtype.name.lowercase()}") { query = it; render() }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        render()
        return column
    }

    // ── Body ───────────────────────────────────────────────────────────────────
    //
    // The same three steps as the shop: the body's areas (with a search box for every modifier and
    // every named shape), one area's modifiers over her preview, and one shape list.

    private fun setBody(shape: BodyShape) {
        draft = draft.withBody(shape)
        preview?.setPreviewLook(draft)
        refreshBody?.invoke()
        watchReshaping()
    }

    private var refreshBody: (() -> Unit)? = null
    private var statusLine: TextView? = null

    /** Shows "Reshaping her…" until the preview has built the new body. */
    private fun watchReshaping() {
        val line = statusLine ?: return
        fun tick() {
            if (preview?.isBuildingLook == true) {
                line.text = "Reshaping her…"
                line.postDelayed({ tick() }, 150)
            } else line.text = if (draft != saved) "Unsaved changes" else "Saved"
        }
        line.postDelayed({ tick() }, 60)
    }

    private fun choose(m: BodyCatalog.Modifier.Choice, index: Int) {
        var next = draft.body.with(m.id, index.toFloat())
        // An ethnicity suggests a starting colour and undertone; both stay editable.
        if (m.id == "skin.ethnicity" && index > 0) {
            val (_, colour, tone) = BodyCatalog.ETHNICITIES[index - 1]
            next = next.with("skin.colour", (colour + 1).toFloat()).with("skin.tone", (tone + 1).toFloat())
        }
        setBody(next)
    }

    private fun optionSwatch(m: BodyCatalog.Modifier, index: Int): Rgb? = when {
        index <= 0 -> null
        m.id == "skin.colour" -> BodyCatalog.SKIN_COLOURS[index - 1].second
        m.id == "skin.tone" -> BodyCatalog.SKIN_TONES[index - 1].second.let { t ->
            Rgb((0.78f * t.r).coerceIn(0f, 1f), (0.6f * t.g).coerceIn(0f, 1f), (0.5f * t.b).coerceIn(0f, 1f))
        }
        m.id == "skin.ethnicity" -> BodyCatalog.SKIN_COLOURS[BodyCatalog.ETHNICITIES[index - 1].second].second
        else -> null
    }

    private fun valueText(m: BodyCatalog.Modifier): String = when (m) {
        is BodyCatalog.Modifier.Slider -> m.label(draft.body.slider(m.id), draft.body)
        is BodyCatalog.Modifier.Choice -> m.options.getOrElse(draft.body.choice(m.id)) { m.options[0] }
    }

    private fun bodyView(): View {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header("Body", "${BodyCatalog.modifiers.size} face and body modifiers", back = true))
        val (list, adapter) = listOfRows()
        fun render(query: String) {
            val rows = ArrayList<() -> View>()
            if (query.isBlank()) {
                BodyCatalog.Region.entries.forEach { region ->
                    val changed = BodyCatalog.inRegion(region).count { draft.body.values.containsKey(it.id) }
                    val swatch = if (region == BodyCatalog.Region.SKIN) optionSwatch(BodyCatalog.modifier("skin.colour")!!, draft.body.choice("skin.colour")) else null
                    rows += { row(region.label, region.blurb + if (changed > 0) " · $changed changed" else "", swatch, changed > 0) { show({ regionView(region) }) } }
                }
                rows += { row("Reset her body", "Back to the scan, exactly as it was", null) { setBody(BodyShape.SCANNED); render("") } }
            } else {
                val hits = BodyCatalog.search(query)
                if (hits.isEmpty()) rows += { row("Nothing matches \"$query\"", null, null) {} }
                hits.forEach { hit ->
                    val m = hit.modifier
                    val option = hit.option
                    val build: () -> View = if (option == null) {
                        { row(m.name, "${m.region.label} · ${valueText(m)}", null) { show({ regionView(m.region) }) } }
                    } else {
                        val choice = m as BodyCatalog.Modifier.Choice
                        { row(choice.options[option], "${m.name} · ${m.region.label}", optionSwatch(m, option), draft.body.choice(m.id) == option) {
                            choose(choice, option); show({ choiceView(m.id) })
                        } }
                    }
                    rows.add(build)
                }
            }
            adapter.submit(rows)
        }
        refreshBody = { render("") }
        column.addView(searchBox("Search body and face modifiers") { render(it) }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        render("")
        return column
    }

    /** Her preview, a status line and Undo / Save, shared by the area and shape pages. */
    private fun bodyStage(column: LinearLayout, title: String, subtitle: String) {
        column.addView(header(title, subtitle, back = true))
        val stage = previewView()
        stage.setPreviewLook(draft)
        column.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f))
        val status = TextView(this).apply {
            textSize = 13f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(16f), dp(6f), dp(16f), dp(2f))
            text = if (draft != saved) "Unsaved changes" else "Saved"
        }
        statusLine = status
        column.addView(status)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12f), dp(4f), dp(12f), dp(4f)) }
        actions.addView(IosUi.tintedButton(this, "Undo changes").apply {
            setOnClickListener { draft = saved; preview?.setPreviewLook(draft); refreshBody?.invoke(); watchReshaping() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        actions.addView(IosUi.filledButton(this, "Save").apply { setOnClickListener { save(); status.text = "Saved"; refreshBody?.invoke() } },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        column.addView(actions)
        if (preview?.isBuildingLook == true) watchReshaping()
    }

    private fun regionView(region: BodyCatalog.Region): View {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyStage(column, region.label, "Drag to turn her · pinch to zoom")
        val (list, adapter) = listOfRows()
        var query = ""
        fun render() {
            val words = query.lowercase().split(' ').filter { it.isNotBlank() }
            val mods = BodyCatalog.inRegion(region).filter { m -> words.all { "${m.name} ${m.blurb}".lowercase().contains(it) } }
            val rows = ArrayList<() -> View>()
            mods.forEach { m -> rows += modifierRow(m) }
            rows += { row("Reset ${region.label.lowercase()}", "Every ${region.label.lowercase()} modifier back to the scan", null) {
                setBody(BodyShape(draft.body.values.filterKeys { id -> BodyCatalog.modifier(id)?.region != region }))
            } }
            adapter.submit(rows)
        }
        refreshBody = { render() }
        column.addView(searchBox("Search ${region.label.lowercase()} modifiers") { query = it; render() }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f))
        render()
        return column
    }

    private fun modifierRow(m: BodyCatalog.Modifier): () -> View = when (m) {
        is BodyCatalog.Modifier.Choice -> {
            { row(m.name, valueText(m), optionSwatch(m, draft.body.choice(m.id)), draft.body.choice(m.id) > 0) { show({ choiceView(m.id) }) } }
        }
        is BodyCatalog.Modifier.Slider -> { { sliderRow(m) } }
    }

    private fun sliderRow(m: BodyCatalog.Modifier.Slider): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16f), dp(10f), dp(16f), dp(6f))
        setBackgroundColor(IosUi.cardBackground(context))
        // Muscle definition only means something on a toned, athletic or ripped stomach.
        val enabled = m.id != "abs.definition" ||
            BodyCatalog.STOMACH_TYPES.getOrNull(draft.body.choice("abs.type")) in BodyCatalog.DEFINED_STOMACHS
        val value = TextView(context).apply { textSize = 13f; setTextColor(IosUi.secondaryLabel(context)); text = valueText(m) }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(context).apply { text = m.name; textSize = 16f; setTextColor(IosUi.label(context)) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(value)
        })
        if (!enabled) addView(TextView(context).apply {
            text = "Choose a toned, athletic or ripped stomach type first"; textSize = 12f; setTextColor(IosUi.tertiaryLabel(context))
        })
        addView(SeekBar(context).apply {
            max = 200
            progress = ((draft.body.slider(m.id) + 1f) * 100f).toInt()
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.4f
            contentDescription = m.name
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                private fun at(p: Int) = ((p - 100) / 100f).let { if (kotlin.math.abs(it) < 0.03f) 0f else it }
                override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) { value.text = m.label(at(p), draft.body) }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                // Applied on release: reshaping her takes a moment, so not on every step of a drag.
                override fun onStopTrackingTouch(bar: SeekBar?) { setBody(draft.body.with(m.id, at(bar?.progress ?: 100))) }
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (m.id == "feet.size") addView(TextView(context).apply {
            text = "Size standard: ${valueText(BodyCatalog.modifier("feet.standard")!!)} (change it below)"
            textSize = 12f; setTextColor(IosUi.tertiaryLabel(context))
        })
    }

    private fun choiceView(id: String): View {
        val m = BodyCatalog.modifier(id) as? BodyCatalog.Modifier.Choice ?: return bodyView()
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyStage(column, m.name, "${m.options.size - 1} options · tap to try one")
        val (list, adapter) = listOfRows()
        var query = ""
        fun render() {
            val words = query.lowercase().split(' ').filter { it.isNotBlank() }
            val current = draft.body.choice(id)
            val rows = ArrayList<() -> View>()
            m.options.forEachIndexed { i, name ->
                if (words.all { name.lowercase().contains(it) }) {
                    rows += { row(name, if (i == 0) "As scanned" else null, optionSwatch(m, i), current == i) { choose(m, i) } }
                }
            }
            adapter.submit(rows)
        }
        refreshBody = { render() }
        column.addView(searchBox("Search ${m.name.lowercase()}") { query = it; render() }, margins())
        column.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f))
        render()
        return column
    }
}
