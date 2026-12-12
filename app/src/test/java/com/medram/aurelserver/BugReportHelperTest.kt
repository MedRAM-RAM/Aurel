package com.medram.aurelserver

import com.medram.aurelserver.diagnostics.BugReportHelper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BugReportHelperTest {

    private fun deviceInfo(manufacturer: String, model: String, android: String, api: Int, arch: String) =
        BugReportHelper.DeviceInfo(manufacturer, model, android, api, "1.4.10-beta.2", 101418L, arch)

    @Test
    fun collectDeviceInfoWithNullContext() {
        val info = BugReportHelper.collectDeviceInfo(null)
        assertNotNull("DeviceInfo must not be null", info)
        assertNotNull("Manufacturer must not be null", info.manufacturer)
        assertNotNull("Model must not be null", info.model)
        assertNotNull("Android version must not be null", info.androidVersion)
        assertNotNull("Architecture must not be null", info.architecture)
        assertNotNull("Version name must not be null", info.versionName)
    }

    @Test
    fun formatDeviceInfoMarkdown() {
        val md = BugReportHelper.formatDeviceInfoMarkdown(deviceInfo("vivo", "I2219", "16", 36, "arm64-v8a"))
        listOf(
            "## Device Information",
            "- Manufacturer: vivo",
            "- Model: I2219",
            "- Android Version: 16",
            "- API Level: 36",
            "- Aurel Server Version: 1.4.10-beta.2",
            "- Version Code: 101418",
            "- Architecture: arm64-v8a",
        ).forEach { assertTrue(it, md.contains(it)) }
    }

    @Test
    fun buildBugReportMarkdownSections() {
        val report = BugReportHelper.buildBugReportMarkdown(null, "Server unexpected exit", "sample stack trace log")
        listOf(
            "## Problem",
            "Server unexpected exit",
            "## Steps to Reproduce",
            "1.",
            "## Expected vs Actual Behavior",
            "## Device Information",
            "## Logs / Screenshots",
            "sample stack trace log",
            "## Additional Information",
        ).forEach { assertTrue(it, report.contains(it)) }
    }

    @Test
    fun buildGitHubIssueUrlParameters() {
        val url = BugReportHelper.buildGitHubIssueUrl(null, "Crash on Launch", "Exception detail")

        assertTrue(url.startsWith(BugReportHelper.GITHUB_NEW_ISSUE_URL))
        assertTrue(url.contains("template=bug_report.md"))
        assertTrue(url.contains("labels=bug"))
        assertTrue(url.contains("title=%5BBUG%5D%20Crash%20on%20Launch") || url.contains("title=%5BBUG%5D+Crash+on+Launch"))
        assertTrue(url.contains("body="))
        assertTrue("Generated URL length must be within safe boundary", url.length <= BugReportHelper.MAX_SAFE_URL_LENGTH)
    }

    @Test
    fun buildGitHubIssueUrlLongLogsTruncationSafeguard() {
        val bigLog = buildString {
            repeat(300) { append("DEBUG line ").append(it).append(": system stack trace frame details here\n") }
        }

        val url = BugReportHelper.buildGitHubIssueUrl(null, "Heavy Crash", bigLog)
        assertTrue(url.startsWith(BugReportHelper.GITHUB_NEW_ISSUE_URL))
        assertTrue("URL must stay short even with massive logs", url.length <= BugReportHelper.MAX_SAFE_URL_LENGTH)
    }

    @Test
    fun buildGitHubIssueUrlSafelyEncodesSpecialCharacters() {
        val url = BugReportHelper.buildGitHubIssueUrl(
            null,
            "Crash & Fail: <NullPointerException> #42",
            "Line 1 & 2\nLine 3 = [error: 'failed' + \"retry\"]",
        )
        assertFalse("URL must not contain raw unencoded ampersands in param values", url.contains(" & "))
        assertFalse("URL must not contain raw unencoded angle brackets", url.contains("<NullPointerException>"))
        assertTrue(url.contains("template=bug_report.md"))
        assertTrue(url.contains("labels=bug"))
    }

    @Test
    fun deviceInformationSafeFromSensitiveData() {
        val md = BugReportHelper.formatDeviceInfoMarkdown(BugReportHelper.collectDeviceInfo(null)).lowercase()

        listOf("password", "token", "imei", "credential").forEach {
            assertFalse("Report must not contain $it", md.contains(it))
        }
    }

    @Test
    fun unknownArchitectureFallback() {
        val md = BugReportHelper.formatDeviceInfoMarkdown(deviceInfo("Generic", "VirtualDevice", "15", 35, "unknown"))
        assertTrue("Must render unknown architecture when detection fails", md.contains("- Architecture: unknown"))
    }
}
