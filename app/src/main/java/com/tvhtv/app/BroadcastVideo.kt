package com.tvhtv.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaFormat
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.util.Pair
import android.view.Display
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.text.Cue
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Broadcast video pipeline helpers for live Tvheadend DVB / IPTV streams:
 * - Bitstream-level interlaced detection (H.264 SPS frame_mbs_only_flag, MPEG-2 progressive_sequence, HEVC PTL)
 * - Automatic GPU motion-adaptive vertical decomb shader (OpenGL ES 2.0) when interlaced ("1080i" / "576i") is detected
 * - Display HDR capability probing + Window colorMode switching
 * - Automatic hardware HDR->SDR tone mapping (API 31+ KEY_COLOR_TRANSFER_REQUEST)
 * - Broadcast MPEG-TS extraction (non-IDR keyframes + AU detection + DVB/CC/SRT/ASS subtitles)
 */
@UnstableApi
object BroadcastVideo {

    const val HDR_AUTO = 0
    const val HDR_FORCE_SDR = 1
    const val HDR_PREFER_NATIVE = 2

    const val DEINTERLACE_AUTO = 0
    const val DEINTERLACE_GPU = 1
    const val DEINTERLACE_OFF = 2

    const val VIDEO_DECODER_HARDWARE = 0
    const val VIDEO_DECODER_SOFTWARE = 1

    const val AUDIO_DECODER_SOFTWARE = 0
    const val AUDIO_DECODER_HARDWARE = 1

    const val HLG_FIX_OFF = 0
    const val HLG_FIX_AUTO_10BIT = 1
    const val HLG_FIX_EXTENDED = 2

    const val SHARPEN_OFF = 0
    const val SHARPEN_LIGHT = 1
    const val SHARPEN_STANDARD = 2

    fun sharpenStrength(mode: Int): Float = when (mode) {
        SHARPEN_LIGHT -> 0.35f
        SHARPEN_STANDARD -> 0.72f
        else -> 0f
    }

    fun detectBitDepth(format: Format?): Int {
        if (format == null) return 8
        val luma = format.colorInfo?.lumaBitdepth ?: Format.NO_VALUE
        if (luma in 8..16) return luma
        val codecs = format.codecs.orEmpty().lowercase(Locale.ROOT)
        // HEVC Main 10 profile (hev1.2.* / hvc1.2.*) or H.264 High 10 (avc1.6E*) or AV1 Main 10 (av01.*.10)
        if (codecs.startsWith("hev1.2.") || codecs.startsWith("hvc1.2.")
            || codecs.startsWith("avc1.6e") || codecs.contains(".10.")
        ) {
            return 10
        }
        val transfer = format.colorInfo?.colorTransfer
        if (transfer == C.COLOR_TRANSFER_HLG || transfer == C.COLOR_TRANSFER_ST2084) return 10
        return 8
    }

    fun shouldApplyHlgFix(format: Format?, hlgFixMode: Int): Boolean {
        if (hlgFixMode == HLG_FIX_OFF || format == null) return false
        // If bitstream already explicitly declares HLG / PQ / DV, let native HDR pipeline handle it
        if (isHdrFormat(format)) return false
        return when (hlgFixMode) {
            HLG_FIX_AUTO_10BIT -> detectBitDepth(format) >= 10
            HLG_FIX_EXTENDED -> true
            else -> false
        }
    }

    fun colorSourceLabel(format: Format?, hlgFixActive: Boolean): String {
        if (format == null) return ""
        val tr = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
        val bit = detectBitDepth(format)
        return when {
            MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType -> "码流声明 Dolby Vision"
            tr == C.COLOR_TRANSFER_HLG -> "码流声明 HLG (${bit}bit)"
            tr == C.COLOR_TRANSFER_ST2084 -> "码流声明 HDR10 (${bit}bit)"
            hlgFixActive -> "无声明 (${bit}bit) · 已启用 HLG 修复"
            tr == C.COLOR_TRANSFER_SDR -> "码流声明 SDR (${bit}bit)"
            else -> "无声明 (${bit}bit) · 按 SDR 渲染"
        }
    }

    fun shortVideoCodecTag(format: Format?): String {
        if (format == null) return ""
        val avs = AvsTsSupport.shortCodecTag(format)
        if (avs.isNotEmpty()) return avs
        val mime = format.sampleMimeType.orEmpty().lowercase(Locale.ROOT)
        return when {
            mime.contains("hevc") || mime.contains("h265") -> "HEVC"
            mime.contains("avc") || mime.contains("h264") -> "H.264"
            mime.contains("av01") -> "AV1"
            mime.contains("vp9") -> "VP9"
            mime.contains("mpeg2") -> "MPEG2"
            mime.contains("dolby-vision") -> "DV"
            else -> ""
        }
    }

    fun shortDecoderName(decoderName: String?): String {
        if (decoderName.isNullOrBlank()) return ""
        // Keep concise recognizable vendor+codec identifier (e.g. "c2.amlogic.hevc", "c2.android.hevc")
        return decoderName
            .removeSuffix(".decoder")
            .removeSuffix(".dec")
            .take(26)
    }

