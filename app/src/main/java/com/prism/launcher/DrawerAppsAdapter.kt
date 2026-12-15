package com.prism.launcher

import android.content.ClipData
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.prism.launcher.databinding.ItemDrawerAppBinding
import com.prism.launcher.databinding.ItemDrawerGroupBinding
import com.prism.launcher.databinding.ItemDrawerNotificationBinding
import com.prism.launcher.databinding.ItemDrawerPageBinding
import com.prism.launcher.databinding.ItemDrawerWidgetBinding
import com.prism.launcher.databinding.ItemDrawerSectionBinding
import com.prism.launcher.databinding.ItemDrawerSearchResultBinding
import com.prism.launcher.notifications.NotificationHistory
import com.prism.launcher.nora.IosUi
import com.prism.launcher.search.WebSearch
import com.prism.launcher.theme.ThemeSkin

data class DrawerAppEntry(
    val component: ComponentName,
    val label: String,
    val icon: Drawable?,
    val category: Int = ApplicationInfo.CATEGORY_UNDEFINED
)

sealed class DrawerItem {
    data class Group(val title: String, val apps: List<DrawerAppEntry>) : DrawerItem()
    data class App(val entry: DrawerAppEntry) : DrawerItem()

    /**
     * A Prism page the search matched -- either one already on a slot, or one this device can show.
     *
     * Pages are drawer content only when the search is running, which is why this is its own kind
     * rather than a flag on [App]: an app is a package to launch, a page is a slot to page to.
     *
     * [slotIndex] is the slot the page currently occupies, or -1 when it is not placed anywhere.
     * A placed page is one the user is actually using; an unplaced one is offered on the same list
     * because "what pages does this device have" is a question worth answering in the same place.
     */
    data class Page(
        val entry: PrismPageEntry,
        val slotIndex: Int,
        val configured: Boolean,
    ) : DrawerItem()

    /** A heading between kinds of result, so a notification list below the apps is labelled. */
    data class Section(val title: String) : DrawerItem()

    /**
     * A notification the search matched.
     *
     * Search reaches notification history as well as apps because the two questions are the same
     * question: someone typing "monzo" is looking for the bank, and whether what they want is the
     * app or the message it sent an hour ago is not something the search box can know. Showing both
     * costs one section heading and answers both.
     */
    data class Notification(val record: NotificationHistory.Record) : DrawerItem()

    /**
     * A widget the search matched, draggable onto a desktop page.
     *
     * Found by the same box that finds apps, because a user looking for their clock does not think
     * of "the Clock app" and "the Clock widget" as two searches. [label] is the widget's own label
     * and [appLabel] the app it came from, so both are searchable -- "google" should find the search
     * bar widget even though the widget is called "Search".
     */
    data class Widget(
        val provider: String,
        val label: String,
        val appLabel: String,
        val previewImage: Int,
        val icon: Int,
    ) : DrawerItem()

    /**
     * A web result from the engine selected in Settings, shown above widgets and notifications.
     *
     * It is a native row rather than a WebView because this list is part of the drawer's own
     * scrolling and recycling; the row only carries the destination the tap should open.
     */
    data class WebResult(val result: WebSearch.Result) : DrawerItem()

    /**
     * A Prism setting the search matched.
     *
     * Shown under the apps rather than in a screen of its own: someone typing "wake word" is
     * asking one question, and whether the answer is an app, a page or a setting is not something
     * they should have to know before they ask it.
     */
    data class Setting(val entry: PrismSettingsIndex.Entry) : DrawerItem()

    /**
     * "Search all of Settings for this", under the matched settings.
     *
     * The index knows groups and sections; the settings screen's own search knows every row in
     * them. This row is the bridge, so a word that only appears inside a control -- "wireguard
     * port" -- still lands on the control rather than on nothing.
     */
    data class SettingsSearch(val query: String) : DrawerItem()
}

