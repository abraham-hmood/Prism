package com.prism.desktop.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import com.prism.launcher.PrismSettings
import com.prism.launcher.bookcraft.*
import kotlinx.coroutines.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.FileDialog
import java.io.File
import javax.imageio.ImageIO
import kotlin.concurrent.thread

internal fun importDesktopBook(file: File) = file.inputStream().use { input ->
    Library.importBook(file.name,input) { src ->
        Loader.loadPDF(src).use { doc ->
            doc.documentInformation.title?.takeIf { it.isNotBlank() }?.let { title = it }
            doc.documentInformation.author?.takeIf { it.isNotBlank() }?.let { author = it }
            val renderer = PDFRenderer(doc)
            repeat(doc.numberOfPages) { i ->
                val box = doc.getPage(i).cropBox
                val image = renderer.renderImage(i,1800f / maxOf(box.width,box.height))
                val page = next()
                check(ImageIO.write(image,"png",page))
                if (i == 0) page.copyTo(File(dir,"cover.png"))
                image.flush()
            }
        }
    }
}

@Composable
private fun BookLeaf(file: File?, title: String = "", thumbnail: Boolean = false, read: Boolean = false) {
    val c = LocalPrismColors.current
    val content by produceState<Any?>(null,file) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                when {
                    file == null -> title
                    file.extension == "txt" -> file.readText()
                    thumbnail && file.extension == "img" -> org.jetbrains.skia.Image.makeFromEncoded(file.readBytes()).use {
                        it.toComposeImageBitmap()
                    }
                    thumbnail -> ImageIO.read(file).let { src ->
                        val target = java.awt.image.BufferedImage(320,(320L*src.height/src.width).toInt().coerceIn(1,900),2)
                        target.createGraphics().apply { drawImage(src,0,0,320,target.height,null); dispose() }
                        target.toComposeImageBitmap()
                    }
                    else -> org.jetbrains.skia.Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap()
                }
            }.getOrElse { "Unable to read page" }
        }
    }
    Box(Modifier.fillMaxSize().background(if (thumbnail) c.surfaceRaised else c.background),Alignment.Center) {
        when (val item = content) {
            is ImageBitmap -> Image(item,title,Modifier.fillMaxSize(), colorFilter = if (read)
                ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null,
                alpha = if (read) .54f else 1f, contentScale=if (thumbnail) ContentScale.Crop else ContentScale.Fit)
            is String -> Text(item,Modifier.widthIn(max=760.dp).verticalScroll(rememberScrollState()).padding(if (thumbnail) 14.dp else 30.dp),
                color=c.onSurface,fontFamily=FontFamily.Serif,fontSize=if (thumbnail) 19.sp else 21.sp,
                lineHeight=if (thumbnail) 24.sp else 33.sp,textAlign=if (thumbnail) TextAlign.Center else TextAlign.Start)
        }
    }
}

@Composable
private fun BookReader(book: Book, close: () -> Unit) {
    var index by remember { mutableIntStateOf(1) }
    LaunchedEffect(index) {
        if (book.chapter && index == book.count) withContext(Dispatchers.IO) { book.markRead() }
    }
    var offset by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    val rtl = PrismSettings.getRtlLayout()
    val direction = if (rtl) -1 else 1
    val scope = rememberCoroutineScope()
    val colors = LocalPrismColors.current
    fun settle(delta: Int) {
        if (settling) return
        val target = (index + delta).coerceIn(1, book.count)
        val goal = (target - index).toFloat()
        if (goal == offset && goal == 0f) return
        settling = true
        scope.launch {
            val duration = 130 + (330 * kotlin.math.abs(goal - offset)).toInt()
            animate(offset, goal, animationSpec = tween(duration, easing = FastOutSlowInEasing)) { value, _ ->
                offset = value
            }
            index = target
            offset = 0f
            settling = false
        }
    }
    Window(onCloseRequest=close,title=book.title,state=rememberWindowState(placement=WindowPlacement.Fullscreen),
        onPreviewKeyEvent={ e ->
            if (e.type != KeyEventType.KeyDown) false else when (e.key) {
                Key.Escape -> { close(); true }
                Key.DirectionLeft -> { settle(-direction); true }
                Key.DirectionRight -> { settle(direction); true }
                else -> false
            }
        }) {
        Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape).background(colors.background)
            .pointerInput(direction,book) {
                detectHorizontalDragGestures(
                    onDragCancel = { settle(0) },
                    onDragEnd = { settle(when {
                        offset > 0.18f -> 1
                        offset < -0.18f -> -1
                        else -> 0
                    }) }
                ) { change, dx ->
                    change.consume()
                    if (!settling) offset = (offset - direction * dx / size.width).coerceIn(
                        if (index > 1) -1f else 0f, if (index < book.count) 1f else 0f
                    )
                }
            }.pointerInput(direction,book) {
                detectTapGestures { settle(if (it.x < size.width/2) -direction else direction) }
            }) {
            // Keep adjacent leaves decoded. Only the turning sheet moves over the next page.
            for (page in minOf(index+1,book.count) downTo maxOf(index-1,1)) key(page) {
                Box(Modifier.fillMaxSize().zIndex(if (page < index && offset >= 0f) -1f else 0f).curlPage({ index - page + offset },rtl,colors.background)) {
                    BookLeaf(book.page(page))
                }
            }
        }
    }
}

