package com.medram.aurelserver.diagnostics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import com.medram.aurelserver.AppTheme
import com.medram.aurelserver.settings.SpecLine
import com.medram.aurelserver.ui.F
import com.medram.aurelserver.ui.Widgets
import com.medram.aurelserver.ui.design.Jx
import com.medram.aurelserver.ui.design.JxTheme
import com.medram.aurelserver.ui.design.PillButton
import com.medram.aurelserver.ui.design.PillStyle
import com.medram.aurelserver.ui.design.tr
import com.termux.R
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * A bug report for GitHub: what the phone and the app are, the log when there is one, and the form filled in with it.
 */
object BugReportHelper {

    const val GITHUB_REPO_URL = "https://github.com/MedRAM-RAM/Aurel"
    const val GITHUB_NEW_ISSUE_URL = "https://github.com/MedRAM-RAM/Aurel/issues/new"
    const val MAX_SAFE_URL_LENGTH = 1800

    data class DeviceInfo(
        val manufacturer: String,
        val model: String,
        val androidVersion: String,
        val apiLevel: Int,
        val versionName: String,
        val versionCode: Long,
        val architecture: String
    )

    @Suppress("DEPRECATION")
    @JvmStatic
    fun collectDeviceInfo(context: Context?): DeviceInfo {
        val manufacturer = Build.MANUFACTURER?.takeIf { it.isNotBlank() } ?: "unknown"
        val model = Build.MODEL?.takeIf { it.isNotBlank() } ?: "unknown"
        val androidVersion = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: "unknown"
        val apiLevel = Build.VERSION.SDK_INT

        val architecture = when {
            Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.isNotEmpty() && !Build.SUPPORTED_ABIS[0].isNullOrBlank() -> {
                Build.SUPPORTED_ABIS[0]
            }
            !Build.CPU_ABI.isNullOrBlank() -> Build.CPU_ABI
            else -> "unknown"
        }

        var versionName = "unknown"
        var versionCode: Long = -1

        if (context != null) {
            try {
                val pi: PackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                versionName = pi.versionName?.takeIf { it.isNotBlank() } ?: "unknown"
                versionCode = PackageInfoCompat.getLongVersionCode(pi)
            } catch (_: Throwable) {
                versionName = com.termux.BuildConfig.VERSION_NAME
                versionCode = com.termux.BuildConfig.VERSION_CODE.toLong()
            }
        } else {
            versionName = com.termux.BuildConfig.VERSION_NAME
            versionCode = com.termux.BuildConfig.VERSION_CODE.toLong()
        }

        return DeviceInfo(
            manufacturer = manufacturer,
            model = model,
            androidVersion = androidVersion,
            apiLevel = apiLevel,
            versionName = versionName,
            versionCode = versionCode,
            architecture = architecture
        )
    }

    @JvmStatic
    fun formatDeviceInfoMarkdown(info: DeviceInfo): String {
        return buildString {
            append("## Device Information\n")
            append("- Manufacturer: ").append(info.manufacturer).append("\n")
            append("- Model: ").append(info.model).append("\n")
            append("- Android Version: ").append(info.androidVersion).append("\n")
            append("- API Level: ").append(info.apiLevel).append("\n")
            append("- Aurel Server Version: ").append(info.versionName).append("\n")
            append("- Version Code: ").append(info.versionCode).append("\n")
            append("- Architecture: ").append(info.architecture)
        }
    }

    @JvmStatic
    fun buildBugReportMarkdown(
        context: Context?,
        problemDescription: String? = null,
        logExcerpt: String? = null
    ): String {
        val info = collectDeviceInfo(context)
        val devSection = formatDeviceInfoMarkdown(info)

        val problem = if (!problemDescription.isNullOrBlank()) {
            problemDescription.trim()
        } else {
            "Describe what went wrong."
        }

        val logs = if (!logExcerpt.isNullOrBlank()) {
            "```text\n${logExcerpt.trim()}\n```"
        } else {
            "Attach if available."
        }

        return buildString {
            append("## Problem\n")
            append(problem).append("\n\n")
            append("## Steps to Reproduce\n")
            append("1.\n2.\n3.\n\n")
            append("## Expected vs Actual Behavior\n")
            append("What did you expect, and what happened?\n\n")
            append(devSection).append("\n\n")
            append("## Logs / Screenshots\n")
            append(logs).append("\n\n")
            append("## Additional Information\n")
            append("Anything else?")
        }
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    }

