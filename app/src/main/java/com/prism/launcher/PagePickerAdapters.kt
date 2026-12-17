package com.prism.launcher

import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.prism.launcher.databinding.ItemPageOptionBinding
import com.prism.launcher.databinding.ItemPickerPositionBinding

sealed interface PagePickChoice {
    data object BuiltIn : PagePickChoice
    data object Browser : PagePickChoice
    data object DesktopGrid : PagePickChoice
    data object AppDrawer : PagePickChoice
    data object Messaging : PagePickChoice
    data object KineticHalo : PagePickChoice
    data object FileExplorer : PagePickChoice
    data object NebulaSocial : PagePickChoice
    data class PluginPage(val info: PluginPageInfo) : PagePickChoice
    data object VirtualizationOs : PagePickChoice
    data object Models : PagePickChoice
    data object ModelStore : PagePickChoice
    data object AgenticTools : PagePickChoice
    data object Wallet : PagePickChoice
    data object Editor : PagePickChoice
    data object Science : PagePickChoice
    data object Notifications : PagePickChoice
    data object Language : PagePickChoice
    data object Minigames : PagePickChoice
    data object Cloud : PagePickChoice
    data object Meshvoice : PagePickChoice
    data object Maps : PagePickChoice
    data object Mouse : PagePickChoice
    data object Photos : PagePickChoice
    data object PhotoPix : PagePickChoice
    data object VideoCraft : PagePickChoice
    data object ImageCraft : PagePickChoice
    data object BookCraft : PagePickChoice
    data object AudioCraft : PagePickChoice
    data object MusicCraft : PagePickChoice
    data object ModelCraft : PagePickChoice
    data object DatasetCraft : PagePickChoice
    data object AssetCraft : PagePickChoice
    data object MeshCraft : PagePickChoice
    data object EmailServer : PagePickChoice
    data object EmailClient : PagePickChoice
    data object AppStore : PagePickChoice
    data object Podcasts : PagePickChoice
    data object MalScan : PagePickChoice
    data object Journal : PagePickChoice
    data object TimeMachine : PagePickChoice
    data object TaskManager : PagePickChoice
    data object Helper : PagePickChoice
    data object Vpn : PagePickChoice
    data object Wallpaper : PagePickChoice
    data object Circuits : PagePickChoice
    data object BodyTracker : PagePickChoice
}