@Composable
private fun BookStudio(close: () -> Unit) {
    val c = LocalPrismColors.current
    val state by BookWriter.state.collectAsState()
    var prompt by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf(BookPlan()) }
    val choices = remember { BookWriter.choices() }
    var style by remember { mutableStateOf(choices.firstOrNull()) }
    var options by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(IntOffset.Zero) }
    var expanded by remember { mutableStateOf(false) }
    Window(onCloseRequest=close,title="BookCraft",state=rememberWindowState(width=940.dp,height=740.dp)) {
        LaunchedEffect(window) { window.minimumSize = java.awt.Dimension(500, 340) }
        BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(c.background).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(c.cardRadius)).background(c.card),Alignment.Center) {
                if (state.preview == null) Text("Your book preview",color=c.muted,fontFamily=FontFamily.Serif,fontSize=24.sp)
                else BookLeaf(state.preview)
            }
            if (state.status.isNotEmpty()) Text(state.status,color=c.onSurface)
            if (state.running) LinearProgressIndicator({ state.done.toFloat()/state.total },Modifier.fillMaxWidth(),color=c.accent)
            Row(verticalAlignment=Alignment.CenterVertically) {
                IconButton({ options=true },Modifier.onGloballyPositioned {
                    val p=it.positionInRoot()
                    anchor=IntOffset(p.x.toInt(),p.y.toInt())
                },enabled=!state.running) { Icon(Icons.Default.Settings,"Book settings",tint=c.onSurface) }
                OutlinedTextField(prompt,{ prompt=it },Modifier.weight(1f),enabled=!state.running,
                    placeholder={ Text("Describe your book") },maxLines=4)
                if (style != null) Box(Modifier.padding(start=8.dp)) {
                    OutlinedButton(
                        onClick = { expanded=true },
                        enabled = !state.running,
                        shape = RoundedCornerShape(c.fieldRadius),
                        border = BorderStroke(1.dp, if (expanded) c.accent else c.divider),
                        contentPadding = PaddingValues(horizontal=12.dp),
                        modifier = Modifier.width(150.dp).height(56.dp)
                    ) {
                        Text(style.orEmpty(),Modifier.weight(1f),color=c.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                        Icon(Icons.Default.ArrowDropDown,"Illustration style",tint=c.muted)
                    }
                    DropdownMenu(expanded,{ expanded=false },modifier=Modifier.width(174.dp).heightIn(max=456.dp).background(c.card)) {
                        choices.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option,color=if (style==option) c.accent else c.onSurface,maxLines=1) },
                                onClick = { style=option; expanded=false },
                                trailingIcon = { if (style==option) Icon(Icons.Default.Check,null,tint=c.accent) }
                            )
                        }
                    }
                }
                IconButton({
                    val input=prompt.trim()
                    val config=plan
                    val mode=style
                    thread(name="BookCraft") { BookWriter.generate(input,config,mode) {} }
                },enabled=(prompt.isNotBlank() || plan.title.isNotBlank()) && !state.running) { Icon(Icons.AutoMirrored.Filled.Send,"Generate",tint=c.accent) }
            }
        }
        if (options) BookOptions(anchor,plan,{ plan=it },{ options=false })
        }
    }
}