    fun buildStreamDiagnostics(
        format: Format?,
        fallbackHeight: Int,
        interlaced: Boolean,
        deinterlaceMode: Int,
        gpuDeinterlaceActive: Boolean,
        videoSoftwareActive: Boolean,
        videoDecoderName: String?,
        audioFormat: Format?,
        audioDecoderName: String?,
        caps: DisplayHdrCaps,
        hdrMode: Int,
        hlgFixActive: Boolean,
        sharpenMode: Int,
    ): List<String> {
        val height = format?.height?.takeIf { it > 0 } ?: fallbackHeight
        if (height <= 0) return emptyList()
        val chips = ArrayList<String>(10)

        // 1. Resolution + scan + frame rate
        val rawFps = format?.frameRate?.takeIf { it > 1f } ?: 0f
        val scan = if (interlaced) "i" else "p"
        val fpsNum = when {
            interlaced && rawFps in 23.5f..30.5f -> (rawFps * 2f).roundToInt()
            rawFps > 1f -> rawFps.roundToInt()
            else -> 0
        }
        val resLabel = when {
            height >= 2000 && fpsNum > 0 -> "4K ${fpsNum}fps"
            height >= 2000 -> "4K"
            fpsNum > 0 -> "${height}${scan}${fpsNum}"
            else -> "${height}${scan}"
        }
        val codecTag = shortVideoCodecTag(format)
        chips.add(if (codecTag.isNotEmpty()) "$resLabel $codecTag" else resLabel)

        // 2. Bit depth + Color space + Transfer function
        if (format != null) {
            val bit = "${detectBitDepth(format)}bit"
            val cs = when (format.colorInfo?.colorSpace) {
                C.COLOR_SPACE_BT2020 -> "BT.2020"
                C.COLOR_SPACE_BT709 -> "BT.709"
                C.COLOR_SPACE_BT601 -> "BT.601"
                else -> if (hlgFixActive) "BT.2020*" else "未声明"
            }
            val tr = when {
                MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType ->
                    if (shouldToneMapToSdr(format, caps, hdrMode)) "DV→SDR" else "DV"
                format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG ->
                    if (shouldToneMapToSdr(format, caps, hdrMode)) "HLG→SDR" else "HLG"
                format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ->
                    if (shouldToneMapToSdr(format, caps, hdrMode)) "PQ→SDR" else "HDR10"
                hlgFixActive -> "无声明→HLG修复"
                format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_SDR -> "SDR"
                else -> "无声明"
            }
            chips.add("$bit · $cs · $tr")
        }

        // 3. Video decoder mode + decoder name
        val decShort = shortDecoderName(videoDecoderName)
        val decPrefix = if (videoSoftwareActive) "软解" else "硬解"
        chips.add(if (decShort.isNotEmpty()) "$decPrefix $decShort" else decPrefix)

        // 4. Active GPU / deinterlace / sharpen pipeline tags
        if (gpuDeinterlaceActive) {
            chips.add("GPU反交错")
        } else if (interlaced && !videoSoftwareActive && deinterlaceMode != DEINTERLACE_OFF) {
            chips.add("硬解反交错")
        }
        if (sharpenMode == SHARPEN_LIGHT) {
            chips.add("CAS锐化·轻")
        } else if (sharpenMode == SHARPEN_STANDARD) {
            chips.add("CAS锐化")
        }

        // 5. Audio decoder info (only when DRA or software audio decoder active, to stay concise)
        if (audioFormat != null && !audioDecoderName.isNullOrBlank()) {
            val aLower = audioDecoderName.lowercase(Locale.ROOT)
            if (aLower.contains("dra")) {
                chips.add("DRA软解")
            }
        }
        return chips
    }

