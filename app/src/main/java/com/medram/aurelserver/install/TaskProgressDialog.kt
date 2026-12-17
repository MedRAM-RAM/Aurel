package com.medram.aurelserver.install

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.I18n
import com.medram.aurelserver.UiKit
import java.util.concurrent.atomic.AtomicBoolean

/** What a long task reports to; the installer talks to this, not to a dialog. Calls come from any thread. */
interface InstallProgress {
    val isCancelled: Boolean
    fun setTitle(title: String)
    fun setMessage(msg: String)
    fun setProgress(pct: Int)
    fun setStep(stepDescription: String?, stats: String?)
    fun updateDownloadProgress(stepDescription: String?, currentBytes: Long, totalBytes: Long, speedKbps: Double)
}

/**
 * Modal progress card (title, message, bar, byte counts / speed, optional cancel). Every setter can be called from
 * any thread: it is posted to the UI thread.
 */
class TaskProgressDialog private constructor(
    private val act: Activity,
    private val dialog: Dialog,
    private val titleTv: TextView,
    private val messageTv: TextView,
    private val progressBar: ProgressBar,
    private val statsTv: TextView,
    private val pctTv: TextView,
    private val cancelBtn: TextView?,
    private val track: Boolean = false,
) : InstallProgress {
    private val cancelled = AtomicBoolean(false)
    private var onCancelListener: Runnable? = null

    init {
        cancelBtn?.setOnClickListener { cancel() }
        if (track) InstallTracker.begin(titleTv.text.toString(), Runnable { cancel() })
    }

    private fun ui(block: () -> Unit) = act.runOnUiThread(block)

    fun setOnCancelListener(listener: Runnable?) {
        onCancelListener = listener
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        ui {
            messageTv.text = I18n.tr("Cancelling...")
            statsTv.text = ""
            cancelBtn?.isEnabled = false
            cancelBtn?.alpha = 0.3f
        }
        runCatching { onCancelListener?.run() }
    }

    override val isCancelled: Boolean get() = cancelled.get()

    override fun setTitle(title: String) = ui {
        titleTv.text = title
        if (track) InstallTracker.update(title = title)
    }

    override fun setMessage(msg: String) = ui {
        if (isCancelled) return@ui
        messageTv.text = msg
        if (track) InstallTracker.update(message = msg)
    }

    override fun setProgress(pct: Int) = ui {
        if (isCancelled) return@ui
        progressBar.isIndeterminate = false
        progressBar.progress = pct
        pctTv.text = "$pct%"
        if (track) InstallTracker.update(percent = pct)
    }

    fun setIndeterminate(indeterminate: Boolean) = ui { if (!isCancelled) progressBar.isIndeterminate = indeterminate }

    override fun setStep(stepDescription: String?, stats: String?) = ui {
        if (isCancelled) return@ui
        if (stepDescription != null) messageTv.text = stepDescription
        if (stats != null) statsTv.text = stats
        progressBar.isIndeterminate = true
        pctTv.text = ""
        if (track && stepDescription != null) InstallTracker.update(message = stepDescription)
    }

    override fun updateDownloadProgress(stepDescription: String?, currentBytes: Long, totalBytes: Long, speedKbps: Double) = ui {
        if (isCancelled) return@ui
        if (stepDescription != null) messageTv.text = stepDescription
        if (totalBytes > 0) {
            val pct = (currentBytes * 100 / totalBytes).coerceIn(0, 100).toInt()
            progressBar.isIndeterminate = false
            progressBar.progress = pct
            statsTv.text = Downloader.formatBytes(currentBytes) + " / " + Downloader.formatBytes(totalBytes) +
                " • " + Downloader.formatSpeed(speedKbps)
            var eta = ""
            if (speedKbps > 5.0) {
                val sec = ((totalBytes - currentBytes).coerceAtLeast(0) / 1024.0 / speedKbps).toLong()
                eta = if (sec < 60) " (${sec}s)" else " (${sec / 60}m ${sec % 60}s)"
            }
            pctTv.text = "$pct%$eta"
            if (track) InstallTracker.update(message = stepDescription, percent = pct)
        } else {
            progressBar.isIndeterminate = true
            statsTv.text = Downloader.formatBytes(currentBytes) +
                if (speedKbps > 0) " • " + Downloader.formatSpeed(speedKbps) else ""
            pctTv.text = I18n.tr("Downloading...")
        }
    }

    /** Closes the card for good: the task is over (finished, failed or cancelled). */
    fun dismiss() = ui {
        if (track) InstallTracker.end()
        if (dialog.isShowing) runCatching { dialog.dismiss() }
    }

    /** Hides the card but lets the task run on; the top bar keeps showing it. */
    fun hide() = ui {
        if (dialog.isShowing) runCatching { dialog.dismiss() }
    }

    companion object {
        @JvmStatic
        @JvmOverloads
        fun show(act: Activity, title: String, initialMessage: String, cancellable: Boolean = true, hideable: Boolean = false): TaskProgressDialog {
            val d = androidx.activity.ComponentDialog(act)
            d.requestWindowFeature(Window.FEATURE_NO_TITLE)
            d.setCancelable(false)
            val dp = { v: Int -> UiKit.dp(act, v.toFloat()) }

            val root = UiKit.column(act)
            root.setPadding(dp(20), dp(18), dp(20), dp(18))
            root.background = UiKit.shape(act, AppTheme.card(), AppTheme.outline(), UiKit.R_CARD)

            val titleRow = UiKit.row(act)
            val titleTv = UiKit.title(act, title)
            titleRow.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))
            var cancelBtn: TextView? = null
            var hideBtn: TextView? = null
            if (hideable) {
                hideBtn = UiKit.text(act, "—", 16f, AppTheme.textSecondary(), UiKit.MEDIUM).apply {
                    gravity = Gravity.CENTER
                    contentDescription = I18n.tr("Continue in the background")
                    background = UiKit.rowRipple(act)
                    isClickable = true
                    isFocusable = true
                }
                titleRow.addView(hideBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
            }
            if (cancellable) {
                cancelBtn = UiKit.text(act, "✕", 16f, AppTheme.textSecondary(), UiKit.MEDIUM).apply {
                    gravity = Gravity.CENTER
                    contentDescription = I18n.tr("Cancel")
                    background = UiKit.rowRipple(act)
                    isClickable = true
                    isFocusable = true
                }
                titleRow.addView(cancelBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
            }
            root.addView(titleRow)

            val msgTv = UiKit.body(act, initialMessage)
            msgTv.setPadding(0, dp(6), 0, dp(14))
            root.addView(msgTv)

            val pb = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
                isIndeterminate = false
                progressTintList = ColorStateList.valueOf(AppTheme.accent())
                indeterminateTintList = ColorStateList.valueOf(AppTheme.accent())
            }
            root.addView(pb, LinearLayout.LayoutParams(-1, dp(6)))

            val footer = UiKit.row(act)
            footer.setPadding(0, dp(8), 0, 0)
            // byte counts / speeds are machine values: monospace keeps the digits from jumping around
            val statsTv = UiKit.text(act, "", 11f, AppTheme.textMuted(), Typeface.MONOSPACE)
            footer.addView(statsTv, LinearLayout.LayoutParams(0, -2, 1f))
            val pctTv = UiKit.text(act, "0%", 11f, AppTheme.textSecondary(), UiKit.MEDIUM)
            pctTv.gravity = Gravity.END
            footer.addView(pctTv, LinearLayout.LayoutParams(-2, -2))
            root.addView(footer)
            if (hideable) {
                root.addView(UiKit.caption(act, "You can hide this card with the dash: the install goes on in the background and shows at the top.")
                    .apply { setPadding(0, dp(8), 0, 0) })
            }

            d.setContentView(I18n.attach(root))
            d.window?.let { w ->
                w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                w.setDimAmount(if (AppTheme.isDark()) 0.85f else 0.5f)
                val lp = WindowManager.LayoutParams()
                lp.copyFrom(w.attributes)
                lp.width = (act.resources.displayMetrics.widthPixels * 0.90f).toInt()
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT
                w.attributes = lp
            }
            if (!act.isFinishing && !act.isDestroyed) {
                try {
                    d.show()
                } catch (t: Throwable) {
                    Log.w("TaskProgressDialog", "show failed: " + t.message)
                }
            }
            val result = TaskProgressDialog(act, d, titleTv, msgTv, pb, statsTv, pctTv, cancelBtn, hideable)
            hideBtn?.setOnClickListener { result.hide() }
            return result
        }
    }
}
