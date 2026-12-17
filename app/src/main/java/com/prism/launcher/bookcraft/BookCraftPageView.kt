package com.prism.launcher.bookcraft

import android.app.*
import androidx.core.widget.doAfterTextChanged
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.os.*
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.*
import androidx.viewpager2.widget.ViewPager2
import com.prism.launcher.PrismBaseActivity
import com.prism.launcher.PrismSettings
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismThemes
import kotlinx.coroutines.*
import java.io.File

private fun Context.dp(n: Int) = (n*resources.displayMetrics.density).toInt()
private fun Context.palette() = PrismThemes.modeFor(IosUi.isDark(this)).palette
private fun Context.label(value: String, size: Int = 16) = TextView(this).apply {
    text=value
    textSize=size.toFloat()
    setTextColor(context.palette().text.toInt())
}
private fun Context.openBook(id: String) {
    startActivity(Intent(this,BookActivity::class.java).putExtra("book",id).apply {
        if (this@openBook !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    })
}
private fun Context.leaf(file: File?, title: String, scope: CoroutineScope, small: Boolean=false): View {
    if (file==null || file.extension=="txt") {
        val view=label(title,if (small) 16 else 20).apply {
            typeface=Typeface.SERIF
            gravity=if (small) Gravity.CENTER else Gravity.START
            setLineSpacing(0f,1.3f)
            val pad=context.dp(if (small) 10 else 24)
            setPadding(pad,pad,pad,pad)
            setBackgroundColor(context.palette().raised.toInt())
        }
        if (file!=null) scope.launch { view.text=withContext(Dispatchers.IO) { runCatching { file.readText() }.getOrDefault("") } }
        return if (small) view else ScrollView(this).apply { addView(view,-1,-2) }
    }
    return ImageView(this).apply {
        scaleType=if (small) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        contentDescription=title
        scope.launch {
            setImageBitmap(withContext(Dispatchers.IO) {
                BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply { inSampleSize=if (small) 4 else 1 })
            })
        }
    }
}

class BookCraftPageView(context: Context): FrameLayout(context) {
    private var scope = MainScope()
    private val grid=RecyclerView(context)
    private val actions=LinearLayout(context).apply { orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER }
    private val empty=context.label("Upload a book to start your library.").apply { gravity=Gravity.CENTER }
    init {
        setBackgroundColor(context.palette().background.toInt())
        val pad=context.dp(16)
        addView(context.label("BookCraft",25).apply { setTypeface(typeface,Typeface.BOLD) },
            LayoutParams(-2,-2).apply { leftMargin=pad; topMargin=pad })
        grid.setPadding(pad/2,0,pad/2,context.dp(152))
        grid.clipToPadding=false
        grid.layoutManager=GridLayoutManager(context,2)
        grid.addOnLayoutChangeListener { _,l,_,r,_,_,_,_,_ ->
            (grid.layoutManager as GridLayoutManager).spanCount=maxOf(2,(r-l)/context.dp(154))
        }
        addView(grid,LayoutParams(-1,-1).apply { topMargin=context.dp(62) })
        addView(empty,LayoutParams(-1,-2,Gravity.CENTER))
        val side=if (PrismSettings.getRtlLayout()) Gravity.LEFT else Gravity.RIGHT
        addView(actions,LayoutParams(-2,-2,Gravity.BOTTOM or side).apply { setMargins(pad,pad,pad,pad) })
    }

