package com.medram.aurelserver.ui.services

import android.app.Activity
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.UiKit
import com.medram.aurelserver.gateway.AurelGateway
import com.medram.aurelserver.services.MediaServiceManager
import com.medram.aurelserver.services.Ports
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.ServiceLooks
import com.medram.aurelserver.ui.Widgets

/** The port of a service: says when one moved by itself and why, and lets the user give it another number at once. */
object PortDialog {
    private fun title(key: String): String = when (key) {
        Ports.GATEWAY -> F.tr("Watch links")
        Ports.QBITTORRENT, Ports.TRANSMISSION -> F.tr(ServiceLooks.title(Ports.TRANSMISSION))
        else -> F.tr(ServiceLooks.title(key))
    }

    /** Asks for a port for [key] (a key of [Ports]); [typed] and [problem] come from a number that was refused. */
    fun ask(act: Activity, key: String, typed: String? = null, problem: String? = null, onChanged: () -> Unit = {}) {
        val field = UiKit.input(act, null).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(5))
            textDirection = View.TEXT_DIRECTION_LTR
            contentDescription = F.tr("Port")
            setText(typed ?: (Ports.next(key) ?: Ports.of(key)).toString())
            setSelection(text.length)
        }
        val content = UiKit.column(act)
        content.addView(UiKit.body(act, F.tf("It uses port {0} now. It restarts on the new one, and the other services are linked to it by themselves.", Ports.of(key))))
        content.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = UiKit.dp(act, 12f) })
        if (problem != null) content.addView(UiKit.text(act, F.tr(problem), 14f, AppTheme.danger(), UiKit.MEDIUM), LinearLayout.LayoutParams(-1, -2).apply { topMargin = UiKit.dp(act, 8f) })
        Widgets.dialog(act, F.tr("Change the port"), title(key), content, F.tr("Use this port"), AppTheme.accent(), {
            val text = field.text.toString()
            val refused = Ports.refusal(key, text.toIntOrNull())
            when {
                refused != null -> ask(act, key, text, refused, onChanged)
                text.toInt() != Ports.of(key) -> {
                    apply(act, key, text.toInt())
                    onChanged()
                }
            }
        }, F.tr("Cancel"), null)
    }

    private fun apply(act: Activity, key: String, port: Int) {
        if (key == Ports.GATEWAY) {
            Ports.set(key, port)
            val app = act.applicationContext
            val on = AurelGateway.isRunning
            Thread({
                AurelGateway.stop()
                if (on) {
                    AurelGateway.start(app)
                    AurelGateway.warmUp(app)
                }
            }, "gateway-port").start()
            return
        }
        MediaServiceManager.getInstance(act).changePort(if (key == Ports.QBITTORRENT) Ports.TRANSMISSION else key, port)
    }

    /** Tells once what moved to another port, with the reason and the way to choose the number. */
    fun tellMoves(act: Activity) {
        val moves = Ports.moves()
        if (moves.isEmpty() || act.isFinishing || act.isDestroyed) return
        Ports.told(moves)
        val lines = moves.map { F.tf("{0}: another app uses port {1}, so it runs on port {2} now.", title(it.key), it.from, it.to) }
        val outside = moves.any { it.key == Ports.JELLYFIN || it.key == Ports.GATEWAY }
        val content = UiKit.column(act)
        (lines + listOfNotNull(if (outside) F.tr("Your other devices need the new address.") else null)).forEachIndexed { i, line ->
            content.addView(UiKit.body(act, line), LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = UiKit.dp(act, 8f) })
        }
        Widgets.dialog(act, F.tr("A port was taken"), null, content, F.tr("OK"), AppTheme.accent(), null,
            F.tr("Change the port"), { ask(act, moves.first().key) })
    }
}
