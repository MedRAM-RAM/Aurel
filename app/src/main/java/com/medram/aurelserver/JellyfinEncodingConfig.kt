package com.medram.aurelserver

import android.content.Context
import android.util.Log
import com.termux.shared.termux.TermuxConstants
import java.io.File
import java.nio.charset.StandardCharsets

/** Reads and writes Jellyfin's `encoding.xml` (transcoding options) and remembers the user's choice. */
object JellyfinEncodingConfig {
    private const val TAG = "JellyfinEncodingConfig"
    private const val PREF_NAME = "fishbowl_transcoding"

    const val MODE_AUTO = "auto"
    const val HW_ACCEL_NONE = "none"
    const val HW_ACCEL_MEDIACODEC = "mediacodec"
    const val HW_ACCEL_V4L2M2M = "v4l2m2m"

    class EncodingOptions {
        @JvmField var hardwareAccelerationType: String = HW_ACCEL_NONE
        @JvmField var threadCount: Int = -1 // -1 = Auto
        @JvmField var transcodingTempPath: String = ""
        @JvmField var encoderAppPath: String = ""
        @JvmField var enableHardwareEncoding: Boolean = true
        @JvmField var enableDecodingColorDepth10Hevc: Boolean = true
        @JvmField var enableDecodingColorDepth10Vp9: Boolean = true
        @JvmField var enableDecodingColorDepth10HevcRemux: Boolean = true
        @JvmField var hardwareDecodingCodecs: MutableList<String> = mutableListOf("h264", "hevc", "vp9", "av1")
        @JvmField var allowHevcEncoding: Boolean = false
        @JvmField var allowAv1Encoding: Boolean = false
        @JvmField var enableThrottling: Boolean = false
        @JvmField var throttleDelaySeconds: Int = 180
        @JvmField var downMixAudioBoost: Int = 1
        @JvmField var maxMuxingQueueSize: Int = 2048
        @JvmField var enableSegmentDeletion: Boolean = true
        @JvmField var segmentKeepSeconds: Int = 720
        @JvmField var fallbackFontPath: String? = detectSystemFallbackFont()
        @JvmField var enableFallbackFont: Boolean = !fallbackFontPath.isNullOrEmpty()
        @JvmField var enableSubtitleExtraction: Boolean = true
    }

    @JvmStatic
    fun getEncodingXmlFile(): File {
        val configDir = File(TermuxConstants.TERMUX_HOME_DIR, ".config/jellyfin")
        if (!configDir.exists()) configDir.mkdirs()
        return File(configDir, "encoding.xml")
    }

    @JvmStatic
    fun getDefaultFFmpegPath(): String {
        val prefix = TermuxConstants.TERMUX_PREFIX_DIR
        val optBin = File(prefix, "opt/jellyfin/bin/ffmpeg")
        if (optBin.exists()) return optBin.absolutePath
        val usrBin = File(prefix, "bin/ffmpeg")
        if (usrBin.exists()) return usrBin.absolutePath
        return optBin.absolutePath
    }

    @JvmStatic
    fun getDefaultTranscodePath(): String {
        val cacheDir = File(TermuxConstants.TERMUX_HOME_DIR, ".cache/jellyfin/transcodes")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        return cacheDir.absolutePath
    }

    @JvmStatic
    @Synchronized
    fun ensureDefaultEncodingXml(context: Context?) {
        val xmlFile = getEncodingXmlFile()
        if (!xmlFile.exists() || xmlFile.length() == 0L) {
            val opts = EncodingOptions()
            opts.encoderAppPath = getDefaultFFmpegPath()
            opts.transcodingTempPath = getDefaultTranscodePath()
            saveEncodingXml(opts)
            Log.i(TAG, "Initialized default encoding.xml with software NEON SIMD transcoding.")
        } else {
            val existing = loadEncodingConfig(context)
            if (existing.fallbackFontPath.isNullOrEmpty()) {
                existing.fallbackFontPath = detectSystemFallbackFont()
                existing.enableFallbackFont = !existing.fallbackFontPath.isNullOrEmpty()
                saveEncodingXml(existing)
                Log.i(TAG, "Updated existing encoding.xml with fallback font: ${existing.fallbackFontPath}")
            }
        }
    }

