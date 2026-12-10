package com.tvhtv.app

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.media3.common.TrackGroup

enum class OsdMode {
    NONE,
    INFOBAR,
    CHANNELS,
    EPG,
    RECORDINGS,
    MENU,
    SOURCES,
    UPDATE,
    PLAYBACK_ERROR,
    CONNECT,
}

@Immutable
data class AudioOption(
    val group: TrackGroup,
    val index: Int,
    val label: String,
    val selected: Boolean,
    val signature: String = "",
    val qualityScore: Int = 0,
)

@Immutable
data class SubtitleOption(
    val group: TrackGroup?,
    val index: Int,
    val label: String,
    val selected: Boolean,
    val signature: String = "",
)

@Immutable
data class ProgramAlert(
    val channelId: String,
    val channelName: String,
    val channelNumber: String,
    val logoUrl: String = "",
    val current: Tvheadend.Program,
    val next: Tvheadend.Program?,
    val isReminder: Boolean = false,
    val leadMinutes: Int = 0,
    val triggeredAtMs: Long = 0L,
)

@Immutable
data class TvUiState(
    val osd: OsdMode = OsdMode.NONE,
    val connected: Boolean = false,
    val hasTvheadend: Boolean = false,
    val serverHost: String = "",
    val savedAddress: String = "",
    val savedUser: String = "",
    val savedPassword: String = "",
    val savedProfile: String = "pass",
    val savedM3uUrl: String = "",
    val savedXmltvUrl: String = "",
    val uploadedM3uName: String = "",
    val m3uSources: List<M3uSource> = emptyList(),
    val m3uGroupMode: Int = M3U_GROUP_MERGE,
    val mergeDuplicateChannels: Boolean = true,
    val activeRouteIndex: Int = 0,
    val lanConfigUrl: String? = null,
    val webRemoteEnabled: Boolean = true,
    val webRemoteUrl: String? = null,
    val connecting: Boolean = false,
    val connectError: String? = null,
    val channels: List<Tvheadend.Channel> = emptyList(),
    val channelLogos: Map<String, String> = emptyMap(),
    val tuned: Tvheadend.Channel? = null,
    val filter: String = FILTER_ALL,
    val favorites: Set<String> = emptySet(),
    val reminders: Set<String> = emptySet(),
    val dvrEntries: List<Tvheadend.DvrEntry> = emptyList(),
    val loadingDvr: Boolean = false,
    val playingRecording: Tvheadend.DvrEntry? = null,
    val recordingPosMs: Long = 0L,
    val recordingDurMs: Long = 0L,
    val recordingPaused: Boolean = false,
    val recordingSeekDeltaMs: Long = 0L,
    val guide: Map<String, List<Tvheadend.Program>> = emptyMap(),
    val guideOffset: Int = 0,
    val loadingGuide: Boolean = false,
    val guideError: String? = null,
    val epgChannelId: String? = null,
    val epgDetail: Tvheadend.Program? = null,
    val ratioIndex: Int = 0,
    val audioOptions: List<AudioOption> = emptyList(),
    val subtitleOptions: List<SubtitleOption> = emptyList(),
    val deinterlaceMode: Int = 0,
    val hdrMode: Int = 0,
    val videoDecoderMode: Int = 0,
    val audioDecoderMode: Int = 0,
    val videoDecoderPerChannel: Boolean = false,
    val audioDecoderPerChannel: Boolean = false,
    val hlgFixMode: Int = HLG_FIX_OFF,
    val hlgFixPerChannel: Boolean = false,
    val sharpenMode: Int = SHARPEN_OFF,
    val recordMode: Int = RECORD_MODE_REMOTE,
    val localRecordingChannelId: String? = null,
    val localRecordingChannelName: String? = null,
    val localRecordingStartedSec: Long = 0L,
    val zapDirection: Int = ZAP_DOWN_NEXT,
    val backRecallEnabled: Boolean = true,
    val digitTimeoutMs: Int = 2500,
    val reminderLeadMin: Int = 1,
    val showLogos: Boolean = true,
    val streamMeta: String = "",
    val streamDiagnostics: List<String> = emptyList(),
    val colorSourceHint: String = "",
    val streamLoading: Boolean = false,
    val streamLoadingText: String? = null,
    val playbackErrorMessage: String? = null,
    val statusMessage: String? = null,
    val statusRetry: Boolean = false,
    val badgeText: String? = null,
    val programAlert: ProgramAlert? = null,
    val appVersion: String = "1.0.0",
    val availableUpdate: ReleaseInfo? = null,
    val showUpdateToast: Boolean = false,
    val checkingUpdate: Boolean = false,
    val downloadingUpdate: Boolean = false,
    val updateProgress: Int = -1,
    val updateStatusText: String = "",
    val updateError: String? = null,
    val updateAutoCheckDisabled: Boolean = false,
    val skippedUpdateVersion: String = "",
    val clockEpochSec: Long = System.currentTimeMillis() / 1000L,
) {
    companion object {
        const val FILTER_ALL = "all"
        const val FILTER_FAV = "favorites"
        const val DEINTERLACE_AUTO = 0
        const val DEINTERLACE_GPU = 1
        const val DEINTERLACE_OFF = 2
        const val HDR_AUTO = 0
        const val HDR_FORCE_SDR = 1
        const val HDR_PREFER_NATIVE = 2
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
        const val RECORD_MODE_REMOTE = 0
        const val RECORD_MODE_LOCAL = 1
        const val ZAP_DOWN_NEXT = 0
        const val ZAP_UP_NEXT = 1
        const val M3U_GROUP_MERGE = 0
        const val M3U_GROUP_BY_SOURCE = 1
        val RATIO_LABELS = listOf("适应", "填充", "拉伸")
        val DEINTERLACE_LABELS = listOf("自动反交错", "强制反交错", "关闭")
        val HDR_LABELS = listOf("自动适配", "强制转SDR", "原生HDR")
        val HLG_FIX_LABELS = listOf("关闭", "打开 (10bit)", "扩展 (含8bit)")
        val SHARPEN_LABELS = listOf("关闭", "轻度", "标准")
        val VIDEO_DECODER_LABELS = listOf("硬解优先", "软解优先")
        val AUDIO_DECODER_LABELS = listOf("软解优先", "硬解优先")
        val RECORD_MODE_LABELS = listOf("Tvheadend 远端", "本地存储")
        val ZAP_DIRECTION_LABELS = listOf("下键下一台", "上键下一台")
        val M3U_GROUP_LABELS = listOf("按内容融合", "按来源隔离")
        val DIGIT_TIMEOUT_OPTIONS = listOf(1500, 2500, 3500, 5000)
        fun digitTimeoutLabel(ms: Int): String = String.format(java.util.Locale.US, "%.1f 秒", ms / 1000f)
        val REMINDER_LEAD_OPTIONS = listOf(0, 1, 2, 5)
        fun reminderLeadLabel(min: Int): String = if (min <= 0) "准点" else "提前 ${min} 分钟"
    }

    fun effectiveRecordMode(): Int = if (hasTvheadend) recordMode else RECORD_MODE_LOCAL

    fun favoriteKey(channel: Tvheadend.Channel): String {
        val scope = savedAddress.ifEmpty {
            m3uSources.firstOrNull { it.enabled }?.id
                ?: savedM3uUrl.ifEmpty { uploadedM3uName.ifEmpty { "local_m3u" } }
        }
        return "$scope|${channel.id}"
    }

    fun isFavorite(channel: Tvheadend.Channel?): Boolean =
        channel != null && connected && favorites.contains(favoriteKey(channel))

    fun reminderKey(program: Tvheadend.Program): String =
        "${program.channelId}|${program.start}|${program.title}"

    fun isReminded(program: Tvheadend.Program): Boolean =
        reminders.contains(reminderKey(program))

    fun dvrEntryFor(program: Tvheadend.Program): Tvheadend.DvrEntry? {
        return dvrEntries.firstOrNull { entry ->
            (entry.scheduled || entry.recording) && (
                (entry.eventId.isNotEmpty() && entry.eventId == program.id)
                    || (entry.channelId == program.channelId && kotlin.math.abs(entry.start - program.start) <= 120L)
                )
        }
    }

    fun isDvrScheduled(program: Tvheadend.Program): Boolean =
        dvrEntryFor(program) != null
            || (localRecordingChannelId == program.channelId && program.start <= clockEpochSec && program.end > clockEpochSec)

    fun canDvrRecord(program: Tvheadend.Program): Boolean {
        val isAiring = program.start <= clockEpochSec && program.end > clockEpochSec
        if (effectiveRecordMode() == RECORD_MODE_LOCAL || program.channelId.startsWith("m3u_")) {
            return isAiring
        }
        return hasTvheadend
            && program.id.isNotEmpty()
            && !program.id.startsWith("xmltv_")
            && program.id.all { it.isDigit() }
    }

    fun categories(): List<Pair<String, String>> {
        val map = LinkedHashMap<String, String>()
        map[FILTER_ALL] = "全部频道"
        map[FILTER_FAV] = "我的收藏"
        for (ch in channels) {
            for (tag in ch.tags) {
                map["tag:$tag"] = tag
            }
        }
        return map.entries.map { it.key to it.value }
    }

    fun visibleChannels(activeFilter: String = filter): List<Tvheadend.Channel> {
        if (activeFilter == FILTER_ALL) return channels
        return channels.filter { ch ->
            when {
                activeFilter == FILTER_FAV -> isFavorite(ch)
                activeFilter.startsWith("tag:") -> ch.tags.contains(activeFilter.substring(4))
                else -> true
            }
        }
    }

    fun currentProgram(channelId: String, nowSec: Long = clockEpochSec): Tvheadend.Program? =
        guide[channelId]?.firstOrNull { it.start <= nowSec && nowSec < it.end }

    fun nextProgram(channelId: String, nowSec: Long = clockEpochSec): Tvheadend.Program? =
        guide[channelId]?.firstOrNull { it.start > nowSec }

    fun hasMultipleSources(): Boolean =
        (if (hasTvheadend) 1 else 0) + m3uSources.count { it.enabled } > 1

    fun activeRouteOf(channel: Tvheadend.Channel? = tuned): Tvheadend.ChannelRoute? {
        if (channel == null || channel.routes.isEmpty()) return null
        return channel.routes.getOrNull(activeRouteIndex) ?: channel.routes.first()
    }

    fun logoUrlFor(channel: Tvheadend.Channel?): String {
        if (!showLogos || channel == null) return ""
        if (channel.logoUrl.isNotEmpty()) return channel.logoUrl
        return channelLogos[channel.id].orEmpty()
    }
}

