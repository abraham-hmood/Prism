package com.prism.launcher

import android.app.Application
import android.content.*
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.*
import com.prism.launcher.nora.IosUi
import com.prism.launcher.theme.PrismDialogs
import java.util.function.BiFunction

object AndroidMods {
    const val ACTION="com.prism.launcher.action.MOD"
    const val CLASS="com.prism.launcher.MOD_CLASS"
    data class Item(val entry:PrismMods.Entry,val activity:android.content.pm.ResolveInfo)

    @Suppress("DEPRECATION","UNCHECKED_CAST")
    fun discover(ctx:Context):List<Item> {
        val pm=ctx.packageManager
        return pm.queryIntentActivities(Intent(ACTION),PackageManager.GET_META_DATA).mapNotNull { match ->
            runCatching {
                val a=match.activityInfo ?: return@mapNotNull null
                if(!a.exported || !a.enabled || !a.applicationInfo.enabled) return@mapNotNull null
                val cls=a.metaData?.getString(CLASS)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val pkg=a.packageName
                val info=pm.getPackageInfo(pkg,0)
                val apk=a.applicationInfo.sourceDir
                val revision="$apk/"+info.firstInstallTime+"/"+info.lastUpdateTime
                val entry=PrismMods.Entry("$pkg/$cls",match.loadLabel(pm).toString(),revision) {
                    val current=pm.getPackageInfo(pkg,0)
                    check(current.lastUpdateTime==info.lastUpdateTime && current.applicationInfo?.sourceDir==apk) {
                        "Package changed. Refresh Mods."
                    }
                    val loader=dalvik.system.PathClassLoader(apk,AndroidMods::class.java.classLoader)
                    val type=loader.loadClass(cls)
                    check(type.classLoader===loader && BiFunction::class.java.isAssignableFrom(type))
                    type.getDeclaredConstructor().newInstance() as BiFunction<String,Any,Any?>
                }
                Item(entry,match)
            }.getOrNull()
        }.distinctBy { it.entry.id }.sortedBy { it.entry.name.lowercase() }
    }

    fun install(app:Application) {
        fun refresh() = PrismMods.reconcile(discover(app).map { it.entry },app)
        refresh()
        app.registerReceiver(object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent) {
                if(intent.action==Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING,false)) return
                refresh()
            }
        },IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
    }
}

class ModPanel(ctx:Context):ScrollView(ctx) {
    private val mode=IosUi.mode(ctx)
    private fun dp(n:Int)=IosUi.dp(context,n.toFloat())
    private val body=LinearLayout(ctx).apply {
        orientation=LinearLayout.VERTICAL
        val p=dp(mode.density.page)
        setPadding(p,p,p,p)
    }
    init {
        setBackgroundColor(mode.palette.background.toInt())
        addView(body)
    }
    override fun onWindowVisibilityChanged(visibility:Int) {
        super.onWindowVisibilityChanged(visibility)
        if(visibility==VISIBLE) post { if(isAttachedToWindow) refresh() }
    }
    private fun refresh() {
        val items=AndroidMods.discover(context)
        PrismMods.reconcile(items.map { it.entry },context.applicationContext)
        body.removeAllViews()
        body.addView(IosUi.sectionHeader(context,"Installed mods"))
        body.addView(IosUi.sectionFooter(context,if(items.isEmpty())
            "No mods installed. Install a Prism mod app, then come back here to enable it."
            else "Tap a mod to enable or disable it. Reopen affected pages after changes."))
        for(item in items) {
            val e=item.entry
            val active=PrismMods.enabled(e)
            val status=if(active) "Active" else "Inactive"
            val tint=if(active) 0xff219653.toInt() else 0xffdf4040.toInt()
            val row=IosUi.card(context).apply {
                orientation=LinearLayout.HORIZONTAL
                gravity=Gravity.CENTER_VERTICAL
                minimumHeight=dp(72)
                foreground=GradientDrawable().apply {
                    cornerRadius=dp(mode.shape.card).toFloat()
                    setStroke(dp(2),tint)
                }
                contentDescription=e.name+", "+status
                isFocusable=true
                setOnClickListener {
                    if(active) { PrismMods.disable(e); refresh() }
                    else PrismDialogs.Builder(context)
                        .setTitle("Enable "+e.name+"?")
                        .setMessage(e.id+"\n\nThis mod runs inside Prism and can access Prism’s data and permissions. Only enable code you trust.")
                        .setNegativeButton("Cancel",null)
                        .setPositiveButton("Enable") { _,_ ->
                            PrismMods.enable(e,context.applicationContext)
                            refresh()
                        }.show()
                }
            }
            val size=dp((44*mode.density.icons).toInt().coerceIn(28,80))
            row.addView(ImageView(context).apply { setImageDrawable(item.activity.loadIcon(context.packageManager)) },size,size)
            val labels=LinearLayout(context).apply {
                orientation=LinearLayout.VERTICAL
                setPaddingRelative(dp(12),0,0,0)
                addView(TextView(context).apply {
                    text=e.name
                    textSize=17f*mode.typography.scale
                    setTextColor(mode.palette.text.toInt())
                })
                addView(IosUi.sectionFooter(context,status+" · "+e.id.substringBefore('/')+
                    (PrismMods.error(e.id)?.let { "\n"+it } ?: "")))
            }
            row.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
            body.addView(row,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(mode.density.gap) })
        }
        body.addView(IosUi.tintedButton(context,"Refresh").apply { setOnClickListener { refresh() } })
        com.prism.launcher.theme.ThemeSkin.apply(body)
    }
}