    @JvmStatic
    @Synchronized
    fun loadEncodingConfig(context: Context?): EncodingOptions {
        val opts = EncodingOptions()
        opts.encoderAppPath = getDefaultFFmpegPath()
        opts.transcodingTempPath = getDefaultTranscodePath()

        val xmlFile = getEncodingXmlFile()
        if (!xmlFile.exists() || xmlFile.length() == 0L) return opts

        try {
            val xml = xmlFile.readText(StandardCharsets.UTF_8)
            fun tag(name: String, fallback: String) = extractTagValue(xml, name, fallback)
            fun flag(name: String, fallback: Boolean) = tag(name, fallback.toString()).toBoolean()

            opts.hardwareAccelerationType = tag("HardwareAccelerationType", HW_ACCEL_NONE)
            tag("EncodingThreadCount", "-1").toIntOrNull()?.let { opts.threadCount = it }
            opts.transcodingTempPath = tag("TranscodingTempPath", opts.transcodingTempPath)
            opts.encoderAppPath = tag("EncoderAppPath", opts.encoderAppPath)
            opts.enableHardwareEncoding = flag("EnableHardwareEncoding", true)
            opts.enableDecodingColorDepth10Hevc = flag("EnableDecodingColorDepth10Hevc", true)
            opts.allowHevcEncoding = flag("AllowHevcEncoding", false)
            opts.allowAv1Encoding = flag("AllowAv1Encoding", false)
            opts.enableThrottling = flag("EnableThrottling", false)
            opts.fallbackFontPath = tag("FallbackFontPath", opts.fallbackFontPath ?: "")
            opts.enableFallbackFont = flag("EnableFallbackFont", opts.enableFallbackFont)
            opts.enableSubtitleExtraction = flag("EnableSubtitleExtraction", true)
            tag("DownMixAudioBoost", "1").toIntOrNull()?.let { opts.downMixAudioBoost = it }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to parse encoding.xml: ${t.message}", t)
        }
        return opts
    }

