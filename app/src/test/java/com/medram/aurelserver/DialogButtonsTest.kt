package com.medram.aurelserver

import android.app.Dialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.medram.aurelserver.ui.Widgets
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** However long a dialog's text is and however short the screen, its buttons stay on the screen and whole. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w640dp-h320dp-land-mdpi")
class DialogButtonsTest {
    private val act = Robolectric.buildActivity(AppCompatActivity::class.java).also {
        it.get().setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        it.setup()
    }.get()
    private val long = (1..200).joinToString("\n") { "Line $it of a long text" }

    @Test fun aScrollingTextLeavesRoomForTheButtons() =
        buttonsAreWhole(ScrollView(act).apply { addView(UiKit.body(act, long)) })

    @Test fun aPlainTextScrollsToo() = buttonsAreWhole(UiKit.body(act, long))

    @Test fun aComposeListScrollsToo() = buttonsAreWhole(ComposeView(act).apply { setContent { Column { repeat(40) { Text("Service $it") } } } })

    @Test fun aShortTextKeepsTheDialogSmall() {
        val d = show(UiKit.body(act, "One line"))
        assertTrue("height ${d.window!!.decorView.height}", d.window!!.decorView.height in 100..240)
    }

    private fun show(content: View): Dialog {
        AppTheme.init(act)
        val d = Widgets.dialog(act, "Title", "Subtitle", content, "Keep it", 0, null, "Cancel", null)
        val v = d.window!!.decorView
        val m = act.resources.displayMetrics
        repeat(3) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            v.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.AT_MOST))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        }
        return d
    }

    private fun buttonsAreWhole(content: View) {
        val v = show(content).window!!.decorView
        for (label in listOf("Keep it", "Cancel")) {
            val r = bounds(v, label)
            assertTrue("$label is not on the screen", r != null)
            assertTrue("$label is cut off: $r in ${v.height}", r!!.height >= 36f && r.bottom <= v.height)
        }
    }

    private fun bounds(v: View, label: String): Rect? {
        fun find(n: SemanticsNode): Rect? {
            if (n.config.getOrNull(SemanticsActions.OnClick) != null && n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label })
                return n.boundsInWindow
            return n.children.firstNotNullOfOrNull { find(it) }
        }
        if (v is RootForTest) find(v.semanticsOwner.rootSemanticsNode)?.let { return it }
        return (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { bounds(g.getChildAt(it), label) } }
    }
}
