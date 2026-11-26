package com.prism.launcher

import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.prism.launcher.nora.IosUi
import kotlin.math.roundToInt

/**
 * The app drawer in a transparent floating window.
 *
 * Double-pressing Home opens this over the app that is already in front, rather than switching
 * the launcher's pager to the drawer slot. It is an ordinary Activity with a floating window:
 * freeform is not advertised on many phones and would replace the app with the launcher task,
 * which made this gesture look like a Home press.
 *
 * The window is a thin host around [DrawerPageView] on purpose. The drawer's search, grouping,
 * icons and long-press behaviour are the launcher's own, so the popup cannot drift away from the
 * page.
 */
class DrawerPopupActivity : PrismBaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val drawer = DrawerPageView(
            this,
            onLaunch = { component -> launchApp(component) },
            // A popup has no desktop behind it to drop an icon onto.
            allowDragToDesktop = { false },
        ).apply {
            onOpenPage = { entry, _ -> openPage(entry) }
        }

        // The drawer's own root is transparent because it normally sits on a launcher page.
        // In a floating window that leaves every label competing with the app underneath, so the
        // window gets one opaque, rounded card behind the drawer. It is still only the window's
        // bounds that are visible; the surrounding area remains transparent.
        val frame = FrameLayout(this).apply {
            val density = resources.displayMetrics.density
            background = GradientDrawable().apply {
                cornerRadius = 26f * density
                setColor(IosUi.cardBackground(this@DrawerPopupActivity))
                setStroke((1f * density).roundToInt(), IosUi.separator(this@DrawerPopupActivity))
            }
            clipToOutline = true
        }
        frame.addView(
            drawer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(frame)
        configurePopupWindow(frame)
    }

    private fun configurePopupWindow(content: ViewGroup) {
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0f)
        window.setGravity(Gravity.CENTER)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val density = resources.displayMetrics.density
        val width = (resources.displayMetrics.widthPixels * 0.88f).toInt()
            .coerceAtMost((760f * density).toInt())
            .coerceAtLeast((320f * density).toInt())
        val height = (resources.displayMetrics.heightPixels * 0.86f).toInt()
            .coerceAtLeast((420f * density).toInt())
        window.setLayout(width, height)

        window.decorView.setBackgroundColor(Color.TRANSPARENT)
        // The double-tap that opens this window can still have a pointer in flight. Enabling
        // outside-to-dismiss immediately made some openings look like they closed themselves.
        window.decorView.postDelayed({ if (!isFinishing) setFinishOnTouchOutside(true) }, 500L)
        PopupFrame.install(this, content)
    }

    private fun launchApp(component: ComponentName) {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            this.component = component
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(
                this,
                "Could not open ${component.packageName}",
                Toast.LENGTH_SHORT,
            ).show()
        }
        finish()
    }

    /**
     * A page row was tapped. The launcher owns the pager, so the popup hands the key over and
     * closes: trying to build a second copy of a page here would make the two disagree about
     * which slot it lives in.
     */
    private fun openPage(entry: PrismPageEntry) {
        val intent = Intent(this, LauncherActivity::class.java).apply {
            action = LauncherActivity.ACTION_OPEN_PAGE
            putExtra(LauncherActivity.EXTRA_PAGE_KEY, entry.key)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Could not open ${entry.label}", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
