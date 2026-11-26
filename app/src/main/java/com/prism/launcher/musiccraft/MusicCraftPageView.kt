package com.prism.launcher.musiccraft

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.prism.launcher.music.LyricsRequest
import com.prism.launcher.music.MusicLibrary
import com.prism.launcher.music.MusicModels
import com.prism.launcher.music.MusicPlayer
import com.prism.launcher.music.MusicStudio
import com.prism.launcher.music.Song
import com.prism.launcher.music.Vocals
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs
import com.prism.launcher.theme.PrismThemes

/**
 * MusicCraft: songs made by the active music model.
 *
 * Three layouts: the library (every song and the + button), the player a song opens into, and the
 * composer the + opens -- a live player above, and at the bottom the prompt with the music button
 * and the lyrics button. A song can be heard while it is being made: the player follows the file as
 * each part of it is composed. Under xOS all three are Apple Music's: the Library grid and its
 * mini-player, the Now Playing sheet over the artwork's colour, and the lyrics in large type, each
 * line lighting up as it is sung.
 */
class MusicCraftPageView(context: Context) : FrameLayout(context), com.prism.launcher.offload.BusyPage {

    private val palette = PrismThemes.modeFor(IosUi.isDark(context)).palette
    private val xos = PrismThemes.active().id == "xos"
    /** Apple Music's red under xOS (as Podcasts takes Apple's purple); the theme's accent otherwise. */
    private val accent = if (xos) Color.rgb(250, 35, 59) else palette.accent.toInt()
    private val onAccent = if (xos) Color.WHITE else palette.onAccent.toInt()
    private val handler = Handler(Looper.getMainLooper())
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(palette.background.toInt()) }
    private val fab = TextView(context).apply {
        text = "+"
        textSize = 30f
        gravity = Gravity.CENTER
        setTextColor(onAccent)
        background = rounded(accent, 999)
        elevation = dp(6).toFloat()
        contentDescription = "Make a new song"
    }
    private var mini: View? = null

    private enum class Screen { LIBRARY, PLAYER, COMPOSER }
    private var screen = Screen.LIBRARY
    private var songId: String? = null
    private var seconds = 60
    private var userSeeking = false
    private var showLyrics = false

    private var playButton: TextView? = null
    private var seekBar: SeekBar? = null
    private var elapsed: TextView? = null
    private var remaining: TextView? = null
    private var stage: TextView? = null
    private var progress: ProgressBar? = null
    private var titleLabel: TextView? = null
    private var metaLabel: TextView? = null
    private var promptField: EditText? = null
    private var sendButton: TextView? = null
    private var lyricsBox: LinearLayout? = null
    private var lyricsScroll: ScrollView? = null
    private var coverView: TextView? = null
    private var autoPlayed: String? = null

    private val playerListener: (MusicPlayer.State) -> Unit = { handler.post { renderPlayer() } }
    private val studioListener: () -> Unit = { handler.post { onStudio() } }
    private val libraryListener: () -> Unit = { handler.post { if (screen == Screen.LIBRARY) showLibrary() } }

    init {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(fab, LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(20), dp(if (xos) 96 else 24)) })
        fab.setOnClickListener { showComposer() }
        showLibrary()
    }

    fun onBack(): Boolean {
        if (screen == Screen.LIBRARY) return false
        showLibrary()
        return true
    }

    override fun hasBackgroundWork(): Boolean = screen != Screen.LIBRARY || MusicStudio.active() != null || MusicPlayer.state.playing

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MusicPlayer.addListener(playerListener)
        MusicStudio.addListener(studioListener)
        MusicLibrary.addListener(libraryListener)
        if (screen == Screen.LIBRARY) showLibrary()
    }

    override fun onDetachedFromWindow() {
        MusicPlayer.removeListener(playerListener)
        MusicStudio.removeListener(studioListener)
        MusicLibrary.removeListener(libraryListener)
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    // ── Library ────────────────────────────────────────────────────────────

    private fun showLibrary() {
        screen = Screen.LIBRARY
        content.removeAllViews()
        content.setBackgroundColor(palette.background.toInt())
        fab.visibility = View.VISIBLE
        mini?.let { removeView(it) }; mini = null
        val songs = MusicLibrary.all()
        val reason = MusicModels.unavailableReason()
        content.addView(TextView(context).apply {
            text = if (xos) "Library" else "MusicCraft"
            textSize = if (xos) 34f else 26f
            setTextColor(palette.text.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(18), dp(if (xos) 34 else 28), dp(18), dp(4))
        })
        content.addView(TextView(context).apply {
            text = reason ?: if (xos) "Made with ${MusicModels.activeName()}" else "${songs.size} song${if (songs.size == 1) "" else "s"} · composing with ${MusicModels.activeName()}"
            textSize = 12f
            setTextColor(if (reason == null) palette.muted.toInt() else palette.destructive.toInt())
            setPadding(dp(18), 0, dp(18), dp(10))
        })
        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(if (xos) 14 else 12), 0, dp(if (xos) 14 else 12), dp(170)) }
        scroll.addView(list)
        if (songs.isEmpty()) list.addView(TextView(context).apply {
            text = "No songs yet\n\nPress + and describe the music you want."
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(palette.text.toInt())
            setPadding(dp(30), dp(60), dp(30), dp(30))
        })
        if (xos && songs.isNotEmpty()) {
            list.addView(TextView(context).apply {
                text = "Recently Added"
                textSize = 22f
                setTextColor(palette.text.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(4), dp(6), 0, dp(10))
            })
            // Apple Music's album grid: two across, square artwork, the title and the maker under it.
            songs.chunked(2).forEach { pair ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEach { song -> row.addView(albumTile(song), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), 0, dp(4), dp(16)) }) }
                if (pair.size == 1) row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                list.addView(row)
            }
        } else songs.forEach { list.addView(songRow(it)) }
        content.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (xos) showMiniPlayer()
    }

    private fun albumTile(song: Song): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val art = cover(song.title, 46f, 10f)
        addView(SquareFrame(context).apply { addView(art, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val job = MusicStudio.job(song.id)
        addView(TextView(context).apply {
            text = song.title; textSize = 13f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.text.toInt()); setPadding(0, dp(6), 0, 0)
        })
        addView(TextView(context).apply {
            text = if (job != null && !job.finished) "Composing… ${(job.progress * 100).toInt()}%" else song.model
            textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.muted.toInt())
        })
        setOnClickListener { showPlayer(song.id, play = true) }
        setOnLongClickListener { songMenu(song); true }
    }

    /** Apple Music's mini-player along the bottom of the library: what is playing, and play/pause. */
    private fun showMiniPlayer() {
        val s = MusicPlayer.state
        val song = s.songId?.let { MusicLibrary.find(it) } ?: return
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.raised.toInt(), 14)
            elevation = dp(8).toFloat()
            setPadding(dp(8), dp(8), dp(14), dp(8))
            setOnClickListener { showPlayer(song.id, play = false) }
        }
        bar.addView(cover(song.title, 16f, 6f), LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(TextView(context).apply {
            text = song.title; textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.text.toInt()); setPadding(dp(12), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(context).apply {
            text = if (s.playing || s.buffering) "❚❚" else "▶"; textSize = 20f
            setTextColor(palette.text.toInt()); setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { MusicPlayer.play(song.id); handler.postDelayed({ if (screen == Screen.LIBRARY) showLibrary() }, 120) }
        })
        bar.addView(TextView(context).apply {
            text = "⏭"; textSize = 20f
            setTextColor(palette.text.toInt()); setPadding(dp(10), 0, 0, 0)
            setOnClickListener { next(1); handler.postDelayed({ if (screen == Screen.LIBRARY) showLibrary() }, 120) }
        })
        mini = bar
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(10), 0, dp(10), dp(14)) })
    }

    private fun songRow(song: Song): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(palette.card.toInt(), 16)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
        card.addView(cover(song.title, 22f, 12f), LinearLayout.LayoutParams(dp(56), dp(56)))
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        column.addView(TextView(context).apply {
            text = song.title
            textSize = 15f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.text.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        val job = MusicStudio.job(song.id)
        column.addView(TextView(context).apply {
            text = when {
                job != null && !job.finished -> "Composing… ${(job.progress * 100).toInt()}% · ${song.model}"
                else -> "${clock(song.durationMs)} · ${song.model}${if (song.lyrics.isNotBlank()) " · with vocals" else ""} · ${song.prompt}"
            }
            textSize = 12f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(palette.muted.toInt()); setPadding(0, dp(2), 0, 0)
        })
        card.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(TextView(context).apply {
            text = if (MusicPlayer.state.songId == song.id && MusicPlayer.state.playing) "❚❚" else "▶"
            textSize = 15f; gravity = Gravity.CENTER
            setTextColor(accent); background = rounded(palette.raised.toInt(), 999)
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        card.setOnClickListener { showPlayer(song.id, play = true) }
        card.setOnLongClickListener { songMenu(song); true }
        return card
    }

    private fun songMenu(song: Song) {
        PrismDialogs.Builder(context)
            .setTitle(song.title)
            .setItems(arrayOf("Rename", "Make another like this", "Delete")) { _, which ->
                when (which) {
                    0 -> rename(song)
                    1 -> { seconds = song.seconds; showComposer(keepPrompt = song.prompt) }
                    2 -> PrismDialogs.Builder(context).setTitle("Delete song").setMessage("Remove \"${song.title}\"?")
                        .setPositiveButton("Delete") { _, _ -> MusicLibrary.delete(song.id); showLibrary() }
                        .setNegativeButton("Keep", null).show()
                }
            }
            .show()
    }

    private fun rename(song: Song) {
        val field = EditText(context).apply { setText(song.title); setSelection(text.length); setTextColor(IosUi.label(context)) }
        val box = FrameLayout(context).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(field) }
        PrismDialogs.Builder(context).setTitle("Rename").setView(box)
            .setPositiveButton("Save") { _, _ -> MusicLibrary.rename(song.id, field.text.toString()); if (screen == Screen.LIBRARY) showLibrary() else renderSong() }
            .setNegativeButton("Cancel", null).show()
    }

    /** The next (or previous) song in the library, as Apple Music's track buttons do. */
    private fun next(step: Int) {
        val songs = MusicLibrary.all()
        if (songs.isEmpty()) return
        val current = songs.indexOfFirst { it.id == (MusicPlayer.state.songId ?: songId) }
        val target = songs[((current + step) % songs.size + songs.size) % songs.size]
        MusicPlayer.stop()
        songId = target.id
        MusicPlayer.play(target.id)
        if (screen == Screen.PLAYER) showPlayer(target.id, play = false)
    }

    // ── Player ─────────────────────────────────────────────────────────────

    private fun showPlayer(id: String, play: Boolean) {
        screen = Screen.PLAYER
        songId = id
        fab.visibility = View.GONE
        mini?.let { removeView(it) }; mini = null
        content.removeAllViews()
        val song = MusicLibrary.find(id)
        if (xos) {
            // Now Playing sits on a wash of the artwork's own colour.
            content.background = coverWash(song?.title ?: "MusicCraft")
        } else content.setBackgroundColor(palette.background.toInt())
        val scroll = ScrollView(context)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(28)) }
        scroll.addView(column)
        content.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (xos) column.addView(grabber()) else column.addView(topBar("Now playing"))
        buildDeck(column)
        if (!xos) column.addView(TextView(context).apply {
            text = song?.let { "Prompt\n" + it.prompt } ?: ""
            textSize = 13f
            setTextColor(palette.muted.toInt())
            background = rounded(palette.card.toInt(), 14)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(18), dp(18), dp(18), 0) })
        renderSong()
        if (play && !(MusicPlayer.state.songId == id && (MusicPlayer.state.playing || MusicPlayer.state.buffering))) MusicPlayer.play(id)
        renderPlayer()
    }

    // ── Composer ───────────────────────────────────────────────────────────

    private fun showComposer(keepPrompt: String? = null) {
        screen = Screen.COMPOSER
        fab.visibility = View.GONE
        mini?.let { removeView(it) }; mini = null
        content.removeAllViews()
        content.setBackgroundColor(palette.background.toInt())
        songId = MusicStudio.active()?.songId
        val scroll = ScrollView(context)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(12)) }
        scroll.addView(column)
        content.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (xos) {
            column.addView(grabber())
            column.addView(TextView(context).apply {
                text = "New Song"; textSize = 17f; gravity = Gravity.CENTER
                setTextColor(palette.text.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
        } else column.addView(topBar("New song"))
        buildDeck(column)

        // Length: iOS's segmented control under xOS, chips otherwise.
        val lengths = listOf(30, 60, 120, 180, 300)
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            if (xos) { background = rounded(palette.raised.toInt(), 9); setPadding(dp(2), dp(2), dp(2), dp(2)) }
            else setPadding(dp(18), dp(14), dp(18), 0)
        }
        fun paintChips() {
            for (i in 0 until chips.childCount) (chips.getChildAt(i) as TextView).let { chip ->
                val on = lengths[i] == seconds
                if (xos) {
                    chip.setTextColor(palette.text.toInt())
                    chip.background = if (on) rounded(palette.card.toInt(), 7) else null
                    chip.elevation = if (on) dp(2).toFloat() else 0f
                } else {
                    chip.setTextColor(if (on) onAccent else palette.text.toInt())
                    chip.background = rounded(if (on) accent else palette.raised.toInt(), 999)
                }
            }
        }
        lengths.forEach { s ->
            chips.addView(TextView(context).apply {
                text = if (s < 60) "${s}s" else "${s / 60} min"
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setOnClickListener { seconds = s; paintChips() }
            }, if (xos) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        paintChips()
        if (xos) column.addView(chips, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(18), dp(16), dp(18), 0) })
        else column.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) })
        column.addView(TextView(context).apply {
            text = MusicModels.unavailableReason() ?: "Composing with ${MusicModels.activeName()}. Describe the genre, instruments, mood and tempo — " +
                "\"warm lo-fi hip hop with soft piano and vinyl crackle, 80 BPM\". You can listen while it is being made. " +
                "The lyrics button adds a sung vocal."
            textSize = 12f
            setTextColor(if (MusicModels.unavailableReason() == null) palette.muted.toInt() else palette.destructive.toInt())
            setPadding(dp(18), dp(12), dp(18), 0)
        })

        // The prompt, at the bottom, with the music button and the lyrics button beside it.
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(14))
            setBackgroundColor(palette.background.toInt())
        }
        promptField = EditText(context).apply {
            hint = "Describe a song…"
            setText(keepPrompt.orEmpty())
            textSize = 15f
            setTextColor(palette.text.toInt())
            setHintTextColor(palette.muted.toInt())
            background = rounded(if (xos) palette.raised.toInt() else palette.card.toInt(), 22)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            maxLines = 4
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
        bar.addView(promptField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sendButton = roundButton("♫", "Make this song") { compose(null) }
        bar.addView(sendButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(10) })
        bar.addView(roundButton("❝", "Lyrics") { lyricsDialog() }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) })
        content.addView(bar)
        renderSong()
        renderPlayer()
    }

    private fun roundButton(glyph: String, label: String, onClick: () -> Unit) = TextView(context).apply {
        text = glyph
        textSize = 21f
        gravity = Gravity.CENTER
        setTextColor(onAccent)
        background = rounded(accent, 999)
        contentDescription = label
        setOnClickListener { onClick() }
    }

    /**
     * The lyrics dialog: the singer's sex, a cloned voice to sing in (which decides the sex), and what
     * the lyrics should say -- written by the active text model, or sung as typed when there is none.
     */
    private fun lyricsDialog() {
        if (MusicStudio.active() != null) { Toast.makeText(context, "A song is already being made.", Toast.LENGTH_SHORT).show(); return }
        MusicModels.unavailableReason()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); return }
        val writes = Vocals.canWriteLyrics()
        val clones = Vocals.clonedSingers()
        val form = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
        fun label(text: String) = TextView(context).apply { this.text = text; textSize = 12f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(2), dp(10), 0, dp(4)) }
        form.addView(label("Singer"))
        val female = RadioButton(context).apply { text = "Female"; id = View.generateViewId(); isChecked = true; setTextColor(IosUi.label(context)); buttonTintList = android.content.res.ColorStateList.valueOf(accent) }
        val male = RadioButton(context).apply { text = "Male"; id = View.generateViewId(); setTextColor(IosUi.label(context)); buttonTintList = android.content.res.ColorStateList.valueOf(accent) }
        val sex = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(female); addView(male, RadioGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(24) })
        }
        form.addView(sex)
        var cloneId: String? = null
        if (clones.isNotEmpty()) {
            form.addView(label("Voice"))
            val names = listOf("Don't use cloned voices") + clones.map { it.name }
            form.addView(com.prism.launcher.PrismSpinner(context).apply {
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, names)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        val clone = clones.getOrNull(position - 1)
                        cloneId = clone?.id
                        // A cloned voice is its own singer: the sex follows it and cannot be chosen.
                        if (clone != null) { (if (clone.female != false) female else male).isChecked = true }
                        female.isEnabled = clone == null; male.isEnabled = clone == null
                        sex.alpha = if (clone == null) 1f else 0.45f
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            })
        }
        form.addView(label(if (writes) "What should the song say?" else "The lyrics"))
        val words = EditText(context).apply {
            hint = if (writes) "A summer night drive with someone you just met…" else "One sung line per line"
            minLines = 3; gravity = Gravity.TOP or Gravity.START
            textSize = 15f
            setTextColor(IosUi.label(context)); setHintTextColor(IosUi.tertiaryLabel(context))
            backgroundTintList = android.content.res.ColorStateList.valueOf(accent)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        form.addView(words)
        form.addView(TextView(context).apply {
            text = if (writes) "Your text model writes the lyrics from this; your speech model sings them over the music."
            else "No text model is active, so these words are sung as written."
            textSize = 11f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(2), dp(6), 0, dp(4))
        })
        val dialog = PrismDialogs.Builder(context)
            .setTitle("Lyrics")
            .setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton("Done", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val said = words.text.toString().trim()
                if (said.isEmpty()) { words.error = if (writes) "Describe the lyrics" else "Write the lyrics"; return@setOnClickListener }
                dialog.dismiss()
                compose(LyricsRequest(said, female.isChecked, cloneId))
            }
        }
        dialog.show()
    }

    private fun compose(lyrics: LyricsRequest?) {
        val active = MusicStudio.active()
        if (active != null) {
            MusicStudio.cancel(active.songId)
            Toast.makeText(context, "Stopping…", Toast.LENGTH_SHORT).show()
            return
        }
        var prompt = promptField?.text?.toString()?.trim().orEmpty()
        if (prompt.isEmpty() && lyrics != null) prompt = "Pop song with a strong groove for a sung vocal"
        if (prompt.isEmpty()) { promptField?.error = "Describe the music"; return }
        MusicModels.unavailableReason()?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); return }
        MusicPlayer.stop()
        val song = MusicStudio.create(prompt, seconds, lyrics = lyrics)
        songId = song.id
        autoPlayed = null
        hideKeyboard()
        renderSong()
        renderPlayer()
    }

    // ── The deck: artwork, title, scrubber, transport, lyrics, progress ────

    private fun grabber() = FrameLayout(context).apply {
        setPadding(0, dp(10), 0, dp(14))
        addView(View(context).apply { background = rounded(palette.muted.toInt(), 3); alpha = 0.6f; setOnClickListener { showLibrary() } },
            LayoutParams(dp(38), dp(5), Gravity.CENTER_HORIZONTAL))
        setOnClickListener { showLibrary() }
    }

    private fun topBar(title: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(24), dp(16), dp(4))
        addView(TextView(context).apply {
            text = "⌄"; textSize = 30f
            setTextColor(palette.text.toInt()); setPadding(dp(6), 0, dp(14), dp(6))
            setOnClickListener { showLibrary() }
        })
        addView(TextView(context).apply {
            text = title; textSize = 18f
            setTextColor(palette.text.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun buildDeck(column: LinearLayout) {
        val song = songId?.let { MusicLibrary.find(it) }
        val size = if (xos) 300 else 220
        coverView = cover(song?.title ?: "♫", if (xos) 60f else 46f, if (xos) 12f else 26f).apply { if (xos) elevation = dp(18).toFloat() }
        column.addView(coverView, LinearLayout.LayoutParams(dp(size), dp(size)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(if (xos) 8 else 18) })
        lyricsScroll = ScrollView(context).apply { visibility = View.GONE; isVerticalScrollBarEnabled = false }
        lyricsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(26), dp(6), dp(26), dp(6)) }
        lyricsScroll!!.addView(lyricsBox)
        column.addView(lyricsScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(size)))
        // Title and maker: centred, or Apple's left-aligned pair with the ••• menu.
        val titleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(if (xos) 28 else 24), dp(18), dp(if (xos) 22 else 24), dp(2)) }
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleLabel = TextView(context).apply {
            textSize = 20f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = if (xos) Gravity.START else Gravity.CENTER
            setTextColor(palette.text.toInt()); setTypeface(typeface, android.graphics.Typeface.BOLD)
            setOnClickListener { songId?.let { MusicLibrary.find(it) }?.let { rename(it) } }
        }
        metaLabel = TextView(context).apply {
            textSize = if (xos) 18f else 13f; gravity = if (xos) Gravity.START else Gravity.CENTER
            setTextColor(if (xos) palette.muted.toInt() else palette.muted.toInt())
        }
        titles.addView(titleLabel); titles.addView(metaLabel)
        titleRow.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (xos) titleRow.addView(TextView(context).apply {
            text = "•••"; textSize = 15f
            setTextColor(palette.text.toInt()); background = rounded(palette.raised.toInt(), 999)
            gravity = Gravity.CENTER; setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { songId?.let { MusicLibrary.find(it) }?.let { songMenu(it) } }
        })
        column.addView(titleRow)
        val seekRow = LinearLayout(context).apply { orientation = if (xos) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(24), dp(if (xos) 14 else 0), dp(24), 0) }
        elapsed = TextView(context).apply { text = "0:00"; textSize = 11f; setTextColor(palette.muted.toInt()) }
        remaining = TextView(context).apply { text = "-0:00"; textSize = 11f; setTextColor(palette.muted.toInt()) }
        seekBar = SeekBar(context).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(if (xos) palette.text.toInt() else accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(if (xos) palette.text.toInt() else accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.divider.toInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(sb: SeekBar?) { userSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    userSeeking = false
                    val id = songId ?: return
                    val total = MusicPlayer.state.takeIf { it.songId == id }?.durationMs ?: MusicLibrary.find(id)?.durationMs ?: 0
                    if (MusicPlayer.state.songId != id) MusicPlayer.play(id)
                    MusicPlayer.seekTo(total * (sb?.progress ?: 0) / 1000)
                }
            })
        }
        if (xos) {
            // Apple's thin scrubber with the times under its two ends.
            seekRow.addView(seekBar)
            seekRow.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), 0, dp(14), 0)
                addView(elapsed, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(remaining)
            })
        } else {
            seekRow.addView(elapsed)
            seekRow.addView(seekBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(8), 0, dp(8), 0) })
            seekRow.addView(remaining)
        }
        column.addView(seekRow)
        val transport = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(4)) }
        if (xos) {
            fun glyph(t: String, size: Float, onClick: () -> Unit) = TextView(context).apply {
                text = t; textSize = size; gravity = Gravity.CENTER; setTextColor(palette.text.toInt()); setOnClickListener { onClick() }
            }
            transport.addView(glyph("⏮", 30f) { next(-1) }, LinearLayout.LayoutParams(dp(72), dp(72)))
            playButton = glyph("▶", 42f) { songId?.let { MusicPlayer.play(it) } ?: Toast.makeText(context, "Make a song first", Toast.LENGTH_SHORT).show() }
            transport.addView(playButton, LinearLayout.LayoutParams(dp(92), dp(80)).apply { setMargins(dp(18), 0, dp(18), 0) })
            transport.addView(glyph("⏭", 30f) { next(1) }, LinearLayout.LayoutParams(dp(72), dp(72)))
        } else {
            transport.addView(pill("↺ 15").apply { setOnClickListener { skip(-15_000) } })
            playButton = TextView(context).apply {
                text = "▶"; textSize = 22f; gravity = Gravity.CENTER
                setTextColor(onAccent); background = rounded(accent, 999)
                setOnClickListener { songId?.let { MusicPlayer.play(it) } ?: Toast.makeText(context, "Make a song first", Toast.LENGTH_SHORT).show() }
            }
            transport.addView(playButton, LinearLayout.LayoutParams(dp(64), dp(64)).apply { setMargins(dp(24), 0, dp(24), 0) })
            transport.addView(pill("30 ↻").apply { setOnClickListener { skip(30_000) } })
        }
        column.addView(transport)
        // The lyrics toggle (Apple's speech-bubble button under xOS).
        column.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            addView(TextView(context).apply {
                text = "❝  Lyrics"; textSize = 14f; gravity = Gravity.CENTER
                setTextColor(palette.text.toInt()); background = rounded(palette.raised.toInt(), 999)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setOnClickListener {
                    val song = songId?.let { MusicLibrary.find(it) }
                    if (song?.lyrics.isNullOrBlank()) Toast.makeText(context, "This song has no vocal. The lyrics button on a new song adds one.", Toast.LENGTH_LONG).show()
                    else { showLyrics = !showLyrics; renderSong() }
                }
            })
        })
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(palette.divider.toInt())
        }
        column.addView(progress, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(4)).apply { setMargins(dp(24), dp(14), dp(24), 0) })
        stage = TextView(context).apply { textSize = 12f; gravity = Gravity.CENTER; setTextColor(palette.muted.toInt()); setPadding(dp(24), dp(6), dp(24), 0) }
        column.addView(stage)
    }

    private fun skip(ms: Long) {
        val s = MusicPlayer.state
        if (s.songId != songId) return
        MusicPlayer.seekTo((s.positionMs + ms).coerceIn(0, maxOf(0, s.durationMs - 500)))
    }

    /** The song's lyric lines with their start times (LRC: "[m:ss.xx] words"). */
    private fun lyricLines(song: Song?): List<Pair<Long, String>> = song?.lyrics.orEmpty().lines().mapNotNull { line ->
        val m = Regex("^\\[(\\d+):(\\d+(?:\\.\\d+)?)]\\s*(.*)$").find(line) ?: return@mapNotNull line.takeIf { it.isNotBlank() }?.let { 0L to it }
        ((m.groupValues[1].toLong() * 60_000) + (m.groupValues[2].toDouble() * 1000).toLong()) to m.groupValues[3]
    }

    private fun renderSong() {
        val song = songId?.let { MusicLibrary.find(it) }
        titleLabel?.text = song?.title ?: if (screen == Screen.COMPOSER) "Your next song" else "Untitled"
        metaLabel?.text = song?.let { if (xos) it.model else "${it.model} · ${if (it.durationMs > 0) clock(it.durationMs) else "${it.seconds / 60}:${"%02d".format(it.seconds % 60)} planned"}" }
            ?: "Describe it below, then press ♫"
        coverView?.let { c ->
            c.text = (song?.title ?: "♫").take(2).uppercase()
            c.background = coverDrawable(song?.title ?: "MusicCraft", if (xos) 12f else 26f)
        }
        val lines = lyricLines(song)
        val showing = showLyrics && lines.isNotEmpty()
        coverView?.visibility = if (showing) View.GONE else View.VISIBLE
        lyricsScroll?.visibility = if (showing) View.VISIBLE else View.GONE
        lyricsBox?.removeAllViews()
        if (showing) lines.forEach { (_, words) ->
            lyricsBox?.addView(TextView(context).apply {
                text = words; textSize = if (xos) 26f else 20f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(palette.text.toInt()); alpha = 0.35f
                setPadding(0, dp(8), 0, dp(8))
            })
        }
    }

    private fun onStudio() {
        if (screen == Screen.LIBRARY) { showLibrary(); return }
        val id = songId
        val job = id?.let { MusicStudio.job(it) }
        // LISTEN AS IT IS MADE: the first composed part starts the song playing.
        if (id != null && job != null && !job.finished && autoPlayed != id && (MusicStudio.writtenFrames(id) ?: 0) > 0) {
            autoPlayed = id
            if (MusicPlayer.state.songId != id) MusicPlayer.play(id)
        }
        if (job?.finished == true && job.error != null && job.error != "Stopped.") Toast.makeText(context, job.error, Toast.LENGTH_LONG).show()
        renderSong()
        renderPlayer()
    }

    private fun renderPlayer() {
        if (screen == Screen.LIBRARY) { if (xos) { mini?.let { removeView(it) }; mini = null; showMiniPlayer() }; return }
        val id = songId
        val s = MusicPlayer.state
        val mine = s.songId != null && s.songId == id
        playButton?.text = if (mine && (s.playing || s.buffering)) (if (xos) "⏸" else "❚❚") else "▶"
        val song = id?.let { MusicLibrary.find(it) }
        val job = id?.let { MusicStudio.job(it) }
        val making = job != null && !job.finished
        val total = when {
            mine && s.durationMs > 0 -> s.durationMs
            song != null && song.durationMs > 0 -> song.durationMs
            else -> 0L
        }
        val position = if (mine) s.positionMs else 0
        if (!userSeeking) seekBar?.progress = if (total > 0) (position * 1000 / total).toInt() else 0
        elapsed?.text = clock(position)
        remaining?.text = "-" + clock((total - position).coerceAtLeast(0))
        progress?.visibility = if (making) View.VISIBLE else View.GONE
        progress?.progress = ((job?.progress ?: 0f) * 1000).toInt()
        stage?.text = when {
            making && mine && s.buffering -> "${job?.stage} — playing each part as it is made"
            making -> "${job?.stage} · ${((job?.progress ?: 0f) * 100).toInt()}%"
            job?.error != null && job.finished -> job.error
            s.error != null && mine -> s.error
            else -> ""
        }
        sendButton?.text = if (MusicStudio.active() != null) "■" else "♫"
        // The line being sung, lit; the rest dimmed, as Apple Music's lyrics are.
        val box = lyricsBox
        if (box != null && box.childCount > 0 && mine) {
            val lines = lyricLines(song)
            val current = lines.indexOfLast { it.first <= position }
            for (i in 0 until box.childCount) box.getChildAt(i).alpha = if (i == current) 1f else 0.35f
            if (current >= 0) box.getChildAt(current)?.let { v -> lyricsScroll?.smoothScrollTo(0, (v.top - dp(80)).coerceAtLeast(0)) }
        }
    }

    // ── Bits ───────────────────────────────────────────────────────────────

    private fun cover(title: String, textSize: Float, radius: Float) = TextView(context).apply {
        text = title.take(if (textSize > 30f) 2 else 1).uppercase()
        this.textSize = textSize
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        background = coverDrawable(title, radius)
    }

    private fun hue(title: String) = ((title.hashCode() and 0x7FFFFFFF) % 360).toFloat()

    /** A cover gradient of the song's own, from its title. */
    private fun coverDrawable(title: String, radius: Float): GradientDrawable {
        val h = hue(title)
        val a = Color.HSVToColor(floatArrayOf(h, 0.55f, 0.85f))
        val b = Color.HSVToColor(floatArrayOf((h + 50) % 360, 0.7f, 0.45f))
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a, b)).apply { cornerRadius = dp(radius.toInt()).toFloat() }
    }

    /** The Now Playing background: the artwork's colour washed into the theme's background. */
    private fun coverWash(title: String): GradientDrawable {
        val h = hue(title)
        val dark = IosUi.isDark(context)
        val top = Color.HSVToColor(floatArrayOf(h, if (dark) 0.6f else 0.25f, if (dark) 0.42f else 0.97f))
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, palette.background.toInt()))
    }

    private fun pill(label: String) = TextView(context).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER
        setTextColor(palette.text.toInt()); background = rounded(palette.raised.toInt(), 999)
        setPadding(dp(14), dp(8), dp(14), dp(8))
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun clock(ms: Long): String { val s = (ms / 1000).toInt(); return "${s / 60}:${"%02d".format(s % 60)}" }
    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        promptField?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    /** A frame as tall as it is wide, for square artwork in a grid. */
    private class SquareFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
