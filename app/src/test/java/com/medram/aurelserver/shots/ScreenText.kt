package com.medram.aurelserver.shots

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.robolectric.Shadows

/** Reads what a screen says and presses its buttons, in Views and in Compose (through the semantics a screen reader uses). */
object ScreenText {
    /** Every text on the screen, also the names of icon buttons. */
    fun of(root: View): List<String> {
        val out = ArrayList<String>()
        fun node(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
            n.config.getOrNull(SemanticsProperties.EditableText)?.let { out.add(it.text) }
            n.config.getOrNull(SemanticsProperties.ContentDescription)?.let { out.addAll(it) }
            n.children.forEach { node(it) }
        }
        views(root).forEach { v ->
            if (v is RootForTest) node(v.semanticsOwner.unmergedRootSemanticsNode)
            if (v is TextView) {
                out.add(v.text.toString())
                if (v.text.isEmpty()) v.hint?.let { out.add(it.toString()) }
            }
            v.contentDescription?.let { out.add(it.toString()) }
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun has(root: View, text: String) = of(root).any { text in it }

    /** Presses the first (or [last]) button, tab or row that says [text]. */
    fun press(root: View, text: String, last: Boolean = false) {
        fun node(n: SemanticsNode): Boolean {
            if ((if (last) n.children.asReversed() else n.children).any { node(it) }) return true
            val click = n.config.getOrNull(SemanticsActions.OnClick)?.action ?: return false
            val says = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            return says.any { text in it } && n.config.getOrNull(SemanticsProperties.Disabled) == null && click()
        }
        val done = views(root).any { v ->
            (v is RootForTest && node(v.semanticsOwner.rootSemanticsNode)) ||
                (v.isClickable && (text in v.contentDescription?.toString().orEmpty() || (v is TextView && text in v.text)) && v.performClick())
        }
        check(done) { "Nothing to press says \"$text\". On the screen: ${of(root)}" }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun views(v: View): Sequence<View> = sequence {
        if (v.visibility != View.VISIBLE) return@sequence
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }
}