    fun isSoftwareCodecName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        val lower = name.lowercase(Locale.ROOT)
        return lower.startsWith("omx.google.")
            || lower.startsWith("c2.android.")
            || lower.startsWith("omx.ffmpeg.")
            || lower.startsWith("c2.ffmpeg.")
            || lower.contains("ffmpeg")
            || lower.startsWith("omx.sec.avc.sw.")
            || lower.startsWith("omx.sec.hevc.sw.")
    }

    fun createMediaCodecSelector(videoDecoderMode: Int): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            var all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder,
            )
            // Hardware Android TV boxes may register DRA under either "audio/dra" or "audio/vnd.dra"
            if (all.isEmpty() && AvsTsSupport.isDraMime(mimeType)) {
                val altMime = if (mimeType == AvsTsSupport.MIME_AUDIO_DRA) {
                    AvsTsSupport.MIME_AUDIO_VND_DRA
                } else {
                    AvsTsSupport.MIME_AUDIO_DRA
                }
                all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    altMime,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
            }
            if (all.size <= 1 || !mimeType.startsWith("video/", ignoreCase = true)) {
                return@MediaCodecSelector all
            }
            val software = ArrayList<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>(all.size)
            val hardware = ArrayList<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>(all.size)
            for (info in all) {
                val isSw = info.softwareOnly || isSoftwareCodecName(info.name)
                if (isSw) software.add(info) else hardware.add(info)
            }
            if (videoDecoderMode == VIDEO_DECODER_SOFTWARE) {
                buildList(all.size) {
                    addAll(software)
                    addAll(hardware)
                }
            } else {
                buildList(all.size) {
                    addAll(hardware)
                    addAll(software)
                }
            }
        }
    }

    data class DisplayHdrCaps(
        val supportsHdr10: Boolean = false,
        val supportsHlg: Boolean = false,
        val supportsDolbyVision: Boolean = false,
        val supportsHdr10Plus: Boolean = false,
    ) {
        val supportsAnyHdr: Boolean
            get() = supportsHdr10 || supportsHlg || supportsDolbyVision || supportsHdr10Plus

        fun supportsFormat(format: Format): Boolean {
            if (MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) {
                return supportsDolbyVision || supportsHdr10
            }
            val transfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
            return when (transfer) {
                C.COLOR_TRANSFER_HLG -> supportsHlg || supportsHdr10
                C.COLOR_TRANSFER_ST2084 -> supportsHdr10 || supportsHdr10Plus
                else -> true
            }
        }
    }

    @Suppress("DEPRECATION")
    fun probeDisplayHdrCaps(activity: Activity): DisplayHdrCaps {
        if (Build.VERSION.SDK_INT < 24) return DisplayHdrCaps()
        return runCatching {
            val display: Display? = if (Build.VERSION.SDK_INT >= 30) {
                activity.display
            } else {
                activity.windowManager.defaultDisplay
            }
            val types = display?.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            var hdr10 = false
            var hlg = false
            var dv = false
            var hdr10Plus = false
            for (t in types) {
                when (t) {
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> hdr10 = true
                    Display.HdrCapabilities.HDR_TYPE_HLG -> hlg = true
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> dv = true
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> hdr10Plus = true
                }
            }
            DisplayHdrCaps(
                supportsHdr10 = hdr10,
                supportsHlg = hlg,
                supportsDolbyVision = dv,
                supportsHdr10Plus = hdr10Plus,
            )
        }.getOrDefault(DisplayHdrCaps())
    }

    fun isHdrFormat(format: Format?): Boolean {
        if (format == null) return false
        if (MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) return true
        return ColorInfo.isTransferHdr(format.colorInfo)
    }

    fun shouldToneMapToSdr(format: Format?, caps: DisplayHdrCaps, hdrMode: Int): Boolean {
        if (format == null || !isHdrFormat(format)) return false
        return when (hdrMode) {
            HDR_FORCE_SDR -> true
            HDR_PREFER_NATIVE -> false
            else -> !caps.supportsFormat(format)
        }
    }

    fun applyWindowHdrMode(activity: Activity, enableHdr: Boolean) {
        if (Build.VERSION.SDK_INT < 26) return
        runCatching {
            val target = if (enableHdr) {
                ActivityInfo.COLOR_MODE_HDR
            } else {
                ActivityInfo.COLOR_MODE_DEFAULT
            }
            if (activity.window.colorMode != target) {
                activity.window.colorMode = target
            }
        }
    }

    fun createAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    /**
     * Detects Android TV SoCs (Amlogic, MediaTek/MStar TV, Realtek, Hisilicon) whose hardware
     * video decoder + VFM video plane performs dedicated 50/60fps hardware deinterlacing when
     * rendering directly to a SurfaceView without OpenGL VideoEffects.
     */
    fun hasHardwareTvDeinterlacer(context: Context): Boolean {
        val hw = "${Build.HARDWARE} ${Build.BOARD} ${Build.MANUFACTURER} ${Build.DEVICE}".lowercase(Locale.ROOT)
        if (hw.contains("amlogic") || hw.contains("droidlogic") || hw.contains("meson")
            || hw.contains("mstar") || hw.contains("realtek") || hw.contains("hisilicon")
            || hw.contains("hi37") || hw.contains("rtd")
        ) {
            return true
        }
        val pm = context.packageManager
        val isTv = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
            || pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
        return isTv && (hw.contains("mt58") || hw.contains("mt96") || hw.contains("mt99") || hw.contains("tl1"))
    }

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (am.isLowRamDevice) return true
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem in 1L..(1_600L * 1024L * 1024L)
    }

    fun createTsPayloadFlags(): Int =
        DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
            DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS

    fun createExtractorsFactory(): androidx.media3.extractor.ExtractorsFactory =
        BroadcastExtractorsFactory(createTsPayloadFlags())

    fun createHlsExtractorFactory(): androidx.media3.exoplayer.hls.HlsExtractorFactory =
        BroadcastHlsExtractorFactory(createTsPayloadFlags())

    fun createLiveLoadControl(context: Context): LoadControl {
        val lowRam = isLowRamDevice(context)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ if (lowRam) 3_500 else 5_000,
                /* maxBufferMs = */ if (lowRam) 8_000 else 14_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000,
            )
            .setBackBuffer(/* backBufferDurationMs = */ 0, /* retainBackBufferFromKeyframe = */ false)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }

    fun audioSignature(fmt: Format, orderIdx: Int): String =
        "${fmt.language.orEmpty()}|${fmt.sampleMimeType.orEmpty()}|${fmt.channelCount}|$orderIdx"

    fun subtitleSignature(fmt: Format, orderIdx: Int): String =
        "ON|${fmt.language.orEmpty()}|${fmt.sampleMimeType.orEmpty()}|$orderIdx"

    fun audioQualityScore(fmt: Format): Int {
        val mime = fmt.sampleMimeType.orEmpty().lowercase(Locale.ROOT)
        val codecScore = when {
            mime.contains("true-hd") || mime.contains("eac3-joc") -> 60
            mime.contains("eac3") || mime.contains("ec-3") -> 52
            mime.contains("flac") || mime.contains("raw") -> 50
            mime.contains("ac3") || mime.contains("dts") -> 45
            mime.contains("dra") -> 44
            mime.contains("opus") || mime.contains("mp4a") || mime.contains("aac") -> 36
            mime.contains("mpeg") -> 22
            else -> 15
        }
        val chScore = if (fmt.channelCount > 0) fmt.channelCount * 14 else 0
        val bitrateScore = if (fmt.bitrate > 0) (fmt.bitrate / 16_000).coerceAtMost(80) else 0
        val sampleScore = if (fmt.sampleRate > 0) (fmt.sampleRate / 8_000).coerceAtMost(12) else 0
        val adPenalty = if ((fmt.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0) -120 else 0
        return codecScore + chScore + bitrateScore + sampleScore + adPenalty
    }

    fun styleSubtitleView(view: SubtitleView?) {
        val sv = view ?: return
        val style = CaptionStyleCompat(
            Color.WHITE,
            Color.argb(148, 9, 12, 17),
            Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW,
            Color.argb(220, 0, 0, 0),
            Typeface.DEFAULT_BOLD,
        )
        sv.setStyle(style)
        sv.setFractionalTextSize(0.052f)
        sv.setApplyEmbeddedStyles(true)
        sv.setApplyEmbeddedFontSizes(false)
        sv.setBottomPaddingFraction(0.055f)
    }

    /**
     * Broadcast DVB/PGS subtitles are authored in the channel's display coordinate plane
     * (including 720x576 anamorphic 16:9 DVB-SUB such as HK/DTMB broadcasts). Because our
     * dedicated SubtitleView lives inside AspectRatioFrameLayout (exo_content_frame), cues
     * automatically match the channel's exact picture aspect ratio in FIT/ZOOM mode and
     * stretch together with the video only when the user selects FILL (拉伸).
     */
    fun normalizeCuesForAspect(cues: List<Cue>, @Suppress("UNUSED_PARAMETER") videoAspect: Float): List<Cue> = cues

    fun buildVideoMeta(
        format: Format?,
        fallbackHeight: Int,
        interlaced: Boolean,
        deinterlaceMode: Int,
        gpuDeinterlaceActive: Boolean,
        videoSoftwareActive: Boolean,
        caps: DisplayHdrCaps,
        hdrMode: Int,
    ): String {
        val height = format?.height?.takeIf { it > 0 } ?: fallbackHeight
        if (height <= 0) return ""
        val rawFps = format?.frameRate?.takeIf { it > 1f }?.roundToInt() ?: 0
        val scan = if (interlaced) "i" else "p"
        // Broadcast 1080i/576i carries 25 frame/s (50 fields/s) or 30 frame/s (60 fields/s)
        val displayRate = when {
            interlaced && rawFps in 24..30 -> rawFps * 2
            else -> rawFps
        }
        val resPart = if (displayRate > 0) "${height}${scan}${displayRate}" else "${height}${scan}"

        val parts = ArrayList<String>(5)
        parts.add(resPart)
        val avsTag = AvsTsSupport.shortCodecTag(format)
        if (avsTag.isNotEmpty()) {
            parts.add(avsTag)
        }
        if (videoSoftwareActive) {
            parts.add("软解")
            if (gpuDeinterlaceActive) parts.add("GPU反交错")
        } else if (interlaced && deinterlaceMode != DEINTERLACE_OFF) {
            parts.add(if (gpuDeinterlaceActive) "GPU反交错" else "硬解反交错")
        } else if (!interlaced && gpuDeinterlaceActive) {
            parts.add("GPU反交错")
        } else {
            parts.add("硬解")
        }

        val hdrTag = when {
            format == null -> ""
            MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType ->
                if (shouldToneMapToSdr(format, caps, hdrMode)) "DV→SDR" else "DV"
            format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG ->
                if (shouldToneMapToSdr(format, caps, hdrMode)) "HLG→SDR" else "HLG"
            format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 ->
                if (shouldToneMapToSdr(format, caps, hdrMode)) "HDR10→SDR" else "HDR10"
            else -> ""
        }
        if (hdrTag.isNotEmpty()) parts.add(hdrTag)
        return parts.joinToString(" · ")
    }

    fun shortSubtitleCodec(mime: String?, codecs: String? = null): String {
        val raw = "${codecs.orEmpty()} ${mime.orEmpty()}".lowercase(Locale.ROOT)
        return when {
            raw.contains("dvbsubs") || raw.contains("dvb") -> "DVB"
            raw.contains("teletext") -> "TTX"
            raw.contains("cea-608") || raw.contains("cea-708") -> "CC"
            raw.contains("subrip") -> "SRT"
            raw.contains("vtt") -> "VTT"
            raw.contains("ssa") || raw.contains("ass") -> "ASS"
            raw.contains("pgs") -> "PGS"
            raw.contains("ttml") -> "TTML"
            else -> "SUB"
        }
    }

    fun friendlyLang(code: String?): String = when (code?.trim()?.lowercase(Locale.ROOT)) {
        "zh", "zho", "chi", "cmn", "zh-cn", "zh-tw", "zh-hk" -> "中文"
        "yue" -> "粤语"
        "en", "eng" -> "英文"
        "ja", "jpn" -> "日文"
        "ko", "kor" -> "韩文"
        "pt", "por" -> "葡文"
        "fr", "fra", "fre" -> "法文"
        "es", "spa" -> "西文"
        "de", "deu", "ger" -> "德文"
        "ru", "rus" -> "俄文"
        null, "", "und" -> ""
        else -> code.uppercase(Locale.ROOT)
    }

    /**
     * Detects whether a live broadcast video format is interlaced (e.g. 1080i50, 576i50, 480i60)
     * by inspecting codec SPS / sequence extension headers in [Format.initializationData].
     */
    fun isInterlacedFormat(format: Format?): Boolean {
        if (format == null) return false
        return runCatching {
            val mime = format.sampleMimeType ?: return false
            val csd = format.initializationData
            when (mime) {
                MimeTypes.VIDEO_H264 -> csd.any { isH264SpsInterlaced(it) }
                MimeTypes.VIDEO_H265 -> csd.any { isHevcSpsInterlaced(it) }
                MimeTypes.VIDEO_MPEG2 -> {
                    val detected = csd.firstNotNullOfOrNull { parseMpeg2ProgressiveFlag(it) }
                    detected == false
                }
                AvsTsSupport.MIME_VIDEO_AVS,
                AvsTsSupport.MIME_VIDEO_AVS2,
                AvsTsSupport.MIME_VIDEO_AVS3 -> csd.any { AvsTsSupport.isInterlacedSequenceHeader(mime, it) }
                else -> false
            }
        }.getOrDefault(false)
    }

    private fun isH264SpsInterlaced(data: ByteArray): Boolean {
        // Scan for Annex-B SPS NAL (0x00 0x00 0x01 or 0x00 0x00 0x00 0x01 followed by nal_type == 7)
        val nals = splitAnnexBNals(data)
        for (nal in nals) {
            if (nal.size < 5) continue
            if ((nal[0].toInt() and 0x1F) != 7) continue
            val rbsp = unescapeRbsp(nal, 1)
            val br = BitReader(rbsp)
            val profileIdc = br.readBits(8)
            br.skipBits(16) // constraint_set flags + level_idc
            br.readUE() // seq_parameter_set_id
            if (isH264HighProfile(profileIdc)) {
                val chromaFormatIdc = br.readUE()
                if (chromaFormatIdc == 3) br.skipBits(1)
                br.readUE() // bit_depth_luma_minus8
                br.readUE() // bit_depth_chroma_minus8
                br.skipBits(1) // qpprime_y_zero_transform_bypass_flag
                if (br.readBit() == 1) {
                    val count = if (chromaFormatIdc != 3) 8 else 12
                    for (i in 0 until count) {
                        if (br.readBit() == 1) {
                            skipH264ScalingList(br, if (i < 6) 16 else 64)
                        }
                    }
                }
            }
            br.readUE() // log2_max_frame_num_minus4
            val pocType = br.readUE()
            if (pocType == 0) {
                br.readUE()
            } else if (pocType == 1) {
                br.skipBits(1)
                br.readSE()
                br.readSE()
                val numRef = br.readUE().coerceIn(0, 256)
                repeat(numRef) { br.readSE() }
            }
            br.readUE() // max_num_ref_frames
            br.skipBits(1) // gaps_in_frame_num_value_allowed_flag
            br.readUE() // pic_width_in_mbs_minus1
            br.readUE() // pic_height_in_map_units_minus1
            if (br.eof) return false
            val frameMbsOnlyFlag = br.readBit()
            return frameMbsOnlyFlag == 0
        }
        return false
    }

    private fun isHevcSpsInterlaced(data: ByteArray): Boolean {
        val nals = splitAnnexBNals(data)
        for (nal in nals) {
            if (nal.size < 10) continue
            val nalType = (nal[0].toInt() shr 1) and 0x3F
            if (nalType != 33) continue // HEVC SPS
            val rbsp = unescapeRbsp(nal, 2)
            val br = BitReader(rbsp)
            br.skipBits(4 + 3 + 1) // vps_id, max_sub_layers_minus1, temporal_id_nesting
            br.skipBits(2 + 1 + 5 + 32) // profile_space, tier, profile_idc, compatibility_flags[32]
            if (br.eof) return false
            val progressiveSource = br.readBit()
            val interlacedSource = br.readBit()
            return interlacedSource == 1 && progressiveSource == 0
        }
        return false
    }

    private fun parseMpeg2ProgressiveFlag(data: ByteArray): Boolean? {
        var i = 0
        while (i + 5 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0
                && data[i + 2].toInt() == 1 && (data[i + 3].toInt() and 0xFF) == 0xB5
            ) {
                val extId = (data[i + 4].toInt() and 0xF0) ushr 4
                if (extId == 1) { // sequence_extension
                    val progressiveSequence = (data[i + 5].toInt() and 0x08) != 0
                    return progressiveSequence
                }
            }
            i++
        }
        return null
    }

    private fun splitAnnexBNals(data: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(2)
        var i = 0
        var nalStart = -1
        while (i + 2 < data.size) {
            val scLen = when {
                data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1 -> 3
                i + 3 < data.size && data[i].toInt() == 0 && data[i + 1].toInt() == 0
                    && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1 -> 4
                else -> 0
            }
            if (scLen > 0) {
                if (nalStart >= 0 && i > nalStart) {
                    out.add(data.copyOfRange(nalStart, i))
                }
                i += scLen
                nalStart = i
            } else {
                i++
            }
        }
        if (nalStart >= 0 && nalStart < data.size) {
            out.add(data.copyOfRange(nalStart, data.size))
        } else if (out.isEmpty() && data.isNotEmpty()) {
            out.add(data)
        }
        return out
    }

    private fun unescapeRbsp(nal: ByteArray, offset: Int): ByteArray {
        val out = ByteArray(nal.size - offset)
        var j = 0
        var zeros = 0
        for (i in offset until nal.size) {
            val b = nal[i]
            if (zeros == 2 && b.toInt() == 3) {
                zeros = 0
                continue
            }
            out[j++] = b
            zeros = if (b.toInt() == 0) zeros + 1 else 0
        }
        return out.copyOf(j)
    }

    private fun skipH264ScalingList(br: BitReader, size: Int) {
        var lastScale = 8
        var nextScale = 8
        for (i in 0 until size) {
            if (nextScale != 0) {
                val delta = br.readSE()
                nextScale = (lastScale + delta + 256) % 256
            }
            lastScale = if (nextScale == 0) lastScale else nextScale
        }
    }

    private fun isH264HighProfile(profileIdc: Int): Boolean = when (profileIdc) {
        100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135 -> true
        else -> false
    }

    private class BitReader(private val bytes: ByteArray) {
        private var bitPos = 0
        val eof: Boolean get() = bitPos >= bytes.size * 8

        fun readBit(): Int {
            if (eof) return 0
            val byteIdx = bitPos ushr 3
            val shift = 7 - (bitPos and 7)
            bitPos++
            return (bytes[byteIdx].toInt() ushr shift) and 1
        }

        fun readBits(count: Int): Int {
            var v = 0
            repeat(count) { v = (v shl 1) or readBit() }
            return v
        }

        fun skipBits(count: Int) {
            bitPos = minOf(bytes.size * 8, bitPos + count)
        }

        fun readUE(): Int {
            var zeros = 0
            while (!eof && readBit() == 0 && zeros < 31) zeros++
            return if (zeros == 0) 0 else ((1 shl zeros) - 1) + readBits(zeros)
        }

        fun readSE(): Int {
            val codeNum = readUE()
            return if ((codeNum and 1) != 0) (codeNum + 1) ushr 1 else -(codeNum ushr 1)
        }
    }
}

