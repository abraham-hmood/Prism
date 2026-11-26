package com.prism.launcher.messaging

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.prism.launcher.meshchat.MeshChat
import com.prism.launcher.meshchat.MeshChatIdentity
import com.prism.launcher.nora.IosUi
import java.text.DateFormat
import java.util.Date

/**
 * MeshChat inside the Messages page: the list of conversations and of mesh devices that are active
 * right now, and -- on a tap on either -- the conversation itself.
 *
 * Laid out like the Messages list it replaces while open: a large title, grouped rows, the same
 * chevron that opens the side menu. Everything shown is end-to-end encrypted by [MeshChat]; the
 * conversation header says whether this person's safety number has been checked.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class MeshChatView(context: Context, private val onMenu: () -> Unit) : FrameLayout(context) {

    private fun dp(v: Float) = IosUi.dp(context, v)

    private val listColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val listScroll = ScrollView(context).apply { isFillViewport = true; addView(listColumn) }
    private var conversation: View? = null
    private var openContactId: String? = null
    private var openAddress: String? = null
    private var transcript: LinearLayout? = null
    private var transcriptScroll: ScrollView? = null

    private val changed: () -> Unit = { post { if (isAttachedToWindow) refreshAll() } }

    init {
        setBackgroundColor(IosUi.groupedBackground(context))
        addView(listScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        renderList()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        MeshChat.addListener(changed)
        if (MeshChat.state() == MeshChatIdentity.State.LOCKED) {
            Thread({ MeshChat.unlock(); post { if (isAttachedToWindow) refreshAll() } }, "meshchat-unlock").apply { isDaemon = true }.start()
        }
        // Device presence changes without MeshChat noticing, so the list is refreshed on a slow timer.
        postDelayed(ticker, 5_000)
    }

    override fun onDetachedFromWindow() {
        MeshChat.removeListener(changed)
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            if (conversation == null) renderList()
            postDelayed(this, 5_000)
        }
    }

    /** Back from a conversation to the list. Returns false when already on the list. */
    fun handleBack(): Boolean {
        val open = conversation ?: return false
        removeView(open)
        conversation = null
        openContactId = null
        openAddress = null
        renderList()
        return true
    }

    fun refresh() = refreshAll()

    private fun refreshAll() {
        if (conversation != null) renderTranscript() else renderList()
    }

    // ── The list ───────────────────────────────────────────────────────────────

    private fun titleRow(text: String, sub: String?): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20f), dp(20f), dp(20f), dp(8f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                this.text = text; textSize = 34f; typeface = Typeface.DEFAULT_BOLD; setTextColor(IosUi.label(context))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                this.text = "›"; textSize = 30f; gravity = Gravity.CENTER
                contentDescription = "Open the messages menu"
                setTextColor(IosUi.accent(context))
                setOnClickListener { onMenu() }
            }, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        })
        if (sub != null) addView(TextView(context).apply {
            this.text = sub; textSize = 13f; setTextColor(IosUi.secondaryLabel(context)); setLineSpacing(0f, 1.15f)
        })
    }

    private fun renderList() {
        listColumn.removeAllViews()
        val state = MeshChat.state()
        val mine = MeshChat.myFingerprintBytes()
        listColumn.addView(titleRow("MeshChat", when (state) {
            MeshChatIdentity.State.READY -> "End-to-end encrypted with X25519 + Kyber-768, over the meshnet. Your identity comes from your wallet phrase and your Lyke password." +
                (mine?.let { "\nYour key: " + com.prism.core.MeshSeal.fingerprintText(it) } ?: "")
            MeshChatIdentity.State.LOCKED -> "Unlocking your MeshChat identity…"
            MeshChatIdentity.State.NO_WALLET -> null
        }))

        if (state == MeshChatIdentity.State.NO_WALLET) {
            listColumn.addView(note("MeshChat's keys come from your wallet's recovery phrase together with your Lyke password, so it needs a wallet first. Create or import one on the Wallet page, then come back."))
            return
        }
        if (!MeshChat.enabled()) {
            listColumn.addView(note("MeshChat is switched off."))
            listColumn.addView(IosUi.tintedButton(context, "Turn MeshChat on").apply {
                setOnClickListener { MeshChat.setEnabled(true); renderList() }
            }, margins())
            return
        }

        val rows = MeshChat.rows()
        val conversations = rows.filter { it.lastMessage != null }
        val devices = rows.filter { it.lastMessage == null }

        listColumn.addView(IosUi.sectionHeader(context, "CONVERSATIONS"))
        if (conversations.isEmpty()) listColumn.addView(note("No conversations yet. Tap a device below to start one."))
        else listColumn.addView(group(conversations.map { rowView(it) }))

        listColumn.addView(IosUi.sectionHeader(context, "ACTIVE ON THE MESHNET"))
        if (devices.isEmpty()) listColumn.addView(note(
            if (runCatching { com.prism.core.MeshTransport.isOnMesh() }.getOrDefault(false)) "No other devices are visible right now."
            else "This device is not on a meshnet. Join or serve one from the VPN page."))
        else listColumn.addView(group(devices.map { rowView(it) }))
        listColumn.addView(IosUi.sectionFooter(context,
            "Compare safety numbers with each person once -- in person or on a call -- and mark them verified. That is what proves no one on the mesh is answering in their place."))
    }

    private fun margins() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
        setMargins(dp(20f), dp(8f), dp(20f), dp(8f))
    }

    private fun note(text: String) = TextView(context).apply {
        this.text = text; textSize = 14f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(20f), dp(6f), dp(20f), dp(10f))
        setLineSpacing(0f, 1.15f)
    }

    private fun group(rows: List<View>): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(IosUi.cardBackground(context)) }
        rows.forEachIndexed { i, row ->
            if (i > 0) addView(IosUi.hairline(context))
            addView(row)
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(16f), 0, dp(16f), dp(4f))
        }
    }

    private fun rowView(row: MeshChat.Row): View = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        val initial = row.deviceName.firstOrNull()?.uppercase() ?: "?"
        addView(FrameLayout(context).apply {
            addView(TextView(context).apply {
                text = initial; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(IosUi.accent(context)) }
            }, LayoutParams(dp(42f), dp(42f)))
            if (row.online) addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFF34C759.toInt()); setStroke(dp(2f), IosUi.cardBackground(context)) }
            }, LayoutParams(dp(13f), dp(13f), Gravity.BOTTOM or Gravity.END))
        }, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { marginEnd = dp(12f) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = row.deviceName + if (row.contact?.verified == true) "  ✓" else ""
                textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setTextColor(IosUi.label(context)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                val last = row.lastMessage
                text = when {
                    last != null -> (if (last.outgoing) "You: " else "") + last.text
                    row.contact != null -> "Has MeshChat · ${row.address}"
                    else -> "On the mesh · no MeshChat key yet · ${row.address}"
                }
                textSize = 13.5f; setTextColor(IosUi.secondaryLabel(context)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.lastMessage?.let { m ->
            addView(TextView(context).apply {
                text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(m.at)); textSize = 12f; setTextColor(IosUi.tertiaryLabel(context))
            })
        }
        isClickable = true
        setOnClickListener { openConversation(row.contact?.id, row.address, row.deviceName) }
    }

    // ── A conversation ─────────────────────────────────────────────────────────

    private fun openConversation(contactId: String?, address: String, name: String) {
        conversation?.let { removeView(it) }
        openContactId = contactId
        openAddress = address
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(IosUi.groupedBackground(context))
            isClickable = true
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(20f), dp(16f), dp(10f))
            setBackgroundColor(IosUi.cardBackground(context))
        }
        header.addView(TextView(context).apply {
            text = "‹"; textSize = 32f; gravity = Gravity.CENTER; setTextColor(IosUi.accent(context))
            contentDescription = "Back to MeshChat"
            setOnClickListener { handleBack() }
        }, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(context).apply { text = name; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(IosUi.label(context)); maxLines = 1 })
        val sub = TextView(context).apply { textSize = 12f; setTextColor(IosUi.secondaryLabel(context)) }
        titles.addView(sub)
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.setOnClickListener { openContactId?.let { showSafetyNumber(it) } }
        root.addView(header)

        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), dp(10f), dp(12f), dp(10f)) }
        val scroll = ScrollView(context).apply { addView(list) }
        transcript = list
        transcriptScroll = scroll
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        val composer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(8f), dp(10f), dp(10f))
            setBackgroundColor(IosUi.cardBackground(context))
        }
        val input = EditText(context).apply {
            hint = "Encrypted message"
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = IosUi.fieldBackground(context)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            setTextColor(IosUi.label(context))
            setHintTextColor(IosUi.tertiaryLabel(context))
        }
        val send = TextView(context).apply {
            text = "↑"; textSize = 20f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(IosUi.accent(context)) }
            contentDescription = "Send"
        }
        val doSend = {
            val text = input.text.toString().trim()
            val id = openContactId
            if (text.isNotEmpty() && id != null) {
                input.setText("")
                Thread({ MeshChat.send(id, text); post { renderTranscript() } }, "meshchat-send").apply { isDaemon = true }.start()
            }
        }
        send.setOnClickListener { doSend() }
        input.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEND) { doSend(); true } else false }
        composer.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
        composer.addView(send, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        root.addView(composer)

        conversation = root
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        renderTranscript(sub, input, send)
    }

    private fun renderTranscript(sub: TextView? = null, input: EditText? = null, send: View? = null) {
        val list = transcript ?: return
        val root = conversation as? LinearLayout ?: return
        val header = root.getChildAt(0) as LinearLayout
        val subtitle = sub ?: ((header.getChildAt(1) as LinearLayout).getChildAt(1) as TextView)
        val composer = root.getChildAt(root.childCount - 1) as LinearLayout
        val field = input ?: composer.getChildAt(0) as EditText
        val sendButton = send ?: composer.getChildAt(1)

        // A device that had no key may have sent one since the screen opened.
        if (openContactId == null) {
            openContactId = MeshChat.rows().firstOrNull { it.address == openAddress && it.contact != null }?.contact?.id
        }
        val contact = openContactId?.let { MeshChat.contact(it) }
        list.removeAllViews()
        if (contact == null) {
            subtitle.text = "No MeshChat key yet"
            field.isEnabled = false
            sendButton.isEnabled = false
            sendButton.alpha = 0.4f
            list.addView(TextView(context).apply {
                text = "This device has not shared a MeshChat key. Either it is locked, MeshChat is off on it, or it is running an older Prism.\n\nMessages can only be sent once its key arrives, so that they are encrypted for it and nobody else."
                textSize = 14f; setTextColor(IosUi.secondaryLabel(context)); setPadding(dp(10f), dp(20f), dp(10f), dp(12f)); setLineSpacing(0f, 1.15f)
            })
            list.addView(IosUi.tintedButton(context, "Ask for their key").apply {
                setOnClickListener {
                    openAddress?.let { ip -> Thread({ MeshChat.requestCard(ip) }, "meshchat-ask").apply { isDaemon = true }.start() }
                    android.widget.Toast.makeText(context, "Asked. Their key appears here when it arrives.", android.widget.Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(10f), 0, dp(10f), 0) })
            return
        }
        subtitle.text = "🔒 End-to-end encrypted · " + if (contact.verified) "verified ✓" else "tap to verify"
        field.isEnabled = true
        sendButton.isEnabled = true
        sendButton.alpha = 1f
        val messages = MeshChat.messages(contact.id)
        if (messages.isEmpty()) list.addView(TextView(context).apply {
            text = "Messages to ${contact.name} are encrypted on this phone and can only be opened on theirs."
            textSize = 13f; gravity = Gravity.CENTER; setTextColor(IosUi.tertiaryLabel(context)); setPadding(dp(20f), dp(30f), dp(20f), 0)
        })
        messages.forEach { m -> list.addView(bubble(m)) }
        transcriptScroll?.post { transcriptScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun bubble(m: MeshChat.Message): View {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (m.outgoing) Gravity.END else Gravity.START
            setPadding(0, dp(3f), 0, dp(3f))
        }
        wrap.addView(TextView(context).apply {
            text = m.text
            textSize = 16f
            setTextColor(if (m.outgoing) 0xFFFFFFFF.toInt() else IosUi.label(context))
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            background = GradientDrawable().apply {
                cornerRadius = dp(18f).toFloat()
                setColor(if (m.outgoing) IosUi.accent(context) else IosUi.fill(context))
            }
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        wrap.addView(TextView(context).apply {
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(m.at))
            text = if (!m.outgoing) time else time + " · " + when (m.delivery) {
                MeshChat.Delivery.SENDING -> "sending…"
                MeshChat.Delivery.DELIVERED -> "delivered"
                MeshChat.Delivery.FAILED -> "not delivered"
                MeshChat.Delivery.RECEIVED -> ""
            }
            textSize = 11f
            setTextColor(if (m.delivery == MeshChat.Delivery.FAILED) IosUi.destructive(context) else IosUi.tertiaryLabel(context))
            setPadding(dp(6f), dp(2f), dp(6f), 0)
        })
        return wrap
    }

    private fun showSafetyNumber(contactId: String) {
        val contact = MeshChat.contact(contactId) ?: return
        val number = MeshChat.safetyNumber(contactId) ?: return
        val grouped = number.split(' ').chunked(4).joinToString("\n") { it.joinToString("  ") }
        AlertDialog.Builder(context)
            .setTitle("Safety number with ${contact.name}")
            .setMessage("$grouped\n\nCompare this with the number on ${contact.name}'s phone, in person or on a call you trust. If they match, nobody on the mesh is in the middle.\n\n" +
                if (contact.verified) "You marked this person verified." else "Not verified yet.")
            .setPositiveButton(if (contact.verified) "Unmark verified" else "They match — mark verified") { _, _ ->
                MeshChat.setVerified(contactId, !contact.verified)
                renderTranscript()
            }
            .setNegativeButton("Close", null)
            .show()
    }
}