private object DrawerDiff : DiffUtil.ItemCallback<DrawerItem>() {
    override fun areItemsTheSame(old: DrawerItem, new: DrawerItem): Boolean {
        if (old is DrawerItem.Group && new is DrawerItem.Group) return old.title == new.title
        if (old is DrawerItem.App && new is DrawerItem.App) return old.entry.component == new.entry.component
        if (old is DrawerItem.Page && new is DrawerItem.Page) return old.entry.key == new.entry.key
        if (old is DrawerItem.Section && new is DrawerItem.Section) return old.title == new.title
        if (old is DrawerItem.Widget && new is DrawerItem.Widget) return old.provider == new.provider
        if (old is DrawerItem.WebResult && new is DrawerItem.WebResult) {
            return old.result.url == new.result.url
        }
        if (old is DrawerItem.Setting && new is DrawerItem.Setting) {
            // The title is part of the identity, not just the path: several settings share a
            // section, and identifying them by their section alone made every row inside one
            // look like the same row to the differ.
            return old.entry.group == new.entry.group &&
                old.entry.header == new.entry.header &&
                old.entry.title == new.entry.title
        }
        if (old is DrawerItem.SettingsSearch && new is DrawerItem.SettingsSearch) return true
        if (old is DrawerItem.Notification && new is DrawerItem.Notification) {
            // Identity is the app plus when it arrived. The stored key would be better but is empty
            // for anything recorded before a key was available, and two notifications from one app in
            // the same millisecond is not a case worth carrying a field for.
            return old.record.packageName == new.record.packageName && old.record.at == new.record.at
        }
        return false
    }

    override fun areContentsTheSame(old: DrawerItem, new: DrawerItem) = old == new
}