    private fun buildUrlWithParams(baseUrl: String, params: Map<String, String>): String {
        val sb = StringBuilder(baseUrl)
        var first = true
        for ((k, v) in params) {
            if (first) {
                sb.append("?")
                first = false
            } else {
                sb.append("&")
            }
            sb.append(urlEncode(k)).append("=").append(urlEncode(v))
        }
        return sb.toString()
    }

    @JvmStatic
    fun buildGitHubIssueUrl(
        context: Context?,
        title: String? = null,
        logExcerpt: String? = null
    ): String {
        val issueTitle = if (!title.isNullOrBlank()) {
            if (title.startsWith("[BUG]")) title.trim() else "[BUG] ${title.trim()}"
        } else {
            "[BUG] "
        }

        val fullReport = buildBugReportMarkdown(context, null, logExcerpt)

        // URL length safeguard: if full report exceeds safe browser GET parameter size,
        // use a concise reference pointing to clipboard
        val bodyForUrl = if (fullReport.length > 800 && !logExcerpt.isNullOrBlank()) {
            buildBugReportMarkdown(
                context,
                null,
                "[Full diagnostic log attached to system clipboard - paste here]"
            )
        } else {
            fullReport
        }

        val params = linkedMapOf(
            "template" to "bug_report.md",
            "labels" to "bug",
            "title" to issueTitle,
            "body" to bodyForUrl
        )

        val fullUrl = buildUrlWithParams(GITHUB_NEW_ISSUE_URL, params)

        return if (fullUrl.length > MAX_SAFE_URL_LENGTH) {
            val minimalBody = buildBugReportMarkdown(context, null, null)
            val minParams = linkedMapOf(
                "template" to "bug_report.md",
                "labels" to "bug",
                "title" to issueTitle,
                "body" to minimalBody
            )
            buildUrlWithParams(GITHUB_NEW_ISSUE_URL, minParams)
        } else {
            fullUrl
        }
    }

    /**
     * Shows what the report holds, then opens GitHub's form with it. Nothing is sent before the person sends it there.
     * A log does not fit in the address of the form: the whole report is copied as well, to be pasted.
     */
    @JvmStatic
    fun openBugReportFlow(activity: Activity, customTitle: String? = null, logExcerpt: String? = null) {
        val info = collectDeviceInfo(activity)
        val report = buildBugReportMarkdown(activity, null, logExcerpt)
        val withLog = !logExcerpt.isNullOrBlank()
        val content = ComposeView(activity).apply {
            setContent {
                JxTheme {
                    Column(Modifier.fillMaxWidth()) {
                        Text(tr("GitHub opens with a form that already holds this. Nothing is sent before you send it there."), color = Jx.text2, fontSize = 14.sp)
                        Spacer(Modifier.height(8.dp))
                        SpecLine("Phone", "${info.manufacturer} ${info.model}")
                        SpecLine("Processor", info.architecture)
                        SpecLine("Android", info.androidVersion)
                        SpecLine("Version", "${info.versionName} (${info.versionCode})")
                        if (withLog) Text(tr("The log is too long for the form. It is copied when GitHub opens: paste it there under Logs."),
                            color = Jx.text2, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                        PillButton(tr("Copy the report"), { Widgets.copy(activity, "Aurel Server report", report) }, Modifier.padding(top = 8.dp),
                            style = PillStyle.TEXT, icon = R.drawable.ic_copy)
                    }
                }
            }
        }
        Widgets.dialog(activity, F.tr("Report it on GitHub"), null, content, F.tr("Open GitHub"), AppTheme.accent(), {
            if (withLog) Widgets.copy(activity, "Aurel Server report", report)
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(buildGitHubIssueUrl(activity, customTitle, logExcerpt))))
            } catch (_: Throwable) {
                Widgets.copy(activity, "Aurel Server report", report)
                Toast.makeText(activity, F.tf("This phone has no browser. The report is copied: paste it at {0}.", GITHUB_ISSUES), Toast.LENGTH_LONG).show()
            }
        }, F.tr("Cancel"), null)
    }

    private const val GITHUB_ISSUES = "github.com/MedRAM-RAM/Aurel/issues"
}