@UnstableApi
class BroadcastRenderersFactory(
    context: Context,
    private val displayCaps: BroadcastVideo.DisplayHdrCaps,
    private val hdrMode: Int,
    videoDecoderMode: Int,
    audioDecoderMode: Int,
) : DefaultRenderersFactory(context) {

    init {
        setEnableDecoderFallback(true)
        setMediaCodecSelector(BroadcastVideo.createMediaCodecSelector(videoDecoderMode))
        // Audio decoding mode:
        // SOFTWARE (default): prefer FFmpeg software audio (guarantees AC3/EAC3/MP2/DTS on TVs
        // with unlicensed Dolby OMX stubs like Amlogic SoftDPT).
        // HARDWARE: prefer system/hardware MediaCodec audio first, with FFmpeg as automatic fallback.
        setExtensionRendererMode(
            if (audioDecoderMode == BroadcastVideo.AUDIO_DECODER_HARDWARE) {
                EXTENSION_RENDERER_MODE_ON
            } else {
                EXTENSION_RENDERER_MODE_PREFER
            },
        )
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        val startIndex = out.size
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        val draRenderer = DraAudioRenderer(
            context = context,
            eventHandler = eventHandler,
            eventListener = eventListener,
            audioSink = audioSink,
        )
        if (extensionRendererMode == EXTENSION_RENDERER_MODE_PREFER) {
            // Software-preferred mode: decode DRA directly to 16-bit PCM via pure-Java DraDecoder
            out.add(startIndex, draRenderer)
        } else {
            // Hardware-preferred mode: try system MediaCodec DRA first, fall back to pure-Java PCM
            out.add(draRenderer)
        }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val renderer = BroadcastVideoRenderer(
            context = context,
            codecAdapterFactory = codecAdapterFactory,
            mediaCodecSelector = mediaCodecSelector,
            allowedJoiningTimeMs = allowedVideoJoiningTimeMs,
            enableDecoderFallback = enableDecoderFallback,
            eventHandler = eventHandler,
            eventListener = eventListener,
            displayCaps = displayCaps,
            hdrMode = hdrMode,
        )
        out.add(renderer)
    }
}