@Composable
private fun BoxWithConstraintsScope.BookOptions(
    anchor: IntOffset, plan: BookPlan, change: (BookPlan) -> Unit, close: () -> Unit
) {
    val c = LocalPrismColors.current
    val density = LocalDensity.current
    val limitW = constraints.maxWidth
    val limitH = constraints.maxHeight
    val minW = minOf(limitW,with(density) { 316.dp.roundToPx() })
    val minH = minOf(limitH,with(density) { 190.dp.roundToPx() })
    var width by remember { mutableStateOf(with(density) { 390.dp.roundToPx() }) }
    var height by remember { mutableStateOf(with(density) { 336.dp.roundToPx() }) }
    var left by remember { mutableStateOf(anchor.x) }
    var top by remember { mutableStateOf(anchor.y-height-6) }
    val w = width.coerceIn(minW,limitW)
    val h = height.coerceIn(minH,limitH)
    val x = left.coerceIn(0,limitW-w)
    val y = top.coerceIn(0,limitH-h)
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { close() } })
    Surface(Modifier.absoluteOffset { IntOffset(x,y) }
        .size(with(density) { w.toDp() },with(density) { h.toDp() }),
        color=c.card,shape=RoundedCornerShape(c.cardRadius),shadowElevation=10.dp,
        border=BorderStroke(1.dp,c.divider)) {
        Column(Modifier.padding(horizontal=16.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("⠿  Book settings",Modifier.weight(1f).pointerInput(limitW,limitH,w,h) {
                    detectDragGestures { event, delta ->
                        event.consume()
                        left=(left.coerceIn(0,limitW-w)+delta.x.toInt()).coerceIn(0,limitW-w)
                        top=(top.coerceIn(0,limitH-h)+delta.y.toInt()).coerceIn(0,limitH-h)
                    }
                }.padding(vertical=12.dp),color=c.onSurface)
                IconButton(close) { Icon(Icons.Default.Close,"Close",tint=c.muted) }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                OutlinedTextField(plan.title,{ change(plan.copy(title=it)) },Modifier.fillMaxWidth(),
                    label={ Text("Book title") },singleLine=true)
                @Composable fun counter(i: Int, modifier: Modifier) {
                    Column(modifier,horizontalAlignment=Alignment.CenterHorizontally) {
                        val name=BookPlan.fields[i]
                        Text(name,Modifier.padding(top=8.dp),color=c.muted,fontSize=14.sp)
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            IconButton({ change(plan.change(i,-1)) },enabled=plan.change(i,-1)!=plan) {
                                Icon(Icons.Default.Remove,"Decrease $name",tint=c.muted)
                            }
                            Text(plan.label(i),color=c.onSurface)
                            IconButton({ change(plan.change(i,1)) }) {
                                Icon(Icons.Default.Add,"Increase $name",tint=c.accent)
                            }
                        }
                    }
                }
                Row { counter(0,Modifier.weight(1f)); counter(1,Modifier.weight(1f)) }
                counter(2,Modifier.fillMaxWidth())
            }
            Text("◢",Modifier.align(Alignment.End).pointerInput(x,y,limitW,limitH) {
                detectDragGestures { event,delta ->
                    event.consume()
                    width=(width.coerceIn(minW,limitW-x)+delta.x.toInt()).coerceIn(minW,limitW-x)
                    height=(height.coerceIn(minH,limitH-y)+delta.y.toInt()).coerceIn(minH,limitH-y)
                }
            }.padding(6.dp),color=c.muted)
        }
    }
}

@Composable
fun BookCraftProgress() {
    val state by BookWriter.state.collectAsState()
    val c = LocalPrismColors.current
    if (state.running) Window(onCloseRequest={},title="BookCraft progress",undecorated=true,alwaysOnTop=true,focusable=false,
        state=rememberWindowState(position=WindowPosition.Aligned(Alignment.TopEnd),width=390.dp,height=80.dp)) {
        Column(Modifier.fillMaxSize().background(c.card).padding(14.dp)) {
            Text("BookCraft  ·  ${state.status}",color=c.onSurface,fontSize=13.sp)
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator({ state.done.toFloat()/state.total },Modifier.fillMaxWidth(),color=c.accent)
        }
    }
}