class PositionPickerAdapter(
    private val context: Context,
    private val pageCount: Int,
    private val onContinueForPosition: (Int) -> Unit,
    private val onDeletePosition: (Int) -> Unit,
) : RecyclerView.Adapter<PositionPickerAdapter.VH>() {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    override fun getItemCount(): Int = pageCount

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemPickerPositionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val displayIndex = position + 1
        holder.binding.positionTitle.text = "Page $displayIndex"
        holder.binding.positionSubtitle.text = "Configure content for this slot"
        
        holder.binding.positionContinue.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onContinueForPosition(pos)
            }
        }

        // --- POP DELETION LOGIC ---
        var isHeld = false
        val deleteAction = object : Runnable {
            override fun run() {
                if (!isHeld) return
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    onPopDelete(holder, pos)
                }
            }
        }

        holder.binding.cardRoot.setOnTouchListener { v, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    isHeld = true
                    holder.binding.deleteFill.animate().cancel()
                    holder.binding.deleteFill.alpha = 0f
                    holder.binding.deleteFill.scaleX = 0f
                    holder.binding.deleteFill.scaleY = 0f
                    
                    holder.binding.deleteFill.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(1500)
                        .start()
                    
                    handler.postDelayed(deleteAction, 1500)
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    isHeld = false
                    handler.removeCallbacks(deleteAction)
                    holder.binding.deleteFill.animate()
                        .alpha(0f)
                        .scaleX(0f)
                        .scaleY(0f)
                        .setDuration(300)
                        .start()
                    if (event.action == android.view.MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun onPopDelete(holder: VH, position: Int) {
        // Enforce 1-page minimum
        if (pageCount <= 1) {
            android.widget.Toast.makeText(context, "Cannot delete last page", android.widget.Toast.LENGTH_SHORT).show()
            return
        }

        // Balloon Pop Animation
        holder.binding.cardRoot.animate()
            .scaleX(1.3f)
            .scaleY(1.3f)
            .alpha(0f)
            .setDuration(300)
            .withEndAction {
                onDeletePosition(position)
            }
            .start()
    }

    class VH(val binding: ItemPickerPositionBinding) : RecyclerView.ViewHolder(binding.root)
}

/**
 * The list of things a desktop slot can become.
 *
 * ## Why this is a list rather than a position chain
 *
 * It used to bind by index -- `position == 0` is Browser, `position == 1` is Desktop, and so on
 * down to a plugin range starting at twelve. That works exactly until something needs to reorder or
 * FILTER it, at which point every branch is wrong by however many entries the filter removed.
 * Building the options once and searching over them keeps the mapping in one place.
 */
class VerticalPageOptionsAdapter(
    private val context: Context,
    private val slotPageIndex: Int,
    private val plugins: List<PluginPageInfo>,
    private val onApply: (PagePickChoice) -> Unit,
) : RecyclerView.Adapter<VerticalPageOptionsAdapter.VH>() {

    private data class Option(
        val title: String,
        val subtitle: String,
        val choice: PagePickChoice,
    )

    private val allOptions: List<Option> = buildList {
        add(Option(context.getString(R.string.slot_browser), "Built-in private web browser", PagePickChoice.Browser))
        add(Option(context.getString(R.string.slot_desktop), "Built-in app grid and folders", PagePickChoice.DesktopGrid))
        add(Option(context.getString(R.string.slot_drawer), "Built-in alphabetical app drawer", PagePickChoice.AppDrawer))
        add(Option("Messaging", "Built-in SMS/MMS messages", PagePickChoice.Messaging))
        add(Option("Kinetic Halo", "Physics-based blind navigation", PagePickChoice.KineticHalo))
        add(Option("File Explorer", "Local files and directories", PagePickChoice.FileExplorer))
        add(Option("Nebula Social", "AI-powered social media graph", PagePickChoice.NebulaSocial))
        add(Option(context.getString(R.string.slot_virtualization_os), "Run PrismOS or a custom ISO", PagePickChoice.VirtualizationOs))
        add(Option("Models", "Manage imported AI models", PagePickChoice.Models))
        add(Option("Editor", "VS Code, with extensions, running on this device", PagePickChoice.Editor))
        add(Option("Science", "Cosmic rays, lab notebook, RF survey, lung and hearing tests", PagePickChoice.Science))
        add(Option("Notifications", "Every notification you have had, searchable and kept", PagePickChoice.Notifications))
        add(Option("Language", "Learn a language by speaking it, with an AI tutor", PagePickChoice.Language))
        add(Option("Minigames", "Pong, chess, and a pencil-drawn empire on ruled paper", PagePickChoice.Minigames))
        add(Option("Model Store", "Browse, search, and download AI models", PagePickChoice.ModelStore))
        add(Option("Agentic Tools", "Manage AI tool-calling and custom syntaxes", PagePickChoice.AgenticTools))
        add(Option("Wallet", "Local crypto wallet and miner", PagePickChoice.Wallet))
        add(Option("Cloud", "Mesh cloud computing, encrypted storage, and cloud gaming", PagePickChoice.Cloud))
        add(Option("Meshvoice", "Carrier voicemail and meshnet voicemail, with export", PagePickChoice.Meshvoice))
        add(Option("Maps", "Where your trusted devices are, sealed end to end", PagePickChoice.Maps))
        add(Option("Mouse", "Drive a trusted desktop's pointer from this device", PagePickChoice.Mouse))
        add(Option("Photos", "Every photo and video on this device, and the encrypted mesh backup", PagePickChoice.Photos))
        add(Option("PhotoPix", "Layer-based photo editor, as a canvas of its own", PagePickChoice.PhotoPix))
        add(Option("VideoCraft", "Turn a prompt into a scored, cut film — resumable renders", PagePickChoice.VideoCraft))
        add(Option("ImageCraft", "A sentence in, a picture out — drawn in the background", PagePickChoice.ImageCraft))
        add(Option("BookCraft", "Import, create and read books", PagePickChoice.BookCraft))
        add(Option("AudioCraft", "Text or a document in, an audio file out — read by your speech model", PagePickChoice.AudioCraft))
        add(Option("MusicCraft", "A description in, a song out — composed by your music model, heard as it is made", PagePickChoice.MusicCraft))
        add(Option("ModelCraft", "Build text, image, audio, interpolator and video models from your own datasets", PagePickChoice.ModelCraft))
        add(Option("DatasetCraft", "Build the datasets those models train on — files, columns and rows, kept as a CSV", PagePickChoice.DatasetCraft))
        add(Option("AssetCraft", "A prompted 3D asset viewport, using an active game model and a text model", PagePickChoice.AssetCraft))
        add(
            Option(
                "MeshCraft",
                "A prompt expanded by a text model and drawn by a mesh model, plus procedural mesh, " +
                    "texture and shader upscaling that uses no model at all",
                PagePickChoice.MeshCraft,
            ),
        )
        add(Option("Email server", "Serve inbound mail, submission and IMAP, with a live dashboard", PagePickChoice.EmailServer))
        add(Option("Email", "Inbox, folders, filters, several accounts and text alerts", PagePickChoice.EmailClient))
        add(Option("App Store", "Mesh-gated apps, games, tools and your publisher listings", PagePickChoice.AppStore))
        add(Option("Podcasts", "AI-made shows your characters host, researched from this week's news", PagePickChoice.Podcasts))
        add(Option("MalScan", "On-device malware and spyware scanner, with a sandbox and Mobile Verification Toolkit", PagePickChoice.MalScan))
        add(Option("Journal", "Dated diary entries, and the recipes kept beside them", PagePickChoice.Journal))
        add(Option("Time Machine", "Snapshots of Prism and your installed apps, ready to restore", PagePickChoice.TimeMachine))
        add(Option("Task Manager", "Running tasks, their memory, and the files they hold open", PagePickChoice.TaskManager))
        add(Option("Helper", "Bills the mesh can pay toward — ask for part of one, or help someone else", PagePickChoice.Helper))
        add(Option("VPN", "Route through the fastest devices in a country, paid in PrismCoin", PagePickChoice.Vpn))
        add(Option("Wallpapers", "Gallery, lock-screen widgets, and wallpapers sold on your meshnet", PagePickChoice.Wallpaper))
        add(Option("Circuits", "Endless breadboard, component catalogue, meter, and programmable parts", PagePickChoice.Circuits))
        add(
            Option(
                "Body tracker",
                "A trusted device's camera or VR controllers tracking a whole body over your meshnet, " +
                    "shared as a suit to any app",
                PagePickChoice.BodyTracker,
            ),
        )
        for (p in plugins) add(Option(p.label, p.packageName, PagePickChoice.PluginPage(p)))
    }

    private var options: List<Option> = allOptions

    /** Narrows the list; an empty query restores all of it. Matches title and subtitle. */
    fun filter(query: String) {
        val needle = query.trim().lowercase()
        options = if (needle.isEmpty()) allOptions else allOptions.filter {
            it.title.lowercase().contains(needle) || it.subtitle.lowercase().contains(needle)
        }
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = options.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemPageOptionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val option = options[position]
        holder.binding.optionTitle.text = option.title
        holder.binding.optionSubtitle.text = option.subtitle
        holder.binding.optionApply.setOnClickListener { onApply(option.choice) }
    }

    class VH(val binding: ItemPageOptionBinding) : RecyclerView.ViewHolder(binding.root)
}