    private fun button(create: Boolean, small: Boolean) {
        val size=context.dp(if (small) 48 else 68)
        actions.addView(ImageButton(context).apply {
            contentDescription=if (create) "Create book" else "Upload"
            setImageResource(if (create) android.R.drawable.ic_input_add else android.R.drawable.ic_menu_upload)
            setColorFilter(Color.WHITE)
            background=GradientDrawable().apply {
                shape=GradientDrawable.OVAL
                setColor(if (small) 0xFF626977.toInt() else 0xFF1976ED.toInt())
            }
            elevation=context.dp(5).toFloat()
            setOnClickListener {
                if (create) context.openBook("create") else {
                    val panel=LinearLayout(context).apply {
                        orientation=LinearLayout.VERTICAL
                        setBackgroundColor(context.palette().raised.toInt())
                    }
                    val popup=PopupWindow(panel,-2,-2,true).apply {
                        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                        elevation=context.dp(8).toFloat()
                        isOutsideTouchable=true
                    }
                    for ((caption,action) in listOf("Import CBZ books" to "folder", "Import single file books" to "import")) {
                        panel.addView(context.label(caption).apply {
                            val pad=context.dp(16)
                            setPadding(pad,pad,pad,pad)
                            setOnClickListener { popup.dismiss(); context.openBook(action) }
                        },-1,-2)
                    }
                    val bounds = IntArray(2)
                    getLocationInWindow(bounds)
                    panel.measure(MeasureSpec.makeMeasureSpec(rootView.width, MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(rootView.height, MeasureSpec.AT_MOST))
                    val x = if (PrismSettings.getRtlLayout()) bounds[0] else bounds[0] + width - panel.measuredWidth
                    val y = bounds[1] - panel.measuredHeight - context.dp(10)
                    popup.showAtLocation(this, Gravity.TOP or Gravity.LEFT, x.coerceAtLeast(0), y.coerceAtLeast(0))
                }
            }
        },LinearLayout.LayoutParams(size,size).apply { topMargin=context.dp(10) })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope=MainScope()
        scope.launch {
            var last: Boolean?=null
            while (isActive) {
                val active=BookWriter.available()
                if (last!=active) {
                    last=active
                    actions.removeAllViews()
                    button(false,active)
                    if (active) button(true,false)
                }
                delay(1500)
            }
        }
        scope.launch {
            Library.revision.collect {
                val books=withContext(Dispatchers.IO) { Library.books() }
                empty.visibility=if (books.isEmpty()) VISIBLE else GONE
                grid.adapter=object: RecyclerView.Adapter<Holder>() {
                    override fun getItemCount()=books.size
                    override fun onCreateViewHolder(parent: ViewGroup,type: Int)=Holder(FrameLayout(context))
                    override fun onBindViewHolder(holder: Holder, position: Int) {
                        val book=books[position]
                        holder.frame.removeAllViews()
                        holder.frame.addView(LinearLayout(context).apply {
                            orientation=LinearLayout.VERTICAL
                            val pad=context.dp(8)
                            setPadding(pad,pad,pad,pad)
                            addView(context.leaf(book.cover,book.title,scope,true),-1,context.dp(206))
                            addView(context.label(book.title,17).apply {
                                setTypeface(typeface,Typeface.BOLD)
                                maxLines=2
                                setPadding(0,pad,0,0)
                            })
                            addView(context.label(book.author,14).apply {
                                setTextColor(context.palette().muted.toInt())
                                maxLines=1
                            })
                            setOnClickListener {
                                if (!book.series) context.openBook(book.dir.name)
                                else context.startActivity(Intent(context,ChaptersActivity::class.java)
                                    .putExtra("series",book.dir.name).apply {
                                        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                            }
                        },-1,-2)
                    }
                }
            }
        }
    }
    override fun onDetachedFromWindow() { scope.cancel(); super.onDetachedFromWindow() }
}

private class Holder(val frame: FrameLayout): RecyclerView.ViewHolder(frame)

class BookActivity: PrismBaseActivity() {
    private val folderPicker=registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri==null) finish() else lifecycleScope.launch {
            try {
                val result=withContext(Dispatchers.IO) {
                    val root=requireNotNull(androidx.documentfile.provider.DocumentFile.fromTreeUri(this@BookActivity,uri))
                    val files=mutableListOf<CbzSource>()
                    val seen=mutableSetOf<android.net.Uri>()
                    val pending=ArrayDeque<Pair<androidx.documentfile.provider.DocumentFile,String>>()
                    pending.add(root to "")
                    while (pending.isNotEmpty()) {
                        ensureActive()
                        val (dir,prefix)=pending.removeFirst()
                        if (!seen.add(dir.uri)) continue
                        for (child in dir.listFiles()) {
                            val name=child.name ?: continue
                            if (child.isDirectory) pending.add(child to "$prefix$name/")
                            else if (name.endsWith(".cbz",true) ||
                                (prefix.isEmpty() && name.substringBeforeLast('.').equals("cover",true))) {
                                files.add(CbzSource(prefix+name) {
                                    contentResolver.openInputStream(child.uri) ?: throw java.io.IOException(name)
                                })
                            }
                        }
                    }
                    Library.importCbzFolder(root.name ?: "CBZ book",files)
                }
                if (result.skipped.isNotEmpty()) Toast.makeText(this@BookActivity,
                    "Skipped ${result.skipped.size} unreadable chapters.",Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this@BookActivity,e.message ?: "Folder import failed",Toast.LENGTH_LONG).show()
            }
            finish()
        }
    }
    private val picker=registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri==null) finish() else lifecycleScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val name=contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: uri.lastPathSegment.orEmpty()
                    requireNotNull(contentResolver.openInputStream(uri)).use { stream ->
                        Library.importBook(name,stream) { file ->
                            PdfRenderer(ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                                repeat(pdf.pageCount) { i ->
                                    pdf.openPage(i).use { page ->
                                        val ratio=1800f/maxOf(page.width,page.height)
                                        val bmp=Bitmap.createBitmap((ratio*page.width).toInt(),(ratio*page.height).toInt(),Bitmap.Config.ARGB_8888)
                                        try {
                                            bmp.eraseColor(Color.WHITE)
                                            page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                            val output=next()
                                            output.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
                                            if (i==0) output.copyTo(File(dir,"cover.png"))
                                        } finally { bmp.recycle() }
                                    }
                                }
                            }
                        }
                    }
                }
            }.onFailure { Toast.makeText(this@BookActivity,it.message ?: "Import failed",Toast.LENGTH_LONG).show() }
            finish()
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(palette().background.toInt())
        }
        setContentView(root)
        when (val key=intent.getStringExtra("book")) {
            "folder" -> {
                root.gravity=Gravity.CENTER
                root.addView(label("Importing CBZ chapters…"))
                if (savedInstanceState==null) folderPicker.launch(null)
            }
            "import" -> {
                root.gravity=Gravity.CENTER
                root.addView(label("Importing book…"))
                if (savedInstanceState==null) picker.launch(arrayOf("*/*"))
            }
            "create" -> studio(root)
            else -> lifecycleScope.launch {
                val book=withContext(Dispatchers.IO) {
                    val parent=Library.books().find { it.dir.name==key }
                    if (parent?.series == true) Library.chapters(parent).find { it.dir.name==intent.getStringExtra("chapter") }
                    else parent
                }
                if (book==null) { finish(); return@launch }
                root.addView(ViewPager2(this@BookActivity).apply {
                    layoutDirection=if (PrismSettings.getRtlLayout()) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    adapter=object: RecyclerView.Adapter<Holder>() {
                        override fun getItemCount()=book.count
                        override fun onCreateViewHolder(parent: ViewGroup,type: Int)=Holder(CurlFrame(parent.context, palette().background.toInt()).apply {
                            layoutParams=RecyclerView.LayoutParams(-1,-1)
                        })
                        override fun onBindViewHolder(holder: Holder,position: Int) {
                            holder.frame.removeAllViews()
                            holder.frame.addView(context.leaf(book.page(position+1),book.title,lifecycleScope),-1,-1)
                        }
                    }
                    if (book.chapter) {
                        registerOnPageChangeCallback(object: ViewPager2.OnPageChangeCallback() {
                            override fun onPageSelected(position: Int) {
                                if (position == book.count-1) lifecycleScope.launch(Dispatchers.IO) { book.markRead() }
                            }
                        })
                    }
                    setPageTransformer { view,pos ->
                        (view as CurlFrame).position(pos, layoutDirection == View.LAYOUT_DIRECTION_RTL)
                    }
                },-1,-1)
            }
        }
    }

    private fun studio(root: LinearLayout) {
        val pad=dp(10)
        root.setPadding(pad,pad,pad,pad)
        val preview=FrameLayout(this)
        root.addView(preview,LinearLayout.LayoutParams(-1,0,1f))
        val status=label("",14)
        val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList=android.content.res.ColorStateList.valueOf(palette().accent.toInt())
        }
        root.addView(status)
        root.addView(bar,-1,-2)
        val row=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL; layoutDirection=View.LAYOUT_DIRECTION_LTR }
        root.addView(row,-1,-2)
        var plan=BookPlan()
        val choices=BookWriter.choices()
        row.addView(label("⚙",26).apply {
            contentDescription="Book settings"
            gravity=Gravity.CENTER
            setOnClickListener { bookOptions(it,plan) { updated -> plan=updated } }
        },dp(48),dp(48))
        val prompt=EditText(this).apply {
            hint=if (resources.configuration.screenWidthDp < 480) "Prompt" else "Describe your book"
            setHintTextColor(palette().muted.toInt())
            setTextColor(palette().text.toInt())
            maxLines=4
        }
        row.addView(prompt,LinearLayout.LayoutParams(0,-2,1f))
        val styles=if (choices.isEmpty()) null else Spinner(this, Spinner.MODE_DROPDOWN).apply {
            contentDescription = "Illustration style"
            val colors = palette()
            fun surface() = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(colors.card.toInt())
                setStroke(dp(1), colors.divider.toInt())
            }
            background = surface()
            setPadding(0, 0, 0, 0)
            setPopupBackgroundDrawable(surface())
            val available = resources.configuration.screenWidthDp
            val fieldWidth = dp((available / 3).coerceIn(104, 148))
            dropDownWidth = fieldWidth
            adapter = object : ArrayAdapter<String>(this@BookActivity, android.R.layout.simple_spinner_item, choices) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup) =
                    context.label("${getItem(position)}  ▾", 14).apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(5), 0, dp(5), 0)
                        setSingleLine()
                        setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        layoutParams = AbsListView.LayoutParams(-1, dp(44))
                    }
                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) =
                    context.label(getItem(position).orEmpty(), 15).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8), 0, dp(8), 0)
                        setSingleLine()
                        setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        layoutParams = AbsListView.LayoutParams(-1, dp(48))
                        if (position == selectedItemPosition) setTextColor(colors.accent.toInt())
                    }
            }
            row.addView(this, LinearLayout.LayoutParams(fieldWidth, dp(44)).apply { marginStart = dp(6) })
        }
        val send=ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_send)
            contentDescription="Generate"
            setColorFilter(palette().accent.toInt())
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                if (prompt.text.isNotBlank() || plan.title.isNotBlank()) startForegroundService(Intent(context,BookService::class.java)
                    .putExtra("prompt",prompt.text.toString()).putExtra("pages",plan.pages)
                    .putExtra("chapters",plan.chapters).putExtra("title",plan.title)
                    .putExtra("style",styles?.selectedItem?.toString()))
            }
        }
        row.addView(send,dp(44),dp(48))
        lifecycleScope.launch {
            BookWriter.state.collect { state ->
                status.text=state.status
                bar.visibility=if (state.running) View.VISIBLE else View.GONE
                bar.max=state.total
                bar.progress=state.done
                send.isEnabled=!state.running
                for (i in 0 until row.childCount) row.getChildAt(i).isEnabled=!state.running
                preview.removeAllViews()
                preview.addView(leaf(state.preview,"Your book preview",lifecycleScope),-1,-1)
            }
        }
    }
}