@Stable
interface TvActions {
    fun setOsd(mode: OsdMode)
    fun selectFilter(filter: String)
    fun tune(channel: Tvheadend.Channel)
    fun toggleFavorite(channel: Tvheadend.Channel)
    fun setProgramAction(channel: Tvheadend.Channel, program: Tvheadend.Program, remind: Boolean, record: Boolean)
    fun openEpg(channelId: String?)
    fun selectEpgChannel(channelId: String)
    fun shiftGuideDay(delta: Int)
    fun refreshGuide()
    fun showEpgDetail(program: Tvheadend.Program?)
    fun openRecordings()
    fun refreshRecordings()
    fun playRecording(entry: Tvheadend.DvrEntry)
    fun toggleRecordingPlayPause()
    fun cancelRecording(entry: Tvheadend.DvrEntry)
    fun stopRecordingPlayback()
    fun cycleRatio(delta: Int)
    fun cycleAudio(delta: Int)
    fun cycleSubtitle(delta: Int)
    fun cycleDeinterlace(delta: Int)
    fun cycleHdrMode(delta: Int)
    fun cycleHlgFixMode(delta: Int)
    fun cycleSharpenMode(delta: Int)
    fun cycleVideoDecoderMode(delta: Int)
    fun cycleAudioDecoderMode(delta: Int)
    fun cycleRecordMode(delta: Int)
    fun toggleLiveRecording()
    fun cycleZapDirection(delta: Int)
    fun toggleBackRecall()
    fun cycleDigitTimeout(delta: Int)
    fun cycleReminderLead(delta: Int)
    fun toggleShowLogos()
    fun toggleWebRemote()
    fun cycleRoute(delta: Int)
    fun cycleM3uGroupMode(delta: Int)
    fun toggleMergeDuplicateChannels()
    fun toggleM3uSourceEnabled(sourceId: String)
    fun resyncServer()
    fun retryPlayback()
    fun exitApp()
    fun submitConnection(
        address: String,
        user: String,
        password: String,
        profile: String,
        m3uUrl: String,
        xmltvUrl: String,
    )
    fun cancelConnection()
    fun checkForUpdate(manual: Boolean)
    fun openUpdateDialog()
    fun startUpdateDownload()
    fun ignoreUpdateOnce()
    fun skipUpdateVersion()
    fun disableUpdateForever()
    fun showNotice(message: String)
}