@UnstableApi
private class BroadcastVideoRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    allowedJoiningTimeMs: Long,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: VideoRendererEventListener,
    private val displayCaps: BroadcastVideo.DisplayHdrCaps,
    private val hdrMode: Int,
) : MediaCodecVideoRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    allowedJoiningTimeMs,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
) {
    override fun getMediaFormat(
        format: Format,
        codecMimeType: String,
        codecMaxValues: CodecMaxValues,
        codecOperatingRate: Float,
        deviceNeedsNoPostProcessWorkaround: Boolean,
        tunnelingAudioSessionId: Int,
    ): MediaFormat {
        val mf = super.getMediaFormat(
            format,
            codecMimeType,
            codecMaxValues,
            codecOperatingRate,
            deviceNeedsNoPostProcessWorkaround,
            tunnelingAudioSessionId,
        )
        // Prioritize real-time broadcast playback on API 29+ (older TV OMX decoders reject KEY_PRIORITY)
        if (Build.VERSION.SDK_INT >= 29) {
            mf.setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        // Hardware HDR -> SDR tone mapping on Android 12+ when display lacks HDR or user forced SDR
        if (Build.VERSION.SDK_INT >= 31 && BroadcastVideo.shouldToneMapToSdr(format, displayCaps, hdrMode)) {
            mf.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        return mf
    }
}

/**
 * Broadcast-aware TrackSelector that selects the saved per-channel audio/subtitle track
 * (or the highest-quality playable audio track) on the very first track selection pass,
 * avoiding mid-stream track-reselection flushes on non-seekable live MPEG-TS streams.
 */
@UnstableApi
class BroadcastTrackSelector(
    context: Context,
    private val savedAudioSig: String?,
    private val savedSubSig: String?,
    private val failedAudioSigs: Set<String>,
) : DefaultTrackSelector(context) {

    override fun selectAudioTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: Parameters,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        if (params.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }) {
            return super.selectAudioTrack(
                mappedTrackInfo,
                rendererFormatSupports,
                rendererMixedMimeTypeAdaptationSupports,
                params,
            )
        }
        data class Candidate(
            val rendererIdx: Int,
            val groupIdx: Int,
            val trackIdx: Int,
            val sig: String,
            val score: Int,
            val rendererPriority: Int,
        )
        val candidates = ArrayList<Candidate>()
        var firstAudioRendererIdx = -1
        for (r in 0 until mappedTrackInfo.rendererCount) {
            if (mappedTrackInfo.getRendererType(r) != C.TRACK_TYPE_AUDIO) continue
            if (firstAudioRendererIdx < 0) firstAudioRendererIdx = r
            val rendererPriority = if (r == firstAudioRendererIdx) 1 else 0
            val groups = mappedTrackInfo.getTrackGroups(r)
            var orderIdx = 1
            for (g in 0 until groups.length) {
                val tg = groups.get(g)
                for (t in 0 until tg.length) {
                    val support = rendererFormatSupports[r][g][t]
                    if (!RendererCapabilities.isFormatSupported(support, false)) continue
                    val fmt = tg.getFormat(t)
                    val sig = BroadcastVideo.audioSignature(fmt, orderIdx++)
                    if (sig !in failedAudioSigs) {
                        candidates.add(
                            Candidate(
                                rendererIdx = r,
                                groupIdx = g,
                                trackIdx = t,
                                sig = sig,
                                score = BroadcastVideo.audioQualityScore(fmt),
                                rendererPriority = rendererPriority,
                            ),
                        )
                    }
                }
            }
        }
        if (candidates.isEmpty()) {
            return super.selectAudioTrack(
                mappedTrackInfo,
                rendererFormatSupports,
                rendererMixedMimeTypeAdaptationSupports,
                params,
            )
        }
        // Prefer earlier audio renderer (FFmpeg extension under EXTENSION_RENDERER_MODE_PREFER)
        val preferred = candidates.filter { it.rendererPriority == 1 }.ifEmpty { candidates }
        val chosen = if (savedAudioSig != null) {
            val base = savedAudioSig.substringBeforeLast('|')
            preferred.firstOrNull { it.sig == savedAudioSig }
                ?: preferred.firstOrNull { it.sig.substringBeforeLast('|') == base }
                ?: candidates.firstOrNull { it.sig == savedAudioSig }
                ?: candidates.firstOrNull { it.sig.substringBeforeLast('|') == base }
                ?: preferred.maxByOrNull { it.score }
        } else {
            preferred.maxByOrNull { it.score }
        } ?: return super.selectAudioTrack(
            mappedTrackInfo,
            rendererFormatSupports,
            rendererMixedMimeTypeAdaptationSupports,
            params,
        )
        val group = mappedTrackInfo.getTrackGroups(chosen.rendererIdx).get(chosen.groupIdx)
        return Pair.create(ExoTrackSelection.Definition(group, chosen.trackIdx), chosen.rendererIdx)
    }

    override fun selectTextTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        params: Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        if (params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return null
        if (params.overrides.values.any { it.type == C.TRACK_TYPE_TEXT }) {
            return super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, params, selectedAudioLanguage)
        }
        if (savedSubSig == "OFF") return null
        if (savedSubSig != null) {
            data class SubCandidate(val rendererIdx: Int, val groupIdx: Int, val trackIdx: Int, val sig: String)
            val candidates = ArrayList<SubCandidate>()
            var orderIdx = 1
            for (r in 0 until mappedTrackInfo.rendererCount) {
                if (mappedTrackInfo.getRendererType(r) != C.TRACK_TYPE_TEXT) continue
                val groups = mappedTrackInfo.getTrackGroups(r)
                for (g in 0 until groups.length) {
                    val tg = groups.get(g)
                    for (t in 0 until tg.length) {
                        val support = rendererFormatSupports[r][g][t]
                        if (!RendererCapabilities.isFormatSupported(support, false)) continue
                        val sig = BroadcastVideo.subtitleSignature(tg.getFormat(t), orderIdx++)
                        candidates.add(SubCandidate(r, g, t, sig))
                    }
                }
            }
            val base = savedSubSig.substringBeforeLast('|')
            val chosen = candidates.firstOrNull { it.sig == savedSubSig }
                ?: candidates.firstOrNull { it.sig.substringBeforeLast('|') == base }
            if (chosen != null) {
                val group = mappedTrackInfo.getTrackGroups(chosen.rendererIdx).get(chosen.groupIdx)
                return Pair.create(ExoTrackSelection.Definition(group, chosen.trackIdx), chosen.rendererIdx)
            }
        }
        return super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, params, selectedAudioLanguage)
    }
}