@Composable
fun BookCraftPage() {
    val c = LocalPrismColors.current
    val scope = rememberCoroutineScope()
    val rev by Library.revision.collectAsState()
    val books by produceState(emptyList<Book>(),rev) { value=withContext(Dispatchers.IO) { Library.books() } }
    var reading by remember { mutableStateOf<Book?>(null) }
    var series by remember { mutableStateOf<Book?>(null) }
    var importing by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    fun importFiles() {
        val picker = FileDialog(null as java.awt.Frame?,"Import books",FileDialog.LOAD)
        picker.isMultipleMode=true
        picker.file=Library.formats.joinToString(";") { "*.$it" }
        picker.isVisible=true
        val files=picker.files
        picker.dispose()
        if (files.isNotEmpty()) scope.launch {
            val errors=mutableListOf<String>()
            for (file in files) {
                message="Importing ${file.name}…"
                withContext(Dispatchers.IO) { runCatching { importDesktopBook(file) }.onFailure { errors.add("${file.name}: ${it.message}") } }
            }
            message=errors.joinToString("\n")
        }
    }
    var available by remember { mutableStateOf(BookWriter.available()) }
    LaunchedEffect(Unit) { while (true) { delay(1500); available=BookWriter.available() } }
    series?.let { book ->
        ChapterBrowser(book, rev, { series = null }, { reading = it })
    }
    reading?.let { BookReader(it) { reading=null } }
    if (creating) BookStudio { creating=false }
    Box(Modifier.fillMaxSize().background(c.background).padding(24.dp)) {
        Column {
            Text("BookCraft",fontSize=26.sp,fontWeight=FontWeight.SemiBold,color=c.onSurface)
            Text(message.ifEmpty { if (books.isEmpty()) "Upload a book to start your library." else if (books.size == 1) "1 book" else "${books.size} books" },
                color=c.muted,modifier=Modifier.padding(vertical=10.dp))
            LazyVerticalGrid(GridCells.Adaptive(152.dp),horizontalArrangement=Arrangement.spacedBy(20.dp),
                verticalArrangement=Arrangement.spacedBy(22.dp),contentPadding=PaddingValues(bottom=144.dp)) {
                items(books,key={ it.dir.name }) { book ->
                    Column(Modifier.clickable { if (book.series) series=book else reading=book }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(0.69f).clip(RoundedCornerShape(8.dp))) {
                            BookLeaf(book.cover,book.title,true)
                        }
                        Text(book.title,color=c.onSurface,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.padding(top=9.dp))
                        Text(book.author,color=c.muted,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(Modifier.align(if (PrismSettings.getRtlLayout()) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.BottomRight),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Box {
                FloatingActionButton({ importing=true },Modifier.size(if (available) 48.dp else 72.dp),shape=CircleShape,
                    containerColor=if (available) Color(0xFF626977) else Color(0xFF1976ED)) {
                    Icon(Icons.Default.Upload,"Upload",Modifier.size(if (available) 24.dp else 34.dp),tint=Color.White)
                }
                if (importing) {
                    val left = PrismSettings.getRtlLayout()
                    val gap = with(LocalDensity.current) { 10.dp.roundToPx() }
                    val position = remember(left, gap) {
                        object : PopupPositionProvider {
                            override fun calculatePosition(
                                anchorBounds: IntRect, windowSize: IntSize,
                                layoutDirection: LayoutDirection, popupContentSize: IntSize
                            ): IntOffset {
                                val x = if (left) anchorBounds.left else anchorBounds.right - popupContentSize.width
                                return IntOffset(
                                    x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
                                    (anchorBounds.top - gap - popupContentSize.height).coerceAtLeast(0)
                                )
                            }
                        }
                    }
                    Popup(position, onDismissRequest = { importing=false },
                        properties = PopupProperties(focusable = true)) {
                        Surface(shape=RoundedCornerShape(16.dp),color=c.surfaceRaised,
                            modifier=Modifier.width(260.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = {
                                    importing=false
                                    scope.launch {
                                        message="Selecting folder…"
                                        message=try {
                                            withContext(Dispatchers.IO) {
                                                val folder = selectCbzFolder() ?: return@withContext ""
                                                val sources = folder.walkTopDown()
                                                    .onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
                                                    .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) &&
                                                        (it.extension.equals("cbz",true) || it.nameWithoutExtension.equals("cover",true)) }
                                                    .map { file -> CbzSource(file.relativeTo(folder).invariantSeparatorsPath) { file.inputStream() } }
                                                    .toList()
                                                val result = Library.importCbzFolder(folder.name, sources)
                                                if (result.skipped.isEmpty()) "" else "Skipped ${result.skipped.size} unreadable chapters."
                                            }
                                        } catch (e: Exception) { e.message ?: "Folder import failed" }
                                    }
                                }, modifier=Modifier.fillMaxWidth()) { Text("Import CBZ books") }
                                Button(onClick = {
                                    importing=false
                                    importFiles()
                                }, modifier=Modifier.fillMaxWidth()) { Text("Import single file books") }
                            }
                        }
                    }
                }
            }
            if (available) FloatingActionButton({ creating=true },Modifier.size(72.dp),shape=CircleShape,containerColor=Color(0xFF1976ED)) {
                Icon(Icons.Default.Add,"Create book",Modifier.size(36.dp),tint=Color.White)
            }
        }
    }
}

private fun selectCbzFolder(): File? {
    val os = System.getProperty("os.name").lowercase()
    if (os.startsWith("windows")) return WindowsBookFolder.choose()
    val args = when {
        os.startsWith("mac") -> listOf("osascript", "-e", "POSIX path of (choose folder)")
        else -> listOf("zenity", "--file-selection", "--directory", "--title=Choose a CBZ book folder")
    }
    val process = try { ProcessBuilder(args).start() } catch (_: java.io.IOException) {
        var choice: File? = null
        javax.swing.SwingUtilities.invokeAndWait {
            val dialog = javax.swing.JFileChooser().apply { fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY }
            if (dialog.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) choice = dialog.selectedFile
        }
        return choice
    }
    val path = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trimEnd('\r','\n')
    return if (process.waitFor() == 0 && path.isNotBlank()) File(path) else null
}

@Composable
private fun ChapterBrowser(series: Book, revision: Long, close: () -> Unit, open: (Book) -> Unit) {
    val colors = LocalPrismColors.current
    var query by remember { mutableStateOf("") }
    var hide by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val chapters by produceState<List<Book>?>(null,series,revision) {
        value = withContext(Dispatchers.IO) { Library.chapters(series) }
    }
    Window(onCloseRequest=close, title=series.title,
        onPreviewKeyEvent={ if (it.type == KeyEventType.KeyDown && it.key == Key.Escape && !menu) {
            close(); true
        } else false }) {
        Column(Modifier.fillMaxSize().background(colors.background).padding(20.dp)) {
            Text(series.title, color=colors.onSurface, fontSize=23.sp, fontWeight=FontWeight.Bold)
            Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically) {
                OutlinedTextField(query,{ query=it }, Modifier.weight(1f),singleLine=true,
                    placeholder={ Text("Search chapters") })
                Box {
                    IconButton({ menu=true }) { Icon(Icons.Default.FilterList,"Filter chapters",tint=colors.onSurface) }
                    DropdownMenu(menu,{ menu=false }) {
                        DropdownMenuItem(text={ Text("Hide read chapters") },leadingIcon={ Checkbox(hide,null) },
                            onClick={ hide=!hide; menu=false })
                    }
                }
            }
            val visible = chapters?.filter { (!hide || !it.read) && it.title.contains(query.trim(),true) }
            if (visible.isNullOrEmpty()) Text(if (visible==null) "Loading…" else "No matching chapters",color=colors.muted)
            else LazyVerticalGrid(GridCells.Adaptive(150.dp),horizontalArrangement=Arrangement.spacedBy(16.dp),
                verticalArrangement=Arrangement.spacedBy(20.dp)) {
                items(visible,key={ it.dir.name }) { chapter ->
                    Column(Modifier.clickable { open(chapter) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(.69f).clip(RoundedCornerShape(8.dp))) {
                            BookLeaf(chapter.cover,chapter.title,true,chapter.read)
                        }
                        Text(chapter.title, color=colors.onSurface,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=8.dp))
                    }
                }
            }
        }
    }
}