class BookService: Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        if (BookWriter.state.value.running) return START_NOT_STICKY
        val manager=getSystemService(NotificationManager::class.java)
        val channel="bookcraft"
        manager.createNotificationChannel(NotificationChannel(channel,"BookCraft",NotificationManager.IMPORTANCE_LOW))
        val open=PendingIntent.getActivity(this,0,Intent(this,BookActivity::class.java).putExtra("book","create"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun notification(state: Writing)=Notification.Builder(this,channel)
            .setContentTitle("BookCraft").setContentText(state.status).setSmallIcon(android.R.drawable.ic_menu_edit)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .setProgress(state.total,state.done,false).build()
        startForeground(8743,notification(Writing(0,1,"Starting book")))
        Thread {
            try {
                BookWriter.generate(intent?.getStringExtra("prompt").orEmpty(),BookPlan(
                    intent?.getIntExtra("pages",1) ?: 1, intent?.getIntExtra("chapters",1) ?: 1,
                    intent?.getStringExtra("title").orEmpty()),
                    intent?.getStringExtra("style")) { manager.notify(8743,notification(it)) }
            } finally { stopSelf() }
        }.start()
        return START_NOT_STICKY
    }
}

private fun Context.bookOptions(anchor: View, initial: BookPlan, changed: (BookPlan) -> Unit) {
    var plan = initial
    val root = anchor.rootView
    val pos = IntArray(2)
    anchor.getLocationInWindow(pos)
    val maxW = root.width
    val maxH = root.height
    var w = minOf(dp(360),maxW)
    var h = minOf(dp(326),maxH)
    var x = pos[0].coerceIn(0,maxW-w)
    var y = (pos[1]-h-dp(6)).coerceIn(0,maxH-h)
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10),0,dp(10),0)
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(palette().card.toInt())
            setStroke(dp(1),palette().divider.toInt())
        }
    }
    val popup = PopupWindow(panel,w,h,true).apply {
        isOutsideTouchable = true
        elevation = dp(10).toFloat()
        setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
    }
    fun handle(view: View, resize: Boolean) {
        var dx = 0f
        var dy = 0f
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                dx = event.rawX - (if (resize) w else x)
                dy = event.rawY - (if (resize) h else y)
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                val a = (event.rawX-dx).toInt()
                val b = (event.rawY-dy).toInt()
                if (resize) {
                    w = a.coerceIn(minOf(dp(300),maxW-x),maxW-x)
                    h = b.coerceIn(minOf(dp(180),maxH-y),maxH-y)
                } else {
                    x = a.coerceIn(0,maxW-w)
                    y = b.coerceIn(0,maxH-h)
                }
                popup.update(x,y,w,h)
            }
            true
        }
    }
    val header = LinearLayout(this)
    header.addView(label("⠿  Book settings").apply {
        gravity=Gravity.CENTER_VERTICAL
        handle(this,false)
    },LinearLayout.LayoutParams(0,-1,1f))
    header.addView(label("×",22).apply {
        gravity=Gravity.CENTER
        setOnClickListener { popup.dismiss() }
    },dp(44),-1)
    panel.addView(header,-1,dp(44))
    val body = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    panel.addView(ScrollView(this).apply { addView(body) },LinearLayout.LayoutParams(-1,0,1f))
    body.addView(EditText(this).apply {
        hint="Book title"
        setSingleLine()
        setText(plan.title)
        setTextColor(palette().text.toInt())
        setHintTextColor(palette().muted.toInt())
        doAfterTextChanged { plan=plan.copy(title=it.toString()); changed(plan) }
    },-1,dp(54))
    val counters = BookPlan.fields.indices.map { label(plan.label(it)).apply { gravity=Gravity.CENTER } }
    val pair = LinearLayout(this)
    body.addView(pair,-1,-2)
    BookPlan.fields.forEachIndexed { index, name ->
        val group = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
        group.addView(label(name,14).apply { gravity=Gravity.CENTER },-1,dp(30))
        val row = LinearLayout(this).apply { gravity=Gravity.CENTER }
        fun button(delta: Int) = label(if (delta<0) "−" else "+",22).apply {
            gravity=Gravity.CENTER
            contentDescription=(if (delta<0) "Decrease " else "Increase ")+name
            setOnClickListener {
                plan=plan.change(index,delta)
                counters.forEachIndexed { i,v -> v.text=plan.label(i) }
                changed(plan)
            }
        }
        row.addView(button(-1),dp(44),-1)
        row.addView(counters[index],LinearLayout.LayoutParams(0,-1,1f))
        row.addView(button(1),dp(44),-1)
        group.addView(row,-1,dp(46))
        if (index<2) pair.addView(group,LinearLayout.LayoutParams(0,-2,1f))
        else body.addView(group,-1,-2)
    }
    panel.addView(label("◢",20).apply {
        gravity=Gravity.CENTER
        contentDescription="Resize"
        handle(this,true)
    },LinearLayout.LayoutParams(dp(44),dp(40)).apply { gravity=Gravity.RIGHT })
    popup.showAtLocation(anchor,Gravity.TOP or Gravity.LEFT,x,y)
}