/**
 * Lightweight GPU motion-adaptive vertical decomb shader (OpenGL ES 2.0) for 1080i50 / 576i50 streams.
 * Detects horizontal combing teeth between adjacent scanlines and interpolates only combed edges,
 * preserving sharpness on static areas and broadcast graphics.
 */
@UnstableApi
class DeinterlaceGlEffect : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return DeinterlaceShaderProgram(useHdr)
    }
}

@UnstableApi
private class DeinterlaceShaderProgram(
    useHdr: Boolean,
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 3) {

    private val glProgram: GlProgram
    private var texelY: Float = 1f / 1080f

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        texelY = if (inputHeight > 0) 1f / inputHeight.toFloat() else 1f / 1080f
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatUniform("uTexelY", texelY)
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTexelY;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec2 uv = vTexSamplingCoord;
                vec4 cur = texture2D(uTexSampler, uv);
                vec4 top = texture2D(uTexSampler, vec2(uv.x, clamp(uv.y - uTexelY, 0.0, 1.0)));
                vec4 bot = texture2D(uTexSampler, vec2(uv.x, clamp(uv.y + uTexelY, 0.0, 1.0)));
                vec4 avg = 0.5 * (top + bot);
                vec3 lumaW = vec3(0.299, 0.587, 0.114);
                float yCur = dot(cur.rgb, lumaW);
                float yTop = dot(top.rgb, lumaW);
                float yBot = dot(bot.rgb, lumaW);
                float comb = abs(yCur - 0.5 * (yTop + yBot)) - 0.5 * abs(yTop - yBot);
                float blend = smoothstep(0.025, 0.14, comb);
                gl_FragColor = mix(cur, avg, blend);
            }
        """
    }
}

/**
 * Single-pass OpenGL ES 2.0 video enhancement shader combining:
 * 1) Undeclared Chinese 4K IPTV HLG (10-bit or 8-bit) recovery:
 *    Inverse ARIB STD-B67 HLG OETF -> HLG OOTF -> BT.2020-to-BT.709 gamut matrix ->
 *    smooth highlight shoulder -> BT.709 gamma. Restores washed-out grey/pale IPTV 4K feeds.
 * 2) Lightweight AMD FidelityFX CAS (Contrast Adaptive Sharpening) 5-tap cross kernel.
 */
@UnstableApi
class VideoEnhanceGlEffect(
    private val applyHlgFix: Boolean,
    private val sharpenStrength: Float,
) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return VideoEnhanceShaderProgram(useHdr, applyHlgFix, sharpenStrength)
    }
}

@UnstableApi
private class VideoEnhanceShaderProgram(
    useHdr: Boolean,
    private val applyHlgFix: Boolean,
    private val sharpenStrength: Float,
) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 3) {

    private val glProgram: GlProgram
    private var texelX: Float = 1f / 1920f
    private var texelY: Float = 1f / 1080f

    init {
        try {
            glProgram = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            glProgram.setBufferAttribute(
                "aFramePosition",
                GlUtil.getNormalizedCoordinateBounds(),
                GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE,
            )
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        texelX = if (inputWidth > 0) 1f / inputWidth.toFloat() else 1f / 1920f
        texelY = if (inputHeight > 0) 1f / inputHeight.toFloat() else 1f / 1080f
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            glProgram.use()
            glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            glProgram.setFloatUniform("uTexelX", texelX)
            glProgram.setFloatUniform("uTexelY", texelY)
            glProgram.setFloatUniform("uHlgFix", if (applyHlgFix) 1f else 0f)
            glProgram.setFloatUniform("uSharpen", sharpenStrength.coerceIn(0f, 1f))
            glProgram.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            glProgram.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aFramePosition;
            varying vec2 vTexSamplingCoord;
            void main() {
                gl_Position = aFramePosition;
                vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
            }
        """

        private const val FRAGMENT_SHADER = """
            precision highp float;
            uniform sampler2D uTexSampler;
            uniform float uTexelX;
            uniform float uTexelY;
            uniform float uHlgFix;
            uniform float uSharpen;
            varying vec2 vTexSamplingCoord;

            float hlgInvOetf(float v) {
                const float a = 0.17883277;
                const float b = 0.28466892;
                const float c = 0.55991073;
                float x = clamp(v, 0.0, 1.0);
                return (x <= 0.5) ? ((x * x) / 3.0) : ((exp((x - c) / a) + b) / 12.0);
            }

            vec3 applyHlgToSdr(vec3 srgbIn) {
                vec3 lin = vec3(
                    hlgInvOetf(srgbIn.r),
                    hlgInvOetf(srgbIn.g),
                    hlgInvOetf(srgbIn.b)
                );
                // ARIB STD-B67 OOTF (gamma ~ 1.2 for standard SDR display luminance)
                float ys = max(dot(lin, vec3(0.2627, 0.6780, 0.0593)), 1e-5);
                lin *= pow(ys, 0.20) * 2.15;

                // BT.2020 -> BT.709 linear gamut conversion
                vec3 bt709 = vec3(
                     1.6605 * lin.r - 0.5876 * lin.g - 0.0728 * lin.b,
                    -0.1246 * lin.r + 1.1329 * lin.g - 0.0083 * lin.b,
                    -0.0182 * lin.r - 0.1006 * lin.g + 1.1187 * lin.b
                );
                bt709 = max(bt709, vec3(0.0));

                // Smooth filmic highlight shoulder so specular whites never hard-clip
                vec3 mapped = (bt709 * (1.0 + 0.22 * bt709)) / (1.0 + 0.95 * bt709);
                return pow(clamp(mapped, 0.0, 1.0), vec3(1.0 / 2.2));
            }

            void main() {
                vec2 uv = vTexSamplingCoord;
                vec4 c4 = texture2D(uTexSampler, uv);
                vec3 col = c4.rgb;

                // Lightweight AMD FidelityFX CAS (5-tap cross kernel)
                if (uSharpen > 0.01) {
                    vec3 n = texture2D(uTexSampler, vec2(uv.x, clamp(uv.y - uTexelY, 0.0, 1.0))).rgb;
                    vec3 s = texture2D(uTexSampler, vec2(uv.x, clamp(uv.y + uTexelY, 0.0, 1.0))).rgb;
                    vec3 w = texture2D(uTexSampler, vec2(clamp(uv.x - uTexelX, 0.0, 1.0), uv.y)).rgb;
                    vec3 e = texture2D(uTexSampler, vec2(clamp(uv.x + uTexelX, 0.0, 1.0), uv.y)).rgb;

                    vec3 minRgb = min(col, min(min(n, s), min(w, e)));
                    vec3 maxRgb = max(col, max(max(n, s), max(w, e)));
                    vec3 amp = clamp(min(minRgb, 1.0 - maxRgb) / max(maxRgb, vec3(1e-4)), 0.0, 1.0);
                    amp = sqrt(amp);
                    float peak = -1.0 / mix(8.0, 5.0, uSharpen);
                    vec3 weight = amp * peak;
                    col = clamp((col + (n + s + w + e) * weight) / (1.0 + 4.0 * weight), 0.0, 1.0);
                }

                if (uHlgFix > 0.5) {
                    col = applyHlgToSdr(col);
                }

                gl_FragColor = vec4(col, c4.a);
            }
        """
    }
}