class DrawerAppsAdapter(
    private val onLaunch: (ComponentName) -> Unit,
    private val allowDragToDesktop: () -> Boolean,
    /**
     * Opens the context menu. The third argument is the old long-press drag, so the menu can hand
     * the gesture back to it when the finger starts moving instead of lifting.
     */
    private val onShowMenu: ((DrawerAppEntry, View, () -> Boolean) -> Boolean)? = null,
    /** Opens a web result, through the desktop browser page when one is assigned. */
    private val onOpenWebResult: ((WebSearch.Result) -> Unit)? = null,
    /**
     * Pages to one of Prism's own pages. The second argument is the slot the page is placed on, or
     * -1 for a page that is available but not on any slot -- the launcher decides what to do with
     * an unplaced page, because only it knows the current arrangement.
     */
    private val onOpenPage: ((PrismPageEntry, Int) -> Unit)? = null,
) : ListAdapter<DrawerItem, RecyclerView.ViewHolder>(DrawerDiff) {

    companion object {
        const val VIEW_TYPE_APP = 1
        const val VIEW_TYPE_GROUP = 2
        const val VIEW_TYPE_SECTION = 3
        const val VIEW_TYPE_NOTIFICATION = 4
        const val VIEW_TYPE_WIDGET = 5
        const val VIEW_TYPE_WEB_RESULT = 6
        const val VIEW_TYPE_PAGE = 7
        const val VIEW_TYPE_SETTING = 8
        const val VIEW_TYPE_SETTINGS_SEARCH = 9
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is DrawerItem.App -> VIEW_TYPE_APP
            is DrawerItem.Group -> VIEW_TYPE_GROUP
            is DrawerItem.Section -> VIEW_TYPE_SECTION
            is DrawerItem.Notification -> VIEW_TYPE_NOTIFICATION
            is DrawerItem.Widget -> VIEW_TYPE_WIDGET
            is DrawerItem.WebResult -> VIEW_TYPE_WEB_RESULT
            is DrawerItem.Page -> VIEW_TYPE_PAGE
            is DrawerItem.Setting -> VIEW_TYPE_SETTING
            is DrawerItem.SettingsSearch -> VIEW_TYPE_SETTINGS_SEARCH
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_GROUP -> GroupVH(ItemDrawerGroupBinding.inflate(inflater, parent, false))
            VIEW_TYPE_SECTION ->
                SectionVH(ItemDrawerSectionBinding.inflate(inflater, parent, false))
            VIEW_TYPE_NOTIFICATION ->
                NotificationVH(ItemDrawerNotificationBinding.inflate(inflater, parent, false))
            VIEW_TYPE_WIDGET ->
                WidgetVH(ItemDrawerWidgetBinding.inflate(inflater, parent, false))
            VIEW_TYPE_WEB_RESULT ->
                WebResultVH(ItemDrawerSearchResultBinding.inflate(inflater, parent, false))
            VIEW_TYPE_PAGE ->
                PageVH(ItemDrawerPageBinding.inflate(inflater, parent, false))
            // A settings result is a title, where it lives and what it is, which is exactly the
            // shape of a web result row -- so it borrows that layout rather than adding a fifth
            // near-identical one.
            VIEW_TYPE_SETTING, VIEW_TYPE_SETTINGS_SEARCH ->
                SettingVH(ItemDrawerSearchResultBinding.inflate(inflater, parent, false))
            else -> AppVH(ItemDrawerAppBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        if (holder is SectionVH && item is DrawerItem.Section) {
            holder.binding.sectionTitle.text = item.title
            return
        }
        if (holder is NotificationVH && item is DrawerItem.Notification) {
            bindNotification(holder, item.record)
            return
        }
        if (holder is WidgetVH && item is DrawerItem.Widget) {
            bindWidget(holder, item)
            return
        }
        if (holder is WebResultVH && item is DrawerItem.WebResult) {
            bindWebResult(holder, item.result)
            return
        }
        if (holder is PageVH && item is DrawerItem.Page) {
            bindPage(holder, item)
            return
        }
        if (holder is SettingVH && item is DrawerItem.Setting) {
            bindSetting(holder, item.entry)
            return
        }
        if (holder is SettingVH && item is DrawerItem.SettingsSearch) {
            holder.binding.searchResultTitle.text = "Search all settings for \u201c${item.query}\u201d"
            holder.binding.searchResultUrl.text = "Prism Settings"
            holder.binding.searchResultSnippet.text =
                "Every setting row, not only the sections listed above"
            holder.itemView.setOnClickListener {
                PrismSettingsIndex.openSearch(holder.itemView.context, item.query)
            }
            return
        }
        if (holder is AppVH && item is DrawerItem.App) {
            bindApp(holder, item.entry)
        } else if (holder is GroupVH && item is DrawerItem.Group) {
            holder.binding.groupTitle.text = item.title
            val innerAdapter = InnerGroupAdapter(onLaunch, allowDragToDesktop, onShowMenu)
            holder.binding.groupRecycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(
                holder.itemView.context, RecyclerView.HORIZONTAL, false
            )
            holder.binding.groupRecycler.adapter = innerAdapter
            innerAdapter.submitList(item.apps)
        }
    }

    private fun bindWebResult(holder: WebResultVH, result: WebSearch.Result) {
        holder.binding.searchResultTitle.text = result.title
        holder.binding.searchResultUrl.text = result.url
            .removePrefix("https://")
            .removePrefix("http://")
            .removePrefix("www.")
        holder.binding.searchResultSnippet.text = result.snippet
        holder.binding.searchResultSnippet.visibility =
            if (result.snippet.isBlank()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener {
            onOpenWebResult?.invoke(result)
        }
    }

    /**
     * A setting row: its name, the group and section it lives in, and one tap to open it there.
     *
     * The path is on the second line rather than the description the settings screen would show,
     * because from here the useful fact is where the setting is, not what it does -- the same trade
     * the settings screen's own search makes.
     */
    private fun bindSetting(holder: SettingVH, entry: PrismSettingsIndex.Entry) {
        holder.binding.searchResultTitle.text = entry.title
        // A row's path, or the group's own name. The path is what a single setting has instead of
        // a description, for the same reason the settings screen's search shows one: the useful
        // fact about a result is where it is.
        holder.binding.searchResultUrl.text = when {
            entry.header != null -> entry.group + " \u203a " + entry.header
            else -> "Prism Settings"
        }
        holder.binding.searchResultSnippet.text = entry.detail
        holder.binding.searchResultSnippet.visibility =
            if (entry.detail.isBlank()) View.GONE else View.VISIBLE
        holder.itemView.setOnClickListener {
            PrismSettingsIndex.open(holder.itemView.context, entry)
        }
    }

    private fun bindWidget(holder: WidgetVH, item: DrawerItem.Widget) {
        val context = holder.itemView.context
        holder.binding.widgetLabel.text = item.label
        holder.binding.widgetApp.text = item.appLabel

        // The provider's preview if it published one, its icon if not. A widget with neither is
        // shown with the generic icon rather than an empty box, which at least says "widget".
        val preview = runCatching {
            val resources = context.packageManager.getResourcesForApplication(
                android.content.ComponentName.unflattenFromString(item.provider)!!.packageName
            )
            when {
                item.previewImage != 0 -> resources.getDrawable(item.previewImage, null)
                item.icon != 0 -> resources.getDrawable(item.icon, null)
                else -> null
            }
        }.getOrNull()
        if (preview != null) {
            holder.binding.widgetPreview.setImageDrawable(preview)
        } else {
            holder.binding.widgetPreview.setImageResource(android.R.drawable.ic_menu_add)
        }

        // Tapping places it on the first desktop page; see LauncherActivity.placeWidgetOnDesktop for
        // why that exists next to the drag.
        holder.itemView.setOnClickListener {
            (context as? com.prism.launcher.LauncherActivity)?.placeWidgetOnDesktop(item.provider)
        }

        // Dragged exactly the way an app is, so the desktop's existing drop handling is what
        // receives it -- see WidgetPlacement for what happens on the other side.
        holder.itemView.setOnLongClickListener {
            if (!allowDragToDesktop()) return@setOnLongClickListener false
            val clip = ClipData.newPlainText(
                com.prism.launcher.widgets.WidgetPlacement.DRAG_LABEL, item.provider
            )
            val shadow = View.DragShadowBuilder(holder.itemView)
            holder.itemView.startDragAndDrop(clip, shadow, null, View.DRAG_FLAG_GLOBAL)
            true
        }
    }

    private fun bindNotification(holder: NotificationVH, record: NotificationHistory.Record) {
        val context = holder.itemView.context
        holder.binding.notificationApp.text = record.appLabel
        holder.binding.notificationTitle.text = record.title
        holder.binding.notificationTitle.visibility =
            if (record.title.isBlank()) ViewGroup.GONE else ViewGroup.VISIBLE
        holder.binding.notificationText.text = record.text
        holder.binding.notificationText.visibility =
            if (record.text.isBlank()) ViewGroup.GONE else ViewGroup.VISIBLE
        holder.binding.notificationWhen.text =
            android.text.format.DateUtils.getRelativeTimeSpanString(
                record.at, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS
            )
        holder.binding.notificationIcon.setImageDrawable(
            runCatching { context.packageManager.getApplicationIcon(record.packageName) }.getOrNull()
        )
        holder.itemView.setOnClickListener {
            runCatching {
                val intent = context.packageManager
                    .getLaunchIntentForPackage(record.packageName) ?: return@runCatching
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    /**
     * A page row.
     *
     * The icon is the page's own -- pages carry one so that a slot and its drawer entry cannot
     * disagree about what a page looks like. The badge says where it lives, which is the piece of
     * information an app row never has: two pages can be the same page type on different slots.
     */
    private fun bindPage(holder: PageVH, item: DrawerItem.Page) {
        val context = holder.itemView.context
        val tint = item.entry.tint
        holder.binding.pageLabel.text = item.entry.label
        holder.binding.pageGlyph.text = item.entry.glyph
        holder.binding.pageGlyph.alpha = if (item.configured) 1f else 0.55f

        // Tinted rather than solid, so the glyph reads against its own page colour and a theme's
        // icon-pack-free drawer still has recognisable marks.
        holder.binding.pageIconWrapper.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * context.resources.displayMetrics.density
            setColor((tint and 0x00FFFFFF) or if (item.configured) 0x4D000000 else 0x26000000)
        }

        if (item.slotIndex >= 0) {
            holder.binding.pageSlotBadge.text = "${item.slotIndex + 1}"
            holder.binding.pageSlotBadge.visibility = View.VISIBLE
            holder.binding.pageSlotBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(tint)
            }
        } else {
            // An unplaced page keeps its mark but not a slot number: a number would claim a place
            // in the pager that does not exist.
            holder.binding.pageSlotBadge.visibility = View.GONE
        }
        holder.itemView.setOnClickListener {
            onOpenPage?.invoke(item.entry, item.slotIndex)
        }
    }

    private fun bindApp(holder: AppVH, e: DrawerAppEntry) {
        holder.binding.drawerLabel.text = e.label
        // Written by Settings until now and read by nobody, so the switch did nothing.
        holder.binding.drawerLabel.visibility =
            if (PrismSettings.getShowDrawerLabels()) View.VISIBLE else View.GONE
        val context = holder.itemView.context
        val iconPack = PrismSettings.getIconPackPackage()

        // WHICH COMPONENT THIS HOLDER IS SHOWING, so an icon that finishes loading after the row
        // has been recycled does not land on whatever app now occupies the view. The cache's
        // callback is a plain main-thread post and cannot know when that happened.
        holder.boundComponent = e.component

        val customIcon = if (iconPack.isNotEmpty()) {
            IconPackEngine.getIconPackDrawable(context, e.component, iconPack)
        } else null

        if (customIcon != null) {
            holder.binding.drawerIcon.setImageDrawable(customIcon)
            holder.binding.iconWrapper.background = null
        } else {
            holder.bindIcon(e)
            // Glow belongs to the theme here, not to the screen: a flat theme sets no halo and
            // keeps the wrapper's own transparent shape, while a glowing theme rounds it to its
            // own card radius.
            holder.binding.iconWrapper.background = ThemeSkin.glowDrawable(
                context,
                IosUi.mode(context).shape.card.toFloat(),
                3f,
            )
        }
        holder.itemView.setTag(R.id.tag_prism_launcher_app_target, true)
        holder.binding.drawerIcon.setTag(R.id.tag_prism_launcher_app_target, true)
        holder.itemView.setOnClickListener { onLaunch(e.component) }
        // The menu hands the gesture back through this listener. Installed on the icon itself
        // because the list stops intercepting while the menu is open -- see [MenuDragHandoff].
        val startDrag = {
            startDrawerAppDrag(
                holder.itemView,
                holder.binding.drawerIcon,
                e,
                allowDragToDesktop,
            )
        }
        val handoff = (context as? android.app.Activity)?.let { activity ->
            MenuDragHandoff(activity, startDrag).also { holder.handoff = it }
        }
        holder.itemView.setOnTouchListener(handoff)
        holder.itemView.setOnLongClickListener {
            // The menu owns the long press, but it must not own the gesture: if the finger keeps
            // moving, the menu closes and the old drawer-to-desktop drag takes over.
            if (onShowMenu?.invoke(e, holder.itemView, startDrag) == true) {
                handoff?.arm()
                // Keep the pager and the list from claiming the follow-up move as a scroll or a
                // page swipe. The icon itself keeps receiving the gesture.
                holder.itemView.parent?.requestDisallowInterceptTouchEvent(true)
                return@setOnLongClickListener true
            }
            startDrag()
        }
    }

    class AppVH(val binding: ItemDrawerAppBinding) : RecyclerView.ViewHolder(binding.root) {
        /** Reused across rebinds of this holder -- see [bindApp] and [InnerGroupAdapter.onBindViewHolder]. */
        var glowDrawable: NeonGlowDrawable? = null

        /** Turns the open menu's held icon into a drag; see [bindApp]. */
        var handoff: MenuDragHandoff? = null

        /** The component currently drawn in this holder, for late icon callbacks. */
        var boundComponent: ComponentName? = null

        /**
         * Shows the icon if it is cached, and asks for it if not.
         *
         * The placeholder is the system's generic app shape rather than a blank box: a drawer
         * opening with a grid of empty squares reads as broken, while neutral icons that fill in
         * over the next frame read as loading. That is the entire point of not decoding every icon
         * before the list exists -- and it is why the drawer now opens immediately.
         */
        fun bindIcon(entry: DrawerAppEntry) {
            val cached = entry.icon ?: AppIconCache.peek(entry.component)
            if (cached != null) {
                binding.drawerIcon.setImageDrawable(cached)
                return
            }
            binding.drawerIcon.setImageResource(android.R.drawable.sym_def_app_icon)
            AppIconCache.request(itemView.context.packageManager, entry.component) { drawable ->
                if (drawable != null && boundComponent == entry.component) {
                    binding.drawerIcon.setImageDrawable(drawable)
                }
            }
        }

        init {
            // NeonGlowDrawable's BlurMaskFilter isn't supported by hardware-accelerated Canvas.
            // Set once here, not per-bind -- same reasoning as IosSegmentedControl's init block.
            binding.iconWrapper.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
    }
    class GroupVH(val binding: ItemDrawerGroupBinding) : RecyclerView.ViewHolder(binding.root)

    class SectionVH(val binding: ItemDrawerSectionBinding) : RecyclerView.ViewHolder(binding.root)

    class NotificationVH(val binding: ItemDrawerNotificationBinding) :
        RecyclerView.ViewHolder(binding.root)

    class WidgetVH(val binding: ItemDrawerWidgetBinding) : RecyclerView.ViewHolder(binding.root)

    class WebResultVH(val binding: ItemDrawerSearchResultBinding) :
        RecyclerView.ViewHolder(binding.root)

    class PageVH(val binding: ItemDrawerPageBinding) : RecyclerView.ViewHolder(binding.root)

    class SettingVH(val binding: ItemDrawerSearchResultBinding) :
        RecyclerView.ViewHolder(binding.root)

    class InnerGroupAdapter(
        private val onLaunch: (ComponentName) -> Unit,
        private val allowDragToDesktop: () -> Boolean,
        private val onShowMenu: ((DrawerAppEntry, View, () -> Boolean) -> Boolean)? = null,
    ) : ListAdapter<DrawerAppEntry, AppVH>(object : DiffUtil.ItemCallback<DrawerAppEntry>() {
        override fun areItemsTheSame(old: DrawerAppEntry, new: DrawerAppEntry) = old.component == new.component
        override fun areContentsTheSame(old: DrawerAppEntry, new: DrawerAppEntry) = old.label == new.label && old.icon === new.icon
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppVH {
            return AppVH(ItemDrawerAppBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: AppVH, position: Int) {
            val e = getItem(position)
            holder.binding.drawerLabel.text = e.label
            holder.binding.drawerLabel.visibility =
                if (PrismSettings.getShowDrawerLabels()) View.VISIBLE else View.GONE
            val context = holder.itemView.context
            holder.boundComponent = e.component
            // Simple generic rendering for inner group nodes
            val pack = PrismSettings.getIconPackPackage()
            val themed = if (pack.isNotEmpty()) {
                IconPackEngine.getIconPackDrawable(context, e.component, pack)
            } else null
            if (themed != null) {
                holder.binding.drawerIcon.setImageDrawable(themed)
            } else {
                holder.bindIcon(e)
            }
            holder.binding.iconWrapper.background = ThemeSkin.glowDrawable(
                context,
                IosUi.mode(context).shape.card.toFloat(),
                2f,
            )
            holder.itemView.setOnClickListener { onLaunch(e.component) }
            val startDrag = {
                startDrawerAppDrag(
                    holder.itemView,
                    holder.binding.drawerIcon,
                    e,
                    allowDragToDesktop,
                )
            }
            val handoff = (context as? android.app.Activity)?.let { activity ->
                MenuDragHandoff(activity, startDrag).also { holder.handoff = it }
            }
            holder.itemView.setOnTouchListener(handoff)
            holder.itemView.setOnLongClickListener {
                if (onShowMenu?.invoke(e, holder.itemView, startDrag) == true) {
                    handoff?.arm()
                    holder.itemView.parent?.requestDisallowInterceptTouchEvent(true)
                    return@setOnLongClickListener true
                }
                startDrag()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Drag helpers
// ---------------------------------------------------------------------------

/**
 * The drawer's old long-press drag, now invoked by the menu when the finger moves.
 *
 * The destination check is the page switch the drawer has always performed on a drag: it moves the
 * pager to a desktop page before the drag begins, so the drop lands on a page rather than on the
 * drawer itself. Returning false means there was no desktop page to accept the icon.
 */
private fun startDrawerAppDrag(
    owner: View,
    shadowView: View,
    entry: DrawerAppEntry,
    allowDragToDesktop: () -> Boolean,
): Boolean {
    if (!allowDragToDesktop()) return false
    val clip = ClipData.newPlainText("prism_app", entry.component.flattenToString())
    val shadow = View.DragShadowBuilder(shadowView)
    return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
        owner.startDragAndDrop(clip, shadow, entry.component, View.DRAG_FLAG_GLOBAL)
    } else {
        @Suppress("DEPRECATION")
        owner.startDrag(clip, shadow, entry.component, 0)
        true
    }
}

// ---------------------------------------------------------------------------
// PackageManager helpers
// ---------------------------------------------------------------------------

fun loadLauncherApps(pm: PackageManager): List<DrawerAppEntry> {
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
        addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    }
    val list = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(intent, 0)
    }
    // Labels come from the cache and icons are left to the adapter: decoding one icon per app here
    // is what made the drawer take a visible pause before it had anything to show. See
    // [AppIconCache] for the split.
    return list
        .mapNotNull { AppIconCache.entryFor(pm, it) }
        .sortedBy { it.label.lowercase() }
}

fun groupDrawerApps(apps: List<DrawerAppEntry>): List<DrawerItem> {
    val result = mutableListOf<DrawerItem>()
    val remainingApps = apps.toMutableList()

    // 1. Group by Explicit Category if mapped >= 2 instances
    val categories = remainingApps.groupBy { it.category }
    for ((cat, catApps) in categories) {
        if (cat != ApplicationInfo.CATEGORY_UNDEFINED && catApps.size >= 2) {
            val title = when (cat) {
                ApplicationInfo.CATEGORY_GAME -> "Games"
                ApplicationInfo.CATEGORY_AUDIO -> "Audio & Music"
                ApplicationInfo.CATEGORY_VIDEO -> "Video"
                ApplicationInfo.CATEGORY_IMAGE -> "Photography"
                ApplicationInfo.CATEGORY_SOCIAL -> "Social"
                ApplicationInfo.CATEGORY_NEWS -> "News"
                ApplicationInfo.CATEGORY_MAPS -> "Maps & Navigation"
                ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
                else -> "Applications"
            }
            result.add(DrawerItem.Group(title, catApps))
            remainingApps.removeAll(catApps)
        }
    }

    // 2. Group by Developer (first two namespaces: e.g. com.google, com.microsoft)
    val devGroups = remainingApps.groupBy {
        val parts = it.component.packageName.split(".")
        if (parts.size >= 2) "${parts[0]}.${parts[1]}" else it.component.packageName
    }
    for ((dev, devApps) in devGroups) {
        if (devApps.size >= 3) {
            val friendlyName = dev.split(".").lastOrNull()?.replaceFirstChar { it.uppercase() } ?: "Developer"
            result.add(DrawerItem.Group("$friendlyName Collection", devApps))
            remainingApps.removeAll(devApps)
        }
    }

    // 3. Add remaining apps generically
    result.addAll(remainingApps.map { DrawerItem.App(it) })
    return result
}