class ChaptersActivity : PrismBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val key=intent.getStringExtra("series")
        val pad=dp(12)
        val colors=palette()
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(colors.background.toInt())
            setPadding(pad,pad,pad,0)
        }
        val heading=label("",22).apply { setTypeface(typeface,Typeface.BOLD) }
        val search=EditText(this).apply {
            hint="Search chapters"
            setTextColor(colors.text.toInt())
            setHintTextColor(colors.muted.toInt())
            setSingleLine()
        }
        val filter=ImageButton(this).apply {
            contentDescription="Filter chapters"
            setImageResource(android.R.drawable.ic_menu_sort_by_size)
            setColorFilter(colors.text.toInt())
            setBackgroundColor(Color.TRANSPARENT)
        }
        val grid=RecyclerView(this).apply {
            layoutManager=GridLayoutManager(context,2)
            addOnLayoutChangeListener { _,l,_,r,_,_,_,_,_ ->
                (layoutManager as GridLayoutManager).spanCount=maxOf(2,(r-l)/dp(154))
            }
        }
        val empty=label("Loading…").apply { gravity=Gravity.CENTER }
        root.addView(heading,-1,-2)
        root.addView(LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            layoutDirection=View.LAYOUT_DIRECTION_LTR
            addView(search,LinearLayout.LayoutParams(0,-2,1f))
            addView(filter,dp(48),dp(48))
        },-1,-2)
        root.addView(empty,-1,-2)
        root.addView(grid,-1,-1)
        setContentView(root)
        var chapters=emptyList<Book>()
        var visible=emptyList<Book>()
        var hide=false
        grid.adapter=object: RecyclerView.Adapter<Holder>() {
            override fun getItemCount()=visible.size
            override fun onCreateViewHolder(parent: ViewGroup,type: Int)=Holder(FrameLayout(parent.context))
            override fun onBindViewHolder(holder: Holder, position: Int) {
                val chapter=visible[position]
                holder.frame.removeAllViews()
                holder.frame.addView(LinearLayout(this@ChaptersActivity).apply {
                    orientation=LinearLayout.VERTICAL
                    setPadding(pad/2,pad,pad/2,pad)
                    val cover=context.leaf(chapter.cover,chapter.title,lifecycleScope,true)
                    if (chapter.read && cover is ImageView) {
                        cover.colorFilter=ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                        cover.alpha=.54f
                    }
                    addView(cover,-1,dp(206))
                    addView(context.label(chapter.title).apply { setPadding(0,pad/2,0,0) })
                    setOnClickListener {
                        startActivity(Intent(context,BookActivity::class.java).putExtra("book",key)
                            .putExtra("chapter",chapter.dir.name))
                    }
                },-1,-2)
            }
        }
        fun refresh() {
            val query=search.text.toString().trim()
            visible=chapters.filter { (!hide || !it.read) && it.title.contains(query,true) }
            grid.adapter?.notifyDataSetChanged()
            empty.text="No matching chapters"
            empty.visibility=if (visible.isEmpty()) View.VISIBLE else View.GONE
        }
        search.doAfterTextChanged { refresh() }
        filter.setOnClickListener {
            val check=CheckBox(this).apply {
                text="Hide read chapters"
                isChecked=hide
                setTextColor(colors.text.toInt())
                setPadding(pad,pad,pad,pad)
            }
            val popup=PopupWindow(check,-2,-2,true).apply {
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(colors.raised.toInt()))
                elevation=dp(8).toFloat()
                isOutsideTouchable=true
            }
            check.setOnCheckedChangeListener { _,checked -> hide=checked; refresh(); popup.dismiss() }
            popup.showAsDropDown(filter,0,0,Gravity.RIGHT)
        }
        lifecycleScope.launch {
            val series=withContext(Dispatchers.IO) { Library.books().find { it.dir.name==key && it.series } }
            if (series==null) { finish(); return@launch }
            heading.text=series.title
            Library.revision.collect {
                chapters=withContext(Dispatchers.IO) { Library.chapters(series) }
                refresh()
            }
        }
    }
}