    @JvmStatic
    @Synchronized
    fun saveEncodingXml(opts: EncodingOptions?): Boolean {
        if (opts == null) return false
        val xmlFile = getEncodingXmlFile()
        val font = opts.fallbackFontPath
        val fontXml = if (!font.isNullOrEmpty()) {
            "  <FallbackFontPath>${escapeXml(font)}</FallbackFontPath>\n" +
                "  <EnableFallbackFont>${opts.enableFallbackFont}</EnableFallbackFont>\n"
        } else {
            "  <FallbackFontPath />\n  <EnableFallbackFont>false</EnableFallbackFont>\n"
        }
        val codecs = opts.hardwareDecodingCodecs.joinToString("") { "    <string>${escapeXml(it)}</string>\n" }
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<EncodingOptions xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\">\n")
            append("  <EncodingThreadCount>${opts.threadCount}</EncodingThreadCount>\n")
            append("  <TranscodingTempPath>${escapeXml(opts.transcodingTempPath)}</TranscodingTempPath>\n")
            append(fontXml)
            append("  <DownMixAudioBoost>${opts.downMixAudioBoost}</DownMixAudioBoost>\n")
            append("  <MaxMuxingQueueSize>${opts.maxMuxingQueueSize}</MaxMuxingQueueSize>\n")
            append("  <EnableThrottling>${opts.enableThrottling}</EnableThrottling>\n")
            append("  <ThrottleDelaySeconds>${opts.throttleDelaySeconds}</ThrottleDelaySeconds>\n")
            append("  <EnableSegmentDeletion>${opts.enableSegmentDeletion}</EnableSegmentDeletion>\n")
            append("  <SegmentKeepSeconds>${opts.segmentKeepSeconds}</SegmentKeepSeconds>\n")
            append("  <HardwareAccelerationType>${escapeXml(opts.hardwareAccelerationType)}</HardwareAccelerationType>\n")
            append("  <EncoderAppPath>${escapeXml(opts.encoderAppPath.ifEmpty { getDefaultFFmpegPath() })}</EncoderAppPath>\n")
            append("  <EnableHardwareEncoding>${opts.enableHardwareEncoding}</EnableHardwareEncoding>\n")
            append("  <EnableDecodingColorDepth10Hevc>${opts.enableDecodingColorDepth10Hevc}</EnableDecodingColorDepth10Hevc>\n")
            append("  <EnableDecodingColorDepth10Vp9>${opts.enableDecodingColorDepth10Vp9}</EnableDecodingColorDepth10Vp9>\n")
            append("  <EnableDecodingColorDepth10HevcRemux>${opts.enableDecodingColorDepth10HevcRemux}</EnableDecodingColorDepth10HevcRemux>\n")
            append("  <HardwareDecodingCodecs>\n$codecs  </HardwareDecodingCodecs>\n")
            append("  <AllowHevcEncoding>${opts.allowHevcEncoding}</AllowHevcEncoding>\n")
            append("  <AllowAv1Encoding>${opts.allowAv1Encoding}</AllowAv1Encoding>\n")
            append("  <EnableSubtitleExtraction>${opts.enableSubtitleExtraction}</EnableSubtitleExtraction>\n")
            append("</EncodingOptions>\n")
        }

        val tempFile = File(xmlFile.parentFile, "encoding.xml.tmp")
        return try {
            tempFile.outputStream().use {
                it.write(xml.toByteArray(StandardCharsets.UTF_8))
                it.flush()
            }
            if (xmlFile.exists()) xmlFile.delete()
            tempFile.renameTo(xmlFile)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to write encoding.xml: ${t.message}", t)
            if (tempFile.exists()) tempFile.delete()
            false
        }
    }

    @JvmStatic
    @Synchronized
    fun updateTranscodingMode(context: Context?, mode: String, threadCount: Int) {
        val opts = loadEncodingConfig(context)
        if (MODE_AUTO.equals(mode, ignoreCase = true)) {
            opts.hardwareAccelerationType = HW_ACCEL_NONE
            opts.threadCount = if (threadCount > 0) threadCount else -1
            opts.enableHardwareEncoding = false
        } else {
            opts.hardwareAccelerationType = mode
            opts.threadCount = threadCount
            opts.enableHardwareEncoding = !HW_ACCEL_NONE.equals(mode, ignoreCase = true)
        }
        saveEncodingXml(opts)
        context?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString("hw_accel_mode", mode)
            ?.putInt("thread_count", threadCount)
            ?.apply()
    }

    @JvmStatic
    fun getSavedMode(context: Context?): String =
        context?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.getString("hw_accel_mode", MODE_AUTO) ?: MODE_AUTO

    @JvmStatic
    fun getSavedThreads(context: Context?): Int =
        context?.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)?.getInt("thread_count", -1) ?: -1

    private fun extractTagValue(xml: String, tag: String, fallback: String): String {
        val open = "<$tag>"
        val start = xml.indexOf(open)
        if (start == -1) return fallback
        val end = xml.indexOf("</$tag>", start + open.length)
        if (end == -1) return fallback
        return xml.substring(start + open.length, end).trim()
    }

    @JvmStatic
    fun detectSystemFallbackFont(): String {
        val candidates = listOf(
            "/system/fonts/Roboto-Regular.ttf",
            "/system/fonts/RobotoFlex-Regular.ttf",
            "/system/fonts/RobotoStatic-Regular.ttf",
            "/system/fonts/NotoSans-Regular.ttf",
            "/system/fonts/DroidSansFallback.ttf",
        )
        for (p in candidates) {
            val f = File(p)
            if (f.exists() && f.canRead()) return f.absolutePath
        }
        return ""
    }

    @JvmStatic
    @Synchronized
    fun updateAudioSubtitleOptions(context: Context?, downMixBoost: Int, extractSubtitles: Boolean) {
        val opts = loadEncodingConfig(context)
        opts.downMixAudioBoost = downMixBoost
        opts.enableSubtitleExtraction = extractSubtitles
        if (opts.fallbackFontPath.isNullOrEmpty()) {
            opts.fallbackFontPath = detectSystemFallbackFont()
            opts.enableFallbackFont = !opts.fallbackFontPath.isNullOrEmpty()
        }
        saveEncodingXml(opts)
    }

    private fun escapeXml(text: String?): String =
        text?.replace("&", "&amp;")?.replace("<", "&lt;")?.replace(">", "&gt;")?.replace("\"", "&quot;")?.replace("'", "&apos;") ?: ""
}
