package com.tvhtv.app

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun formatReleaseNotesForTv(raw: String): String {
    if (raw.isBlank()) return "本次版本包含体验优化与问题修复。"
    val out = StringBuilder(raw.length)
    for (rawLine in raw.lineSequence()) {
        val line = rawLine.trim()
        if (line.startsWith("完整改动对比：") || line.startsWith("**Full Changelog**")) continue
        val cleaned = line
            .replace(Regex("^#{1,6}\\s+"), "")
            .replace(Regex("\\s*\\(`[0-9a-f]{6,10}`\\)\\s*$"), "")
            .replace("`", "")
        if (out.isNotEmpty()) out.append('\n')
        out.append(cleaned)
    }
    return out.toString().trim().ifEmpty { "本次版本包含体验优化与问题修复。" }
}
private val fmtTime = SimpleDateFormat("HH:mm", Locale.CHINA)
private val fmtDateShort = SimpleDateFormat("M月d日 E", Locale.CHINA)
private val fmtDay = SimpleDateFormat("M月d日", Locale.CHINA)

private fun formatClock(epochSec: Long): String = fmtTime.format(Date(epochSec * 1000L))
private fun formatRange(p: Tvheadend.Program): String = "${formatClock(p.start)}–${formatClock(p.end)}"

private val InfobarEnter = fadeIn(tween(110))
private val InfobarExit = fadeOut(tween(120))
private val ChannelsEnter = fadeIn(tween(90))
private val ChannelsExit = fadeOut(tween(80))
private val EpgEnter = fadeIn(tween(100))
private val EpgExit = fadeOut(tween(80))
private val MenuEnter = fadeIn(tween(90))
private val MenuExit = fadeOut(tween(80))
private val ConnectEnter = fadeIn(tween(150))
private val ConnectExit = fadeOut(tween(110))
private val PillEnter = fadeIn(tween(120))
private val PillExit = fadeOut(tween(120))
private val BadgeEnter = fadeIn(tween(100))
private val BadgeExit = fadeOut(tween(140))

private fun dayMidnightSec(offsetDays: Int): Long {
    val cal = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, offsetDays)
    }
    return cal.timeInMillis / 1000L
}

private fun formatGuideDay(offsetDays: Int): String {
    val label = fmtDay.format(Date(dayMidnightSec(offsetDays) * 1000L))
    return when (offsetDays) {
        0 -> "今天 $label"
        -1 -> "昨天 $label"
        1 -> "明天 $label"
        else -> label
    }
}

@Composable
fun TvOsdOverlay(
    state: TvUiState,
    actions: TvActions,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Enigma2 Bottom Floating Infobar (~14% height, never blocks center video)
        AnimatedVisibility(
            visible = state.osd == OsdMode.INFOBAR && (state.playingRecording != null || state.tuned != null),
            enter = InfobarEnter,
            exit = InfobarExit,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 18.dp),
        ) {
            val rec = state.playingRecording
            if (rec != null) {
                RecordingInfobarOsd(state = state, entry = rec)
            } else {
                state.tuned?.let { InfobarOsd(state = state, channel = it) }
            }
        }

        // 2. DIYP-Style Left Floating 2-Column Channel Drawer (~38% width, right 60%+ unobstructed)
        AnimatedVisibility(
            visible = state.osd == OsdMode.CHANNELS,
            enter = ChannelsEnter,
            exit = ChannelsExit,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 20.dp, top = 20.dp, bottom = 20.dp),
        ) {
            ChannelsDrawerOsd(state = state, actions = actions)
        }

        // 3. Enigma2 Bottom Semi-Transparent Wide EPG (~40% height, top 60% TV clear)
        AnimatedVisibility(
            visible = state.osd == OsdMode.EPG,
            enter = EpgEnter,
            exit = EpgExit,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 22.dp, vertical = 18.dp),
        ) {
            EnigmaEpgOsd(state = state, actions = actions)
        }

        // 3b. Unified Recordings Playback Overlay (Tvheadend Remote + Local Storage)
        AnimatedVisibility(
            visible = state.osd == OsdMode.RECORDINGS,
            enter = EpgEnter,
            exit = EpgExit,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            RecordingsOsd(state = state, actions = actions)
        }

        // 4. Right Floating Compact Menu (~26% width, left 72%+ TV clear)
        AnimatedVisibility(
            visible = state.osd == OsdMode.MENU,
            enter = MenuEnter,
            exit = MenuExit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 20.dp, end = 20.dp, bottom = 20.dp),
        ) {
            RightMenuOsd(state = state, actions = actions)
        }

        // 4a. Centered Live Sources Manager (per-source enable/disable + grouping & merge policy)
        AnimatedVisibility(
            visible = state.osd == OsdMode.SOURCES,
            enter = ConnectEnter,
            exit = ConnectExit,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp, vertical = 20.dp),
        ) {
            SourcesManagerOsd(state = state, actions = actions)
        }

        // 4b. Centered Software Update Dialog (4 options: 更新 / 忽略 / 本次版本不更新 / 永久不更新)
        var lastDialogRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
        if (state.availableUpdate != null) lastDialogRelease = state.availableUpdate
        AnimatedVisibility(
            visible = state.osd == OsdMode.UPDATE && state.availableUpdate != null,
            enter = ConnectEnter,
            exit = ConnectExit,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            (state.availableUpdate ?: lastDialogRelease)?.let {
                UpdateDialogOsd(state = state, release = it, actions = actions)
            }
        }

        // 4c. Centered Playback Failure Dialog (shown only after auto-retries are exhausted)
        AnimatedVisibility(
            visible = state.osd == OsdMode.PLAYBACK_ERROR,
            enter = ConnectEnter,
            exit = ConnectExit,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            PlaybackErrorDialogOsd(state = state, actions = actions)
        }

        // 5. Minimal Server Connection Card (first run or explicit server setup)
        AnimatedVisibility(
            visible = state.osd == OsdMode.CONNECT,
            enter = ConnectEnter,
            exit = ConnectExit,
            modifier = Modifier
                .align(Alignment.Center)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            ConnectCardOsd(state = state, actions = actions)
        }

        // Centered spinning loading/reconnecting pill (only on live canvas, debounced for fast zaps)
        val canShowSpinner = state.streamLoading
            && (state.osd == OsdMode.NONE || state.osd == OsdMode.INFOBAR)
        val loadingLabel = state.streamLoadingText ?: "正在缓冲…"
        var lastLoadingLabel by remember { mutableStateOf("正在缓冲…") }
        if (canShowSpinner) lastLoadingLabel = loadingLabel
        val isReconnecting = loadingLabel.contains("重新连接")
        var spinnerVisible by remember { mutableStateOf(false) }
        LaunchedEffect(canShowSpinner, isReconnecting) {
            if (!canShowSpinner) {
                spinnerVisible = false
            } else if (isReconnecting) {
                spinnerVisible = true
            } else {
                delay(320L)
                spinnerVisible = true
            }
        }
        AnimatedVisibility(
            visible = canShowSpinner && spinnerVisible,
            enter = PillEnter,
            exit = PillExit,
            modifier = Modifier.align(Alignment.Center),
        ) {
            StreamLoadingOverlay(label = if (canShowSpinner) loadingLabel else lastLoadingLabel)
        }

        // Single clean top-right slot: Background update download, Program EPG card, Update toast, or notice pill (never overlaps!)
        val showDownloadCard = state.downloadingUpdate
            && state.availableUpdate != null
            && state.osd != OsdMode.UPDATE
            && state.osd != OsdMode.CONNECT
        val showProgramAlert = !showDownloadCard
            && state.programAlert != null
            && (state.osd == OsdMode.NONE || (state.programAlert.isReminder && state.osd == OsdMode.INFOBAR))
            && state.badgeText.isNullOrEmpty()
        var lastProgramAlert by remember { mutableStateOf<ProgramAlert?>(null) }
        if (state.programAlert != null) lastProgramAlert = state.programAlert

        val showUpdateCard = !showDownloadCard
            && !showProgramAlert
            && state.showUpdateToast
            && state.availableUpdate != null
            && state.osd == OsdMode.NONE
            && state.badgeText.isNullOrEmpty()
        var lastUpdateRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
        if (state.availableUpdate != null) lastUpdateRelease = state.availableUpdate

        val downloadCardAlignment = if (state.osd == OsdMode.MENU) Alignment.TopCenter else Alignment.TopEnd
        AnimatedVisibility(
            visible = showDownloadCard,
            enter = BadgeEnter,
            exit = BadgeExit,
            modifier = Modifier
                .align(downloadCardAlignment)
                .padding(top = 18.dp, end = if (state.osd == OsdMode.MENU) 0.dp else 22.dp),
        ) {
            (state.availableUpdate ?: lastUpdateRelease)?.let { rel ->
                UpdateDownloadCard(
                    tag = rel.tag,
                    progress = state.updateProgress,
                    statusText = state.updateStatusText,
                    onClick = actions::openUpdateDialog,
                )
            }
        }

        AnimatedVisibility(
            visible = showProgramAlert,
            enter = BadgeEnter,
            exit = BadgeExit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 18.dp, end = 22.dp),
        ) {
            (state.programAlert ?: lastProgramAlert)?.let { ProgramAlertCard(alert = it) }
        }

        AnimatedVisibility(
            visible = showUpdateCard,
            enter = BadgeEnter,
            exit = BadgeExit,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 18.dp, end = 22.dp),
        ) {
            (state.availableUpdate ?: lastUpdateRelease)?.let {
                UpdateAlertCard(
                    release = it,
                    currentVersion = state.appVersion,
                    onClick = actions::openUpdateDialog,
                )
            }
        }

        val topRightText = when {
            showDownloadCard -> null
            !state.badgeText.isNullOrEmpty() -> state.badgeText
            !showProgramAlert
                && !showUpdateCard
                && !state.statusMessage.isNullOrEmpty()
                && !state.statusRetry
                && state.osd != OsdMode.CONNECT
                && state.osd != OsdMode.UPDATE
                && state.osd != OsdMode.PLAYBACK_ERROR
                && state.osd != OsdMode.MENU -> state.statusMessage
            else -> null
        }
        var lastTopRightText by remember { mutableStateOf("") }
        var lastTopRightIsBadge by remember { mutableStateOf(true) }
        if (!topRightText.isNullOrEmpty()) {
            lastTopRightText = topRightText
            lastTopRightIsBadge = !state.badgeText.isNullOrEmpty()
        }
        val noticeAlignment = if (state.osd == OsdMode.MENU) Alignment.TopCenter else Alignment.TopEnd
        AnimatedVisibility(
            visible = !topRightText.isNullOrEmpty(),
            enter = BadgeEnter,
            exit = BadgeExit,
            modifier = Modifier
                .align(noticeAlignment)
                .padding(top = 18.dp, end = if (state.osd == OsdMode.MENU) 0.dp else 22.dp),
        ) {
            val displayText = topRightText ?: lastTopRightText
            if (displayText.isNotEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(TvShapes.Pill)
                        .background(TvColors.Surface)
                        .border(0.8.dp, TvColors.Edge, TvShapes.Pill)
                        .padding(horizontal = 16.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = displayText,
                        color = if (lastTopRightIsBadge) TvColors.Text else TvColors.TextSub,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// =============================================================================
// 1. Enigma2 Bottom Floating Infobar
// =============================================================================

@Composable
private fun InfobarOsd(
    state: TvUiState,
    channel: Tvheadend.Channel,
) {
    val now = state.clockEpochSec
    val playing = remember(state.guide, channel.id, now / 30L) { state.currentProgram(channel.id, now) }
    val upcoming = remember(state.guide, channel.id, now / 30L) { state.nextProgram(channel.id, now) }
    val progress = if (playing != null && playing.end > playing.start) {
        ((now - playing.start).toFloat() / (playing.end - playing.start).toFloat()).coerceIn(0f, 1f)
    } else 0f

    val hasSubs = state.subtitleOptions.size > 1
    val selectedSub = state.subtitleOptions.firstOrNull { it.selected && it.group != null }
    val selectedAudio = state.audioOptions.firstOrNull { it.selected }
    val audioSpec = remember(selectedAudio?.label) {
        val raw = selectedAudio?.label.orEmpty()
        // Extract concise codec + channel spec (e.g. "AC3 5.1", "AAC", "MP2", "EAC3 5.1")
        val tokens = raw.split(' ').filter { it.isNotBlank() }
        val codecIdx = tokens.indexOfFirst {
            it == "AC3" || it == "EAC3" || it == "AAC" || it == "MP2" || it == "DTS" || it == "DRA" || it == "OPUS" || it == "FLAC"
        }
        if (codecIdx >= 0) tokens.drop(codecIdx).joinToString(" ") else ""
    }
    val subBadge = remember(hasSubs, selectedSub?.label) {
        when {
            selectedSub != null -> selectedSub.label
            hasSubs -> "字幕关"
            else -> ""
        }
    }
    val diagBadges = remember(
        state.streamDiagnostics,
        state.streamMeta,
        audioSpec,
        subBadge,
        channel.tags,
        channel.routes.size,
        state.activeRouteIndex,
        state.savedProfile,
    ) {
        buildList(12) {
            if (state.streamDiagnostics.isNotEmpty()) {
                addAll(state.streamDiagnostics)
            } else if (state.streamMeta.isNotEmpty()) {
                for (part in state.streamMeta.split(" · ")) {
                    if (part.isNotBlank()) add(part)
                }
            }
            if (channel.routes.size > 1) {
                val rIdx = state.activeRouteIndex.coerceIn(0, channel.routes.lastIndex)
                add("线路 ${rIdx + 1}/${channel.routes.size}")
            }
            if (audioSpec.isNotEmpty()) {
                add(audioSpec)
            }
            if (subBadge.isNotEmpty()) {
                add(subBadge)
            }
            if (isEmpty()) {
                if (channel.tags.isNotEmpty()) add(channel.tags[0])
                else if (state.savedProfile.isNotEmpty()) add(state.savedProfile)
            }
        }
    }
    val clockText = remember(now / 60L) { formatClock(now) }
    val dateText = remember(now / 60L) { fmtDateShort.format(Date(now * 1000L)) }
    val isFav = state.isFavorite(channel)

    // Two-row modern glass Infobar (~+22% taller than before):
    // Top ~72%: Channel + EPG Program/Progress + Clock
    // Bottom ~28%: Full media diagnostics bar (res/fps/codec, bit depth/color space/transfer, decoder, audio, subtitles, GPU filters)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        // ── Top Row (~72%): Channel + Program + Clock ─────────────────────────
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.72f),
        ) {
            val logoUrl = state.logoUrlFor(channel)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.widthIn(min = 148.dp, max = if (logoUrl.isNotEmpty()) 356.dp else 304.dp),
            ) {
                if (channel.number.isNotEmpty()) {
                    Text(
                        text = channel.number,
                        color = TvColors.Accent,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(12.dp))
                }
                if (logoUrl.isNotEmpty()) {
                    ChannelLogoImage(
                        url = logoUrl,
                        slotWidth = 44.dp,
                        slotHeight = 28.dp,
                        trailingSpace = 10.dp,
                    )
                }
                Column(
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.widthIn(max = 240.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = channel.name,
                            color = TvColors.Text,
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    initialDelayMillis = 1200,
                                    velocity = 28.dp,
                                ),
                        )
                        if (state.localRecordingChannelId != null) {
                            Spacer(Modifier.width(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(TvShapes.Pill)
                                    .background(Color(0x33F87171))
                                    .border(0.6.dp, Color(0x70F87171), TvShapes.Pill)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                TvGlyph("record", TvColors.Error, Modifier.size(9.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "本地录制中",
                                    color = TvColors.Error,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (channel.tags.isNotEmpty()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = channel.tags[0],
                            color = TvColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HairlineVertical(height = 42.dp, horizontalPadding = 16.dp)

            // Center: Current program + thin pill progress bar + Next program
            Column(
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = playing?.title ?: "暂无节目信息",
                        color = TvColors.Text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (playing != null) {
                        val remMin = maxOf(1L, (playing.end - now + 59L) / 60L)
                        val rangeLabel = remember(playing.start, playing.end) { formatRange(playing) }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "$rangeLabel   +${remMin}分",
                            color = TvColors.TextSub,
                            fontSize = 11.sp,
                            maxLines = 1,
                        )
                    }
                }

                Spacer(Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(TvShapes.Track)
                        .background(TvColors.Track),
                ) {
                    if (progress > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(progress)
                                .clip(TvShapes.Track)
                                .background(TvColors.Accent),
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (upcoming != null) {
                        Text(
                            text = "随后",
                            color = TvColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = upcoming.title,
                            color = TvColors.TextSub,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val nextStart = remember(upcoming.start) { formatClock(upcoming.start) }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = nextStart,
                            color = TvColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                        )
                    } else {
                        Text(
                            text = "OK 频道列表   ·   → 电子节目单   ·   ← 隐藏信息",
                            color = TvColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            HairlineVertical(height = 42.dp, horizontalPadding = 16.dp)

            // Right: Centered Clock + Date + Favorite Star
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.widthIn(min = 90.dp),
            ) {
                Text(
                    text = clockText,
                    color = TvColors.Text,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = if (isFav) "★ $dateText" else dateText,
                    color = if (isFav) TvColors.Fav else TvColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                )
            }
        }

        // ── Subtle Hairline Divider ───────────────────────────────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp)
                .height(0.6.dp)
                .background(TvColors.Hairline),
        )

        // ── Bottom Row (~28%): Media Color / BitDepth / Decoder / Subtitle Bar ─
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.28f),
        ) {
            if (diagBadges.isEmpty()) {
                Text(
                    text = "正在解析音视频流与色彩参数…",
                    color = TvColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            } else {
                for (idx in diagBadges.indices) {
                    val badge = diagBadges[idx]
                    val isPrimary = idx == 0 && (state.streamDiagnostics.isNotEmpty() || state.streamMeta.isNotEmpty())
                    val isHighlight = badge.contains("HLG") || badge.contains("HDR") || badge.startsWith("DV")
                        || badge.startsWith("软解") || badge.contains("DRA软解") || badge.contains("CAS锐化")
                    val isSubOn = badge == subBadge && selectedSub != null
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(TvShapes.Pill)
                            .background(
                                when {
                                    isPrimary -> TvColors.ActiveBg
                                    isHighlight -> Color(0x2AE8BE5A)
                                    isSubOn -> Color(0x285FA8F5)
                                    else -> TvColors.PillBg
                                },
                            )
                            .border(
                                0.6.dp,
                                when {
                                    isPrimary -> Color(0x455FA8F5)
                                    isHighlight -> Color(0x45E8BE5A)
                                    isSubOn -> Color(0x455FA8F5)
                                    else -> TvColors.PillBorder
                                },
                                TvShapes.Pill,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                    ) {
                        Text(
                            text = badge,
                            color = when {
                                isPrimary -> TvColors.Accent
                                isHighlight -> TvColors.Fav
                                isSubOn -> TvColors.Text
                                else -> TvColors.TextSub
                            },
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun formatDurationClock(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L)) / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

@Composable
private fun RecordingInfobarOsd(
    state: TvUiState,
    entry: Tvheadend.DvrEntry,
) {
    val now = state.clockEpochSec
    val posMs = state.recordingPosMs.coerceAtLeast(0L)
    val durMs = state.recordingDurMs.coerceAtLeast(0L)
    val progress = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
    val remainingMs = if (durMs > posMs) durMs - posMs else 0L
    val seekDeltaMs = state.recordingSeekDeltaMs
    val isScrubbing = seekDeltaMs != 0L
    val isPaused = state.recordingPaused

    val selectedAudio = remember(state.audioOptions) { state.audioOptions.firstOrNull { it.selected } }
    val selectedSub = remember(state.subtitleOptions) {
        state.subtitleOptions.firstOrNull { it.selected && it.group != null }
    }
    val hasSubs = remember(state.subtitleOptions) { state.subtitleOptions.any { it.group != null } }
    val audioSpec = remember(selectedAudio?.label) {
        val raw = selectedAudio?.label.orEmpty()
        val tokens = raw.split(' ').filter { it.isNotBlank() }
        val codecIdx = tokens.indexOfFirst {
            it == "AC3" || it == "EAC3" || it == "AAC" || it == "MP2" || it == "DTS" || it == "DRA" || it == "OPUS" || it == "FLAC"
        }
        if (codecIdx >= 0) tokens.drop(codecIdx).joinToString(" ") else ""
    }
    val subBadge = remember(hasSubs, selectedSub?.label) {
        when {
            selectedSub != null -> selectedSub.label
            hasSubs -> "字幕关"
            else -> ""
        }
    }
    val techBadges = remember(state.streamMeta, audioSpec, subBadge) {
        buildList(5) {
            if (state.streamMeta.isNotEmpty()) {
                for (part in state.streamMeta.split(" · ")) {
                    if (part.isNotBlank()) add(part)
                }
            }
            if (audioSpec.isNotEmpty()) add(audioSpec)
            if (subBadge.isNotEmpty()) add(subBadge)
        }
    }
    val channelObj = remember(state.channels, entry.channelId) {
        state.channels.firstOrNull { it.id == entry.channelId }
    }
    val logoUrl = state.logoUrlFor(channelObj)
    val clockText = remember(now / 60L) { formatClock(now) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        // Left: Play/Pause Status + DVR Tag + Channel Logo/Name + Video/Audio/Sub Tech Badges
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.widthIn(min = 164.dp, max = 356.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(if (isPaused) Color(0x33E8BE5A) else TvColors.ActiveBg)
                    .border(0.8.dp, if (isPaused) TvColors.Fav else TvColors.Accent, RoundedCornerShape(17.dp)),
            ) {
                TvGlyph(
                    name = if (isPaused) "play" else "pause",
                    tint = if (isPaused) TvColors.Fav else TvColors.Accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.widthIn(max = 290.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(TvShapes.Badge)
                            .background(if (isPaused) Color(0x2EE8BE5A) else Color(0x2EF87171))
                            .border(0.6.dp, if (isPaused) Color(0x55E8BE5A) else Color(0x55F87171), TvShapes.Badge)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = if (isPaused) "已暂停" else "回放",
                            color = if (isPaused) TvColors.Fav else TvColors.Error,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    if (logoUrl.isNotEmpty()) {
                        ChannelLogoImage(
                            url = logoUrl,
                            slotWidth = 28.dp,
                            slotHeight = 17.dp,
                            trailingSpace = 5.dp,
                        )
                    }
                    Text(
                        text = entry.channelName.ifEmpty { "录制回看" },
                        color = TvColors.Text,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (techBadges.isNotEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        techBadges.take(4).forEachIndexed { idx, badge ->
                            val isRes = idx == 0
                            val isSub = badge == subBadge && subBadge.isNotEmpty()
                            val bg = when {
                                isRes -> Color(0x285FA8F5)
                                isSub && selectedSub != null -> Color(0x26E8BE5A)
                                else -> TvColors.PillBg
                            }
                            val fg = when {
                                isRes -> TvColors.Accent
                                isSub && selectedSub != null -> TvColors.Fav
                                else -> TvColors.TextSub
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(TvShapes.Badge)
                                    .background(bg)
                                    .border(0.6.dp, TvColors.Edge, TvShapes.Badge)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = badge,
                                    color = fg,
                                    fontSize = 9.5.sp,
                                    fontWeight = if (isRes) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        HairlineVertical(height = 48.dp, horizontalPadding = 16.dp)

        // Center: Recording Title + Modern Scrub Capsule + Smooth Seekbar + Time Readout + Legend
        Column(
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp),
            ) {
                Text(
                    text = entry.title,
                    color = TvColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isScrubbing) {
                    Spacer(Modifier.width(8.dp))
                    val forward = seekDeltaMs > 0L
                    val deltaAccent = if (forward) TvColors.Accent else TvColors.Fav
                    val deltaBg = if (forward) Color(0x305FA8F5) else Color(0x30E8BE5A)
                    val deltaBorder = if (forward) Color(0x705FA8F5) else Color(0x70E8BE5A)
                    val deltaLabel = (if (forward) "+" else "-") + formatDurationClock(kotlin.math.abs(seekDeltaMs))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .height(22.dp)
                            .clip(TvShapes.Pill)
                            .background(deltaBg)
                            .border(0.8.dp, deltaBorder, TvShapes.Pill)
                            .padding(horizontal = 9.dp),
                    ) {
                        TvGlyph(
                            name = if (forward) "fast-forward" else "rewind",
                            tint = deltaAccent,
                            modifier = Modifier.size(11.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = deltaLabel,
                            color = deltaAccent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (durMs > 0L) "${formatDurationClock(posMs)} / ${formatDurationClock(durMs)}" else formatDurationClock(posMs),
                    color = if (isScrubbing) TvColors.Text else TvColors.TextSub,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }

            Spacer(Modifier.height(8.dp))

            // Tactile seek progress bar with constant-size thumb (zero vertical twitch)
            BoxWithConstraints(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp),
            ) {
                val trackColor = TvColors.Track
                val fillColor = when {
                    isScrubbing && seekDeltaMs < 0L -> TvColors.Fav
                    isPaused -> TvColors.Fav
                    else -> TvColors.Accent
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(TvShapes.Track)
                        .background(trackColor),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progress)
                            .clip(TvShapes.Track)
                            .background(fillColor),
                    )
                }
                val thumbSize = 11.dp
                val maxOffset = (maxWidth - thumbSize).coerceAtLeast(0.dp)
                Box(
                    modifier = Modifier
                        .padding(start = maxOffset * progress)
                        .size(thumbSize)
                        .clip(TvShapes.Pill)
                        .background(TvColors.Text)
                        .border(1.5.dp, fillColor, TvShapes.Pill),
                )
            }

            Spacer(Modifier.height(8.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp),
            ) {
                Text(
                    text = "OK 暂停/继续   ·   ←/→ 拉动进度（长按加速）   ·   菜单 音轨/字幕/画幅   ·   连按两次返回回直播",
                    color = TvColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        HairlineVertical(height = 48.dp, horizontalPadding = 16.dp)

        // Right: Wall Clock + Remaining Duration
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.widthIn(min = 90.dp),
        ) {
            Text(
                text = clockText,
                color = TvColors.Text,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = if (durMs > 0L) "剩余 ${formatDurationClock(remainingMs)}" else "录像回放",
                color = if (isPaused) TvColors.Fav else TvColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ProgramAlertCard(
    alert: ProgramAlert,
) {
    val rangeLabel = remember(alert.current.start, alert.current.end) { formatRange(alert.current) }
    val nextStart = remember(alert.next?.start) { alert.next?.let { formatClock(it.start) } ?: "" }

    Column(
        modifier = Modifier
            .widthIn(min = 280.dp, max = 348.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(TvShapes.Badge)
                    .background(if (alert.isReminder) Color(0x2AE8BE5A) else TvColors.ActiveBg)
                    .border(0.6.dp, if (alert.isReminder) Color(0x55E8BE5A) else Color(0x555FA8F5), TvShapes.Badge)
                    .padding(horizontal = 6.5.dp, vertical = 2.5.dp),
            ) {
                Text(
                    text = when {
                        alert.isReminder && alert.leadMinutes > 0 -> "${alert.leadMinutes}分钟后开播"
                        alert.isReminder -> "预约开播"
                        else -> "正在播出"
                    },
                    color = if (alert.isReminder) TvColors.Fav else TvColors.Accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (alert.logoUrl.isNotEmpty()) {
                ChannelLogoImage(
                    url = alert.logoUrl,
                    slotWidth = 28.dp,
                    slotHeight = 17.dp,
                    trailingSpace = 6.dp,
                )
            }
            Text(
                text = if (alert.channelNumber.isNotEmpty()) "${alert.channelNumber} ${alert.channelName}" else alert.channelName,
                color = TvColors.TextSub,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = rangeLabel,
                color = TvColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }

        Spacer(Modifier.height(7.dp))
        Text(
            text = alert.current.title,
            color = TvColors.Text,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (alert.current.description.isNotEmpty()) {
            Spacer(Modifier.height(5.dp))
            Text(
                text = alert.current.description,
                color = TvColors.TextSub,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (alert.isReminder) {
            val countdown = remember(alert.triggeredAtMs, alert.channelId, alert.current.id) { Animatable(1f) }
            LaunchedEffect(alert.triggeredAtMs, alert.channelId, alert.current.id) {
                countdown.snapTo(1f)
                countdown.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 15_000, easing = LinearEasing),
                )
            }
            Spacer(Modifier.height(7.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TvGlyph("bell", TvColors.Fav, Modifier.size(12.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "按 OK / 回车键立即切换到此频道",
                    color = TvColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(7.dp))
            LinearProgressIndicator(
                progress = { countdown.value },
                color = TvColors.Fav,
                trackColor = TvColors.Track,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(TvShapes.Compact),
            )
        }

        if (alert.next != null) {
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "随后",
                    color = TvColors.TextMuted,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = alert.next.title,
                    color = TvColors.TextSub,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = nextStart,
                    color = TvColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

// =============================================================================
// 2. DIYP-Style Left Floating 2-Column Channel Drawer
// =============================================================================

@Composable
private fun ChannelsDrawerOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val categories = remember(state.channels) { state.categories() }
    val activeFilter = if (categories.any { it.first == state.filter }) state.filter else TvUiState.FILTER_ALL
    val visible = remember(state.channels, state.favorites, activeFilter) { state.visibleChannels(activeFilter) }
    val nowTitles = remember(state.guide, state.clockEpochSec / 60L) {
        val now = state.clockEpochSec
        buildMap(state.guide.size) {
            for ((chId, list) in state.guide) {
                val title = list.firstOrNull { it.start <= now && now < it.end }?.title
                if (title != null) put(chId, title)
            }
        }
    }

    val targetIdx = remember(visible, state.tuned?.id) {
        visible.indexOfFirst { it.id == state.tuned?.id }.let { if (it >= 0) it else 0 }
    }
    val targetChannelId = visible.getOrNull(targetIdx)?.id

    val catListState = rememberLazyListState()
    // Open directly at the playing channel on frame 0 (zero scroll jump / lag)
    val chanListState = rememberLazyListState(
        initialFirstVisibleItemIndex = maxOf(0, targetIdx - 2),
    )

    val catRequesters = remember(categories) { categories.associate { it.first to FocusRequester() } }
    val targetChannelRequester = remember { FocusRequester() }

    var focusChannelSignal by remember { mutableIntStateOf(1) }
    val focusedChannelRef = remember { arrayOfNulls<String>(1) }

    LaunchedEffect(focusChannelSignal) {
        if (focusChannelSignal <= 0) return@LaunchedEffect
        if (targetChannelId != null) {
            val alreadyVisible = chanListState.layoutInfo.visibleItemsInfo.any { it.key == targetChannelId }
            if (!alreadyVisible) {
                chanListState.scrollToItem(maxOf(0, targetIdx - 2))
            }
            repeat(10) { attempt ->
                withFrameNanos { }
                val laidOut = chanListState.layoutInfo.visibleItemsInfo.any { it.key == targetChannelId }
                if (laidOut) {
                    val requested = runCatching {
                        targetChannelRequester.requestFocus()
                        true
                    }.getOrDefault(false)
                    if (requested && focusedChannelRef[0] == targetChannelId) return@LaunchedEffect
                }
                delay(if (attempt < 4) 18L else 36L)
            }
        } else {
            repeat(6) {
                withFrameNanos { }
                val ok = runCatching {
                    catRequesters[activeFilter]?.requestFocus()
                    true
                }.getOrDefault(false)
                if (ok) return@LaunchedEffect
                delay(24L)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.37f)
            .widthIn(min = 316.dp, max = 376.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.SurfaceDark),
    ) {
        // Left column: Clean centered category rail (no counts, no borders)
        LazyColumn(
            state = catListState,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            modifier = Modifier
                .width(98.dp)
                .fillMaxHeight()
                .background(TvColors.SurfaceDark),
        ) {
            items(categories, key = { it.first }, contentType = { "category" }) { (key, label) ->
                val requester = catRequesters[key] ?: remember(key) { FocusRequester() }
                CategoryRow(
                    label = label,
                    isActive = key == activeFilter,
                    hasVisibleChannels = visible.isNotEmpty(),
                    focusRequester = requester,
                    onSelect = {
                        if (key != state.filter) actions.selectFilter(key)
                    },
                    onMoveRight = {
                        if (visible.isNotEmpty()) focusChannelSignal++
                    },
                )
            }
        }

        Box(Modifier.width(1.dp).fillMaxHeight().background(TvColors.Hairline))

        // Right column: Clean full-height channel list (no redundant header/count box or footer)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(TvColors.SurfaceLight),
        ) {
            if (visible.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize().padding(14.dp),
                ) {
                    Text(
                        text = if (state.channels.isEmpty()) "暂无可用频道" else "暂无收藏频道",
                        color = TvColors.TextMuted,
                        fontSize = 12.5.sp,
                    )
                }
            } else {
                val hasAnyLogo = remember(visible, state.showLogos, state.channelLogos) {
                    state.showLogos && visible.any { state.logoUrlFor(it).isNotEmpty() }
                }
                LazyColumn(
                    state = chanListState,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val showMultiSourceBadges = state.hasMultipleSources()
                    items(visible, key = { it.id }, contentType = { "channel" }) { ch ->
                        val playing = state.tuned?.id == ch.id
                        val fav = state.isFavorite(ch)
                        val progTitle = nowTitles[ch.id]
                        val srcBadge = when {
                            !state.mergeDuplicateChannels && showMultiSourceBadges && ch.sourceName.isNotEmpty() -> ch.sourceName
                            state.mergeDuplicateChannels && ch.routes.size > 1 -> "${ch.routes.size}源"
                            else -> null
                        }
                        ChannelRow(
                            number = ch.number,
                            name = ch.name,
                            logoUrl = state.logoUrlFor(ch),
                            reserveLogoSlot = hasAnyLogo,
                            programTitle = progTitle,
                            sourceBadge = srcBadge,
                            isPlaying = playing,
                            isFavorite = fav,
                            focusRequester = if (ch.id == targetChannelId) targetChannelRequester else null,
                            onFocused = { focusedChannelRef[0] = ch.id },
                            onMoveLeft = {
                                focusChannelSignal = 0
                                focusedChannelRef[0] = null
                                runCatching { catRequesters[activeFilter]?.requestFocus() }
                            },
                            onMoveRight = { actions.openEpg(ch.id) },
                            onToggleFav = { actions.toggleFavorite(ch) },
                            onClick = {
                                if (playing) actions.setOsd(OsdMode.NONE)
                                else actions.tune(ch)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryRow(
    label: String,
    isActive: Boolean,
    hasVisibleChannels: Boolean,
    focusRequester: FocusRequester,
    onSelect: () -> Unit,
    onMoveRight: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(TvShapes.Compact)
            .background(
                when {
                    isFocused -> TvColors.FocusBg
                    isActive -> TvColors.ActiveBg
                    else -> Color.Transparent
                },
            )
            .focusRequester(focusRequester)
            .onFocusChanged { fs ->
                isFocused = fs.isFocused
                if (fs.isFocused) onSelect()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        onSelect()
                        if (hasVisibleChannels) onMoveRight()
                        true
                    }
                    else -> false
                }
            }
            .clickable {
                onSelect()
                if (hasVisibleChannels) onMoveRight()
            }
            .padding(horizontal = 8.dp),
    ) {
        Text(
            text = label,
            color = when {
                isFocused -> TvColors.Text
                isActive -> TvColors.Accent
                else -> TvColors.TextSub
            },
            fontSize = 13.sp,
            fontWeight = if (isFocused || isActive) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.basicMarquee(
                iterations = Int.MAX_VALUE,
                repeatDelayMillis = 1200,
                initialDelayMillis = 700,
                velocity = 28.dp,
            ),
        )
    }
}

@Composable
private fun ChannelRow(
    number: String,
    name: String,
    logoUrl: String,
    reserveLogoSlot: Boolean,
    programTitle: String?,
    sourceBadge: String?,
    isPlaying: Boolean,
    isFavorite: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit,
    onToggleFav: () -> Unit,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(TvShapes.Compact)
            .background(
                when {
                    isFocused -> TvColors.FocusBg
                    isPlaying -> TvColors.ActiveBg
                    else -> Color.Transparent
                },
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { fs ->
                isFocused = fs.isFocused
                if (fs.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                        onMoveLeft()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        onMoveRight()
                        true
                    }
                    AndroidKeyEvent.KEYCODE_PROG_YELLOW -> {
                        onToggleFav()
                        true
                    }
                    else -> false
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
    ) {
        if (number.isNotEmpty()) {
            Text(
                text = number,
                color = when {
                    isFocused -> TvColors.Text
                    isPlaying -> TvColors.Accent
                    else -> TvColors.TextSub
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.width(32.dp),
            )
        }
        if (logoUrl.isNotEmpty() || reserveLogoSlot) {
            ChannelLogoImage(
                url = logoUrl,
                slotWidth = 34.dp,
                slotHeight = 20.dp,
                trailingSpace = 8.dp,
                reserveSlot = reserveLogoSlot,
            )
        }
        Column(
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val scrollName = isFocused || isPlaying
                Text(
                    text = name,
                    color = if (isFocused || !isPlaying) TvColors.Text else TvColors.Accent,
                    fontSize = 13.5.sp,
                    fontWeight = if (isFocused || isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = if (scrollName) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .then(
                            if (scrollName) {
                                Modifier.basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    repeatDelayMillis = 1200,
                                    initialDelayMillis = 600,
                                    velocity = 32.dp,
                                )
                            } else Modifier,
                        ),
                )
                if (!sourceBadge.isNullOrEmpty()) {
                    Spacer(Modifier.width(5.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .widthIn(max = 58.dp)
                            .clip(TvShapes.Badge)
                            .background(if (isFocused) Color(0x33FFFFFF) else TvColors.PillBg)
                            .padding(horizontal = 5.dp, vertical = 1.5.dp),
                    ) {
                        Text(
                            text = sourceBadge,
                            color = if (isFocused) TvColors.Text else TvColors.TextMuted,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (programTitle != null) {
                Spacer(Modifier.height(1.dp))
                val scrollProg = isFocused || isPlaying
                Text(
                    text = programTitle,
                    color = if (isFocused) TvColors.TextFocusSub else TvColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = if (scrollProg) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = if (scrollProg) {
                        Modifier.basicMarquee(
                            iterations = Int.MAX_VALUE,
                            repeatDelayMillis = 1200,
                            initialDelayMillis = 800,
                            velocity = 30.dp,
                        )
                    } else Modifier,
                )
            }
        }
        if (isPlaying) {
            Spacer(Modifier.width(6.dp))
            TvGlyph("live", if (isFocused) TvColors.Text else TvColors.Accent, Modifier.size(14.dp))
        } else if (isFavorite) {
            Spacer(Modifier.width(6.dp))
            TvGlyph("star-filled", if (isFocused) TvColors.Text else TvColors.Fav, Modifier.size(11.dp))
        }
    }
}

// =============================================================================
// 3. Enigma2 Bottom Semi-Transparent Wide EPG (~40% height, top 60% TV clear)
// =============================================================================

@Composable
private fun EnigmaEpgOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val activeChanId = state.epgChannelId ?: state.tuned?.id ?: state.channels.firstOrNull()?.id
    val station = remember(state.channels, activeChanId) {
        state.channels.firstOrNull { it.id == activeChanId }
    }

    val dayPrograms = remember(state.guide, activeChanId, state.guideOffset) {
        if (activeChanId == null) emptyList()
        else {
            val dayStart = dayMidnightSec(state.guideOffset)
            val dayEnd = dayMidnightSec(state.guideOffset + 1)
            state.guide[activeChanId].orEmpty().filter { it.end > dayStart && it.start < dayEnd }
        }
    }
    val dayLabel = remember(state.guideOffset) { formatGuideDay(state.guideOffset) }
    val clockLabel = remember(state.clockEpochSec / 60L) { formatClock(state.clockEpochSec) }

    val initChanIdx = remember(state.channels) {
        state.channels.indexOfFirst { it.id == activeChanId }.let { if (it >= 0) it else 0 }
    }
    val initProgIdx = remember(dayPrograms) {
        val now = state.clockEpochSec
        dayPrograms.indexOfFirst { it.start <= now && it.end > now }.let { if (it >= 0) it else 0 }
    }
    val chanListState = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, initChanIdx - 2))
    val progListState = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, initProgIdx - 1))
    val activeChanReq = remember { FocusRequester() }
    val progRequesters = remember(dayPrograms) { dayPrograms.associate { it.id to FocusRequester() } }
    val prevBtnReq = remember { FocusRequester() }
    val nextBtnReq = remember { FocusRequester() }
    val refreshBtnReq = remember { FocusRequester() }

    var pendingChannelPreview by remember { mutableStateOf<String?>(null) }
    val focusedProgramDescState = remember { mutableStateOf("") }
    val lastSelectedProgramRef = remember { arrayOfNulls<String>(1) }
    val wasShowingDetailRef = remember { BooleanArray(1) }
    var lockLeftRailFocus by remember { mutableStateOf(false) }
    val suppressPreviewUntilRef = remember { LongArray(1) }
    var focusProgTrigger by remember { mutableIntStateOf(0) }
    val initialFocusedRef = remember { BooleanArray(1) }

    // Smooth debounced channel preview when scrolling EPG channel column
    LaunchedEffect(pendingChannelPreview, state.epgDetail) {
        if (state.epgDetail != null) return@LaunchedEffect
        val target = pendingChannelPreview ?: return@LaunchedEffect
        delay(90)
        if (System.currentTimeMillis() >= suppressPreviewUntilRef[0] && target != state.epgChannelId) {
            lastSelectedProgramRef[0] = null
            actions.selectEpgChannel(target)
        }
    }

    // Focus target program cleanly without disturbing scroll position when returning from detail
    LaunchedEffect(activeChanId, dayPrograms.size, focusProgTrigger, state.epgDetail) {
        if (state.epgDetail != null) {
            wasShowingDetailRef[0] = true
            lockLeftRailFocus = true
            suppressPreviewUntilRef[0] = System.currentTimeMillis() + 600L
            return@LaunchedEffect
        }
        val returningFromDetail = wasShowingDetailRef[0]
        if (returningFromDetail) {
            wasShowingDetailRef[0] = false
            pendingChannelPreview = null
            suppressPreviewUntilRef[0] = System.currentTimeMillis() + 600L
        }
        val now = state.clockEpochSec
        val pIdx = lastSelectedProgramRef[0]
            ?.let { id -> dayPrograms.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: dayPrograms.indexOfFirst { it.start <= now && it.end > now }.let { if (it >= 0) it else 0 }
        val targetId = dayPrograms.getOrNull(pIdx)?.id
        // Never force-scroll when returning from detail if the program row is already visible!
        if (targetId != null && !returningFromDetail) {
            val alreadyVisible = progListState.layoutInfo.visibleItemsInfo.any { it.key == targetId }
            if (!alreadyVisible) {
                progListState.scrollToItem(maxOf(0, pIdx - 1))
            }
        }
        if (!initialFocusedRef[0] || focusProgTrigger > 0 || returningFromDetail) {
            initialFocusedRef[0] = true
            if (targetId != null) {
                repeat(10) { attempt ->
                    withFrameNanos { }
                    val laidOut = progListState.layoutInfo.visibleItemsInfo.any { it.key == targetId }
                    if (laidOut) {
                        val ok = runCatching {
                            progRequesters[targetId]?.requestFocus()
                            true
                        }.getOrDefault(false)
                        if (ok) {
                            lockLeftRailFocus = false
                            return@LaunchedEffect
                        }
                    }
                    delay(if (attempt < 4) 18L else 36L)
                }
            } else if (activeChanId != null) {
                lockLeftRailFocus = false
                withFrameNanos { }
                runCatching { activeChanReq.requestFocus() }
            } else {
                lockLeftRailFocus = false
                withFrameNanos { }
                runCatching { refreshBtnReq.requestFocus() }
            }
        }
        lockLeftRailFocus = false
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.41f)
            .heightIn(min = 204.dp, max = 248.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel),
    ) {
        // Slim Enigma2 top header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .background(TvColors.SurfaceHeader)
                .padding(horizontal = 14.dp),
        ) {
            Text(
                text = "EPG",
                color = TvColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = station?.let { if (it.number.isEmpty()) it.name else "${it.number}  ${it.name}" }.orEmpty(),
                color = TvColors.Text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            CompactPill("前一天", prevBtnReq, leadingIcon = "chevron-left") { actions.shiftGuideDay(-1) }
            Spacer(Modifier.width(6.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(26.dp)
                    .clip(TvShapes.Pill)
                    .background(TvColors.ActiveBg)
                    .border(0.6.dp, Color(0x455FA8F5), TvShapes.Pill)
                    .padding(horizontal = 10.dp),
            ) {
                Text(
                    text = dayLabel,
                    color = TvColors.Accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.width(6.dp))
            CompactPill("后一天", nextBtnReq, trailingIcon = "chevron-right") { actions.shiftGuideDay(1) }
            Spacer(Modifier.width(6.dp))
            CompactPill("刷新", refreshBtnReq, leadingIcon = "sync") { actions.refreshGuide() }
            Spacer(Modifier.width(12.dp))
            Text(
                text = clockLabel,
                color = TvColors.TextSub,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))

        // Body: Left mini channel rail | Right translucent schedule list
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val allowLeftFocus = state.epgDetail == null && !lockLeftRailFocus
            val hasAnyEpgLogo = remember(state.channels, state.showLogos, state.channelLogos) {
                state.showLogos && state.channels.any { state.logoUrlFor(it).isNotEmpty() }
            }
            LazyColumn(
                state = chanListState,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
                modifier = Modifier
                    .width(196.dp)
                    .fillMaxHeight()
                    .background(TvColors.SurfaceColumn),
            ) {
                items(state.channels, key = { it.id }, contentType = { "epg_channel" }) { ch ->
                    EpgChannelRow(
                        number = ch.number,
                        name = ch.name,
                        logoUrl = state.logoUrlFor(ch),
                        reserveLogoSlot = hasAnyEpgLogo,
                        isSelected = ch.id == activeChanId,
                        canFocus = allowLeftFocus,
                        focusRequester = if (ch.id == activeChanId) activeChanReq else null,
                        onPreview = {
                            if (state.epgDetail == null && System.currentTimeMillis() >= suppressPreviewUntilRef[0]) {
                                pendingChannelPreview = ch.id
                            }
                        },
                        onMoveRight = {
                            pendingChannelPreview = null
                            if (ch.id != state.epgChannelId) actions.selectEpgChannel(ch.id)
                            focusProgTrigger++
                        },
                        onClick = { actions.tune(ch) },
                    )
                }
            }

            Box(Modifier.width(1.dp).fillMaxHeight().background(TvColors.Hairline))

            // Right pane: schedule list stays mounted while detail overlays cleanly on top
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val detail = state.epgDetail
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = if (detail == null) 1f else 0f },
                ) {
                    if (dayPrograms.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp),
                        ) {
                            val msg = when {
                                state.loadingGuide -> "正在同步节目单…"
                                state.guideError != null -> state.guideError
                                else -> "当天暂无节目数据"
                            }
                            Text(
                                text = msg,
                                color = if (state.guideError != null) TvColors.Error else TvColors.TextMuted,
                                fontSize = 12.5.sp,
                            )
                        }
                    } else {
                        LazyColumn(
                            state = progListState,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(1.dp),
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        ) {
                            items(dayPrograms, key = { it.id }, contentType = { "epg_program" }) { p ->
                                val requester = progRequesters[p.id] ?: remember(p.id) { FocusRequester() }
                                val now = state.clockEpochSec
                                val airing = p.start <= now && p.end > now
                                val progress = if (airing) {
                                    ((now - p.start).toFloat() / maxOf(1L, p.end - p.start).toFloat())
                                        .coerceIn(0.05f, 1f)
                                } else 0f
                                EpgProgramRow(
                                    program = p,
                                    isAiring = airing,
                                    isReminded = state.isReminded(p),
                                    isRecorded = state.isDvrScheduled(p),
                                    airingProgress = progress,
                                    canFocus = detail == null,
                                    focusRequester = requester,
                                    onFocused = {
                                        focusedProgramDescState.value = p.description
                                        lastSelectedProgramRef[0] = p.id
                                    },
                                    onMoveLeft = {
                                        if (activeChanId != null) {
                                            runCatching { activeChanReq.requestFocus() }
                                            true
                                        } else false
                                    },
                                    onInfoKey = {
                                        pendingChannelPreview = null
                                        suppressPreviewUntilRef[0] = System.currentTimeMillis() + 600L
                                        lastSelectedProgramRef[0] = p.id
                                        actions.showEpgDetail(p)
                                        true
                                    },
                                    onClick = {
                                        pendingChannelPreview = null
                                        lastSelectedProgramRef[0] = p.id
                                        if (airing && station != null && state.tuned?.id != station.id) {
                                            actions.tune(station)
                                        } else {
                                            suppressPreviewUntilRef[0] = System.currentTimeMillis() + 600L
                                            actions.showEpgDetail(p)
                                        }
                                    },
                                )
                            }
                        }
                    }

                    // Slim Enigma2 Event Info Footer (isolated recomposition scope on D-pad scroll)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
                    EpgEventFooter(descProvider = { focusedProgramDescState.value })
                }

                if (detail != null && station != null) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        EpgInlineDetail(
                            station = station,
                            program = detail,
                            nowSec = state.clockEpochSec,
                            isTunedChannel = state.tuned?.id == station.id,
                            isReminded = state.isReminded(detail),
                            isRecorded = state.isDvrScheduled(detail),
                            canRecord = state.canDvrRecord(detail),
                            onBack = {
                                suppressPreviewUntilRef[0] = System.currentTimeMillis() + 600L
                                pendingChannelPreview = null
                                actions.showEpgDetail(null)
                                focusProgTrigger++
                            },
                            onSetAction = { remind, record ->
                                actions.setProgramAction(station, detail, remind, record)
                            },
                            onWatch = { actions.tune(station) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpgEventFooter(descProvider: () -> String) {
    val desc = descProvider()
    val hasDesc = desc.isNotEmpty()
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .fillMaxWidth()
            .height(25.dp)
            .padding(horizontal = 12.dp),
    ) {
        Text(
            text = if (hasDesc) desc else "← 频道   ·   ↑↓ 节目   ·   OK 详情 / 预约 / 观看   ·   返回 关闭",
            color = if (hasDesc) TvColors.TextSub else TvColors.TextMuted,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EpgChannelRow(
    number: String,
    name: String,
    logoUrl: String,
    reserveLogoSlot: Boolean,
    isSelected: Boolean,
    canFocus: Boolean,
    focusRequester: FocusRequester?,
    onPreview: () -> Unit,
    onMoveRight: () -> Unit,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(31.dp)
            .clip(TvShapes.Compact)
            .background(
                when {
                    isFocused -> TvColors.FocusBg
                    isSelected -> TvColors.ActiveBg
                    else -> Color.Transparent
                },
            )
            .focusProperties { this.canFocus = canFocus }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { fs ->
                isFocused = fs.isFocused
                if (fs.isFocused) onPreview()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown
                    && ev.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                ) {
                    onMoveRight()
                    true
                } else false
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
    ) {
        if (number.isNotEmpty()) {
            Text(
                text = number,
                color = when {
                    isFocused -> TvColors.Text
                    isSelected -> TvColors.Accent
                    else -> TvColors.TextMuted
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.width(28.dp),
                maxLines = 1,
            )
        }
        if (logoUrl.isNotEmpty() || reserveLogoSlot) {
            ChannelLogoImage(
                url = logoUrl,
                slotWidth = 26.dp,
                slotHeight = 16.dp,
                trailingSpace = 6.dp,
                reserveSlot = reserveLogoSlot,
            )
        }
        val scrollEpgName = isFocused || isSelected
        Text(
            text = name,
            color = if (isFocused || !isSelected) TvColors.Text else TvColors.Accent,
            fontSize = 12.sp,
            fontWeight = if (isSelected || isFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = if (scrollEpgName) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .then(
                    if (scrollEpgName) {
                        Modifier.basicMarquee(
                            iterations = Int.MAX_VALUE,
                            repeatDelayMillis = 1200,
                            initialDelayMillis = 600,
                            velocity = 30.dp,
                        )
                    } else Modifier,
                ),
        )
    }
}

@Composable
private fun EpgProgramRow(
    program: Tvheadend.Program,
    isAiring: Boolean,
    isReminded: Boolean,
    isRecorded: Boolean,
    airingProgress: Float,
    canFocus: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onMoveLeft: () -> Boolean,
    onInfoKey: () -> Boolean,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val rangeLabel = remember(program.start, program.end) { formatRange(program) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(33.dp)
            .clip(TvShapes.Compact)
            .background(
                when {
                    isFocused -> TvColors.FocusBg
                    isAiring -> TvColors.ActiveBg
                    else -> Color.Transparent
                },
            )
            .focusProperties { this.canFocus = canFocus }
            .focusRequester(focusRequester)
            .onFocusChanged { fs ->
                isFocused = fs.isFocused
                if (fs.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> onMoveLeft()
                    AndroidKeyEvent.KEYCODE_INFO -> onInfoKey()
                    else -> false
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
    ) {
        Text(
            text = rangeLabel,
            color = when {
                isFocused -> TvColors.Text
                isAiring -> TvColors.Accent
                else -> TvColors.TextSub
            },
            fontSize = 11.sp,
            fontWeight = if (isAiring) FontWeight.Medium else FontWeight.Normal,
            modifier = Modifier.width(86.dp),
            maxLines = 1,
        )
        Text(
            text = program.title,
            color = TvColors.Text,
            fontSize = 12.5.sp,
            fontWeight = if (isAiring || isFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (isAiring) {
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .height(3.dp)
                    .clip(TvShapes.Track)
                    .background(TvColors.Track),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(airingProgress)
                        .clip(TvShapes.Track)
                        .background(if (isFocused) TvColors.Text else TvColors.Accent),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "直播中",
                color = if (isFocused) TvColors.Text else TvColors.Accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
            )
        } else if (isReminded || isRecorded) {
            Spacer(Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isReminded) {
                    TvGlyph("bell", if (isFocused) TvColors.Text else TvColors.Fav, Modifier.size(13.dp))
                }
                if (isRecorded) {
                    TvGlyph("record", if (isFocused) TvColors.Text else TvColors.Error, Modifier.size(12.dp))
                }
            }
        }
    }
}

@Composable
private fun EpgInlineDetail(
    station: Tvheadend.Channel,
    program: Tvheadend.Program,
    nowSec: Long,
    isTunedChannel: Boolean,
    isReminded: Boolean,
    isRecorded: Boolean,
    canRecord: Boolean,
    onBack: () -> Unit,
    onSetAction: (remind: Boolean, record: Boolean) -> Unit,
    onWatch: () -> Unit,
) {
    val remindReq = remember { FocusRequester() }
    val recordReq = remember { FocusRequester() }
    val bothReq = remember { FocusRequester() }
    val backReq = remember { FocusRequester() }
    val watchReq = remember { FocusRequester() }
    val isAiring = program.start <= nowSec && nowSec < program.end
    val isUpcoming = program.start > nowSec
    val durationMin = maxOf(1L, (program.end - program.start + 59L) / 60L)
    val rangeLabel = remember(program.start, program.end) { formatRange(program) }
    val statusText = when {
        isAiring -> "正在播出"
        isUpcoming -> {
            val minsUntil = maxOf(1L, (program.start - nowSec + 59L) / 60L)
            if (minsUntil >= 60L) "约 ${minsUntil / 60L} 小时后播出" else "还有 ${minsUntil} 分钟播出"
        }
        else -> "已播完"
    }

    LaunchedEffect(program.id) {
        val targetReq = when {
            isUpcoming -> remindReq
            isAiring && canRecord -> recordReq
            else -> backReq
        }
        repeat(10) {
            withFrameNanos { }
            val ok = runCatching {
                targetReq.requestFocus()
                true
            }.getOrDefault(false)
            if (ok) return@LaunchedEffect
            delay(28L)
        }
    }

    val effectiveRecorded = canRecord && isRecorded
    val remindOnlyActive = isReminded && !effectiveRecorded
    val recordOnlyActive = effectiveRecorded && !isReminded
    val bothActive = isReminded && effectiveRecorded

    val descScroll = rememberScrollState()
    val descScope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || descScroll.maxValue <= 0) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        descScope.launch { descScroll.animateScrollTo((descScroll.value + 96).coerceAtMost(descScroll.maxValue)) }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        descScope.launch { descScroll.animateScrollTo((descScroll.value - 96).coerceAtLeast(0)) }
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(TvShapes.Pill)
                    .background(
                        when {
                            isAiring -> TvColors.ActiveBg
                            effectiveRecorded -> Color(0x2EF87171)
                            isReminded -> Color(0x2EE8BE5A)
                            isUpcoming -> Color(0x225FA8F5)
                            else -> TvColors.PillBg
                        },
                    )
                    .border(
                        0.6.dp,
                        when {
                            isAiring -> Color(0x555FA8F5)
                            effectiveRecorded -> Color(0x55F87171)
                            isReminded -> Color(0x55E8BE5A)
                            else -> TvColors.Edge
                        },
                        TvShapes.Pill,
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = statusText,
                    color = when {
                        isAiring -> TvColors.Accent
                        effectiveRecorded -> TvColors.Error
                        isReminded -> TvColors.Fav
                        isUpcoming -> TvColors.Accent
                        else -> TvColors.TextSub
                    },
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
            if (isReminded || effectiveRecorded) {
                Spacer(Modifier.width(7.dp))
                if (isReminded) {
                    TvGlyph("bell", TvColors.Fav, Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                }
                if (effectiveRecorded) {
                    TvGlyph("record", TvColors.Error, Modifier.size(12.dp))
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = program.title,
                color = TvColors.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "$rangeLabel · ${durationMin}分钟",
                color = TvColors.TextSub,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(9.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
        Spacer(Modifier.height(8.dp))
        Text(
            text = program.description.ifBlank {
                if (canRecord) "该节目暂无详细简介，可使用下方图标设置提醒或录制。"
                else "该节目暂无详细简介，可使用下方图标设置开播提醒。"
            },
            color = if (program.description.isNotBlank()) TvColors.TextSub else TvColors.TextMuted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(descScroll),
        )
        Spacer(Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isUpcoming) {
                IconActionPill(
                    icon = "bell",
                    secondIcon = null,
                    text = "提醒",
                    active = remindOnlyActive,
                    activeColor = TvColors.Fav,
                    focusRequester = remindReq,
                    onClick = { onSetAction(!remindOnlyActive, false) },
                )
                if (canRecord) {
                    IconActionPill(
                        icon = "record",
                        secondIcon = null,
                        text = "录制",
                        active = recordOnlyActive,
                        activeColor = TvColors.Error,
                        focusRequester = recordReq,
                        onClick = { onSetAction(false, !recordOnlyActive) },
                    )
                    IconActionPill(
                        icon = "bell",
                        secondIcon = "record",
                        text = "提醒+录",
                        active = bothActive,
                        activeColor = TvColors.Accent,
                        focusRequester = bothReq,
                        onClick = { onSetAction(!bothActive, !bothActive) },
                    )
                }
            } else if (isAiring && canRecord) {
                IconActionPill(
                    icon = "record",
                    secondIcon = null,
                    text = if (effectiveRecorded) "停止录制" else "立即录制",
                    active = effectiveRecorded,
                    activeColor = TvColors.Error,
                    focusRequester = recordReq,
                    onClick = { onSetAction(false, !effectiveRecorded) },
                )
            }
            CompactPill("返回", backReq, primary = !isUpcoming && isTunedChannel && !canRecord, onClick = onBack)
            if (!isTunedChannel) {
                CompactPill(
                    text = if (isAiring) "观看" else "切台",
                    focusRequester = watchReq,
                    primary = isAiring,
                    onClick = onWatch,
                )
            }
        }
    }
}

@Composable
private fun IconActionPill(
    icon: String,
    secondIcon: String?,
    text: String,
    active: Boolean,
    activeColor: Color,
    focusRequester: FocusRequester,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val bg = when {
        isFocused -> TvColors.FocusBg
        active -> activeColor.copy(alpha = 0.24f)
        else -> TvColors.PillBg
    }
    val fg = when {
        isFocused -> TvColors.Text
        active -> activeColor
        else -> TvColors.Text
    }
    val iconTint = when {
        isFocused -> TvColors.Text
        active -> activeColor
        icon == "record" -> TvColors.Error
        else -> TvColors.Fav
    }
    val borderColor = when {
        isFocused -> TvColors.FocusBorder
        active -> activeColor.copy(alpha = 0.55f)
        else -> TvColors.PillBorder
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .height(29.dp)
            .clip(TvShapes.Pill)
            .background(bg)
            .border(if (isFocused) 1.1.dp else 0.7.dp, borderColor, TvShapes.Pill)
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
    ) {
        TvGlyph(icon, iconTint, Modifier.size(12.dp))
        if (secondIcon != null) {
            Spacer(Modifier.width(3.dp))
            TvGlyph(
                secondIcon,
                if (isFocused) TvColors.Text else TvColors.Error,
                Modifier.size(11.dp),
            )
        }
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (active || isFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

// =============================================================================
// 3b. Tvheadend DVR Recordings Playback Overlay
// =============================================================================

@Composable
private fun RecordingsOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val firstReq = remember { FocusRequester() }
    val refreshReq = remember { FocusRequester() }
    val entries = state.dvrEntries

    LaunchedEffect(entries.size) {
        withFrameNanos { }
        val target = if (entries.isNotEmpty()) firstReq else refreshReq
        runCatching { target.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth(0.62f)
            .widthIn(min = 440.dp, max = 600.dp)
            .fillMaxHeight(0.68f)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .background(TvColors.SurfaceHeader)
                .padding(horizontal = 14.dp),
        ) {
            TvGlyph("dvr", TvColors.Accent, Modifier.size(15.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = "录制回看",
                color = TvColors.Text,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            CompactPill("刷新", refreshReq, leadingIcon = "sync") { actions.refreshRecordings() }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))

        if (entries.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(20.dp),
            ) {
                Text(
                    text = if (state.loadingDvr) "正在读取录像列表…" else "暂无录像（可在菜单中一键开始录制，或在节目单详情中预约录制）",
                    color = TvColors.TextMuted,
                    fontSize = 12.5.sp,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(entries.size, key = { entries[it].uuid }, contentType = { "dvr_row" }) { idx ->
                    val entry = entries[idx]
                    RecordingRow(
                        entry = entry,
                        isPlaying = state.playingRecording?.uuid == entry.uuid,
                        focusRequester = if (idx == 0) firstReq else null,
                        onPlay = { actions.playRecording(entry) },
                        onDelete = { actions.cancelRecording(entry) },
                    )
                }
            }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .padding(horizontal = 14.dp),
        ) {
            Text(
                text = "OK 播放录像   ·   → 删除 / 取消录制   ·   返回 关闭",
                color = TvColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RecordingRow(
    entry: Tvheadend.DvrEntry,
    isPlaying: Boolean,
    focusRequester: FocusRequester?,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val timeText = remember(entry.start, entry.stop) {
        if (entry.start > 0L) {
            "${fmtDay.format(Date(entry.start * 1000L))} ${formatClock(entry.start)}–${formatClock(entry.stop)}"
        } else ""
    }
    val isLocal = LocalRecorder.isLocalUuid(entry.uuid)
    val statusLabel = when {
        entry.recording -> "录制中"
        entry.finished -> "已完成"
        else -> "已预约"
    }
    val statusColor = when {
        isFocused -> TvColors.Text
        entry.recording -> TvColors.Error
        entry.finished -> TvColors.Accent
        else -> TvColors.Fav
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(TvShapes.Compact)
            .background(
                when {
                    isFocused -> TvColors.FocusBg
                    isPlaying -> TvColors.ActiveBg
                    else -> Color.Transparent
                },
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown
                    && (ev.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                        || ev.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DEL
                        || ev.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_FORWARD_DEL)
                ) {
                    onDelete()
                    true
                } else false
            }
            .clickable(onClick = onPlay)
            .padding(horizontal = 10.dp),
    ) {
        TvGlyph(
            name = if (entry.recording) "record" else "dvr",
            tint = statusColor,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(TvShapes.Badge)
                        .background(
                            when {
                                isFocused -> Color(0x33FFFFFF)
                                isLocal -> Color(0x2AE8BE5A)
                                else -> Color(0x285FA8F5)
                            },
                        )
                        .padding(horizontal = 5.dp, vertical = 1.5.dp),
                ) {
                    Text(
                        text = if (isLocal) "本地" else "远端",
                        color = when {
                            isFocused -> TvColors.Text
                            isLocal -> TvColors.Fav
                            else -> TvColors.Accent
                        },
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = entry.title,
                    color = TvColors.Text,
                    fontSize = 13.sp,
                    fontWeight = if (isFocused || isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = listOf(entry.channelName, timeText).filter { it.isNotEmpty() }.joinToString("  ·  "),
                color = if (isFocused) TvColors.TextFocusSub else TvColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = statusLabel,
            color = statusColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

// =============================================================================
// 4. Right Floating Compact Menu (~26% width, zero nested popups)
// =============================================================================

@Composable
private fun RightMenuOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val firstReq = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstReq.requestFocus() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth(0.27f)
            .widthIn(min = 232.dp, max = 268.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .padding(horizontal = 8.dp),
        ) {
            Text(
                text = if (state.playingRecording != null) "回放菜单" else "菜单",
                color = TvColors.Text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            val headerTag = state.playingRecording?.channelName?.ifEmpty { state.serverHost } ?: state.serverHost
            if (headerTag.isNotEmpty()) {
                Text(
                    text = headerTag,
                    color = TvColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .height(1.dp)
                .background(TvColors.Hairline),
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.verticalScroll(rememberScrollState()),
        ) {
            val isRecordingMode = state.playingRecording != null
            if (isRecordingMode) {
                MenuRow(
                    icon = if (state.recordingPaused) "play" else "pause",
                    label = if (state.recordingPaused) "继续播放录像" else "暂停播放录像",
                    value = "OK 键",
                    valueColor = TvColors.Accent,
                    modifier = Modifier.focusRequester(firstReq),
                    onClick = actions::toggleRecordingPlayPause,
                )
                MenuRow(
                    icon = "recall",
                    label = "返回直播",
                    value = state.tuned?.name,
                    valueColor = TvColors.Accent,
                    onClick = actions::stopRecordingPlayback,
                )
                MenuRow(
                    icon = "info",
                    label = "回放进度条",
                    value = "↑/↓ 键",
                    valueColor = TvColors.TextMuted,
                    onClick = { actions.setOsd(OsdMode.INFOBAR) },
                )
                val playableCount = remember(state.dvrEntries) {
                    state.dvrEntries.count { it.finished || it.recording }
                }
                MenuRow(
                    icon = "dvr",
                    label = "切换其他录像",
                    value = if (playableCount > 0) "$playableCount 条" else null,
                    valueColor = TvColors.Accent,
                    onClick = actions::openRecordings,
                )
            } else {
                MenuRow(
                    icon = "list",
                    label = "频道列表",
                    modifier = Modifier.focusRequester(firstReq),
                    onClick = { actions.setOsd(OsdMode.CHANNELS) },
                )
                MenuRow(
                    icon = "guide",
                    label = "电子节目单",
                    onClick = { actions.openEpg(null) },
                )
                val isLocalRecActive = state.localRecordingChannelId != null
                if (state.tuned != null) {
                    val recElapsed = if (isLocalRecActive && state.localRecordingStartedSec > 0L) {
                        formatDurationClock(((state.clockEpochSec - state.localRecordingStartedSec).coerceAtLeast(0L)) * 1000L)
                    } else null
                    MenuRow(
                        icon = "record",
                        label = if (isLocalRecActive) "停止录制" else "立即录制当前频道",
                        value = when {
                            isLocalRecActive -> recElapsed ?: "录制中"
                            state.effectiveRecordMode() == TvUiState.RECORD_MODE_LOCAL -> "存本地"
                            else -> "存远端"
                        },
                        valueColor = if (isLocalRecActive) TvColors.Error else TvColors.Accent,
                        onClick = actions::toggleLiveRecording,
                    )
                }
                val playableCount = remember(state.dvrEntries) {
                    state.dvrEntries.count { it.finished || it.recording }
                }
                MenuRow(
                    icon = "dvr",
                    label = "录制回看",
                    value = if (playableCount > 0) "$playableCount 条" else null,
                    valueColor = TvColors.Accent,
                    onClick = actions::openRecordings,
                )
                MenuRow(
                    icon = "info",
                    label = "当前节目信息",
                    value = "键",
                    valueIcon = "arrow-left",
                    valueColor = TvColors.TextMuted,
                    onClick = { actions.setOsd(OsdMode.INFOBAR) },
                )
                state.tuned?.let { ch ->
                    if (ch.routes.size > 1) {
                        val rIdx = state.activeRouteIndex.coerceIn(0, ch.routes.lastIndex)
                        val rLabel = ch.routes[rIdx].sourceName.ifBlank { "线路 ${rIdx + 1}" }
                        MenuRow(
                            icon = "swap",
                            label = "播放线路",
                            value = "${rIdx + 1}/${ch.routes.size} · $rLabel",
                            valueColor = TvColors.Accent,
                            onLeft = { actions.cycleRoute(-1) },
                            onRight = { actions.cycleRoute(1) },
                            onClick = { actions.cycleRoute(1) },
                        )
                    }
                    val fav = state.isFavorite(ch)
                    MenuRow(
                        icon = if (fav) "star-filled" else "star",
                        label = "收藏当前频道",
                        value = if (fav) "已收藏" else "未收藏",
                        valueColor = if (fav) TvColors.Fav else TvColors.TextMuted,
                        onClick = { actions.toggleFavorite(ch) },
                    )
                }
            }
            MenuRow(
                icon = "ratio",
                label = "画面比例",
                value = TvUiState.RATIO_LABELS.getOrElse(state.ratioIndex) { "适应" },
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleRatio(-1) },
                onRight = { actions.cycleRatio(1) },
                onClick = { actions.cycleRatio(1) },
            )
            MenuRow(
                icon = "decoder",
                label = "视频解码",
                value = TvUiState.VIDEO_DECODER_LABELS.getOrElse(state.videoDecoderMode) { "硬解优先" } +
                    if (state.videoDecoderPerChannel) " · 本台" else "",
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleVideoDecoderMode(-1) },
                onRight = { actions.cycleVideoDecoderMode(1) },
                onClick = { actions.cycleVideoDecoderMode(1) },
            )
            MenuRow(
                icon = "audio",
                label = "音频解码",
                value = TvUiState.AUDIO_DECODER_LABELS.getOrElse(state.audioDecoderMode) { "软解优先" } +
                    if (state.audioDecoderPerChannel) " · 本台" else "",
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleAudioDecoderMode(-1) },
                onRight = { actions.cycleAudioDecoderMode(1) },
                onClick = { actions.cycleAudioDecoderMode(1) },
            )
            if (state.audioOptions.size > 1) {
                val activeAudio = state.audioOptions.firstOrNull { it.selected }?.label
                    ?: state.audioOptions.first().label
                MenuRow(
                    icon = "audio",
                    label = "音轨",
                    value = activeAudio,
                    valueColor = TvColors.Accent,
                    onLeft = { actions.cycleAudio(-1) },
                    onRight = { actions.cycleAudio(1) },
                    onClick = { actions.cycleAudio(1) },
                )
            }
            val activeSub = state.subtitleOptions.firstOrNull { it.selected }?.label
            MenuRow(
                icon = "subtitle",
                label = "字幕",
                value = activeSub ?: "无可用",
                valueColor = if (activeSub != null && activeSub != "关闭") TvColors.Accent else TvColors.TextMuted,
                onLeft = { actions.cycleSubtitle(-1) },
                onRight = { actions.cycleSubtitle(1) },
                onClick = { actions.cycleSubtitle(1) },
            )
            MenuRow(
                icon = "deinterlace",
                label = "反交错",
                value = TvUiState.DEINTERLACE_LABELS.getOrElse(state.deinterlaceMode) { "自动反交错" },
                valueColor = if (state.deinterlaceMode == TvUiState.DEINTERLACE_OFF) TvColors.TextMuted else TvColors.Accent,
                onLeft = { actions.cycleDeinterlace(-1) },
                onRight = { actions.cycleDeinterlace(1) },
                onClick = { actions.cycleDeinterlace(1) },
            )
            MenuRow(
                icon = "hdr",
                label = "HDR 输出",
                value = TvUiState.HDR_LABELS.getOrElse(state.hdrMode) { "自动适配" },
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleHdrMode(-1) },
                onRight = { actions.cycleHdrMode(1) },
                onClick = { actions.cycleHdrMode(1) },
            )
            MenuRow(
                icon = "hdr",
                label = "HLG 识别",
                value = TvUiState.HLG_FIX_LABELS.getOrElse(state.hlgFixMode) { "关闭" } +
                    if (state.hlgFixPerChannel) " · 本台" else "",
                valueColor = if (state.hlgFixMode == TvUiState.HLG_FIX_OFF) TvColors.TextMuted else TvColors.Fav,
                onLeft = { actions.cycleHlgFixMode(-1) },
                onRight = { actions.cycleHlgFixMode(1) },
                onClick = { actions.cycleHlgFixMode(1) },
            )
            if (state.colorSourceHint.isNotEmpty()) {
                Text(
                    text = "颜色判定：${state.colorSourceHint}",
                    color = TvColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 34.dp, end = 8.dp, bottom = 3.dp),
                )
            }
            MenuRow(
                icon = "sharpen",
                label = "GPU 锐化",
                value = TvUiState.SHARPEN_LABELS.getOrElse(state.sharpenMode) { "关闭" },
                valueColor = if (state.sharpenMode == TvUiState.SHARPEN_OFF) TvColors.TextMuted else TvColors.Accent,
                onLeft = { actions.cycleSharpenMode(-1) },
                onRight = { actions.cycleSharpenMode(1) },
                onClick = { actions.cycleSharpenMode(1) },
            )
            val effRecordMode = state.effectiveRecordMode()
            MenuRow(
                icon = if (effRecordMode == TvUiState.RECORD_MODE_LOCAL) "storage" else "cloud",
                label = "录制方式",
                value = if (state.hasTvheadend) {
                    TvUiState.RECORD_MODE_LABELS.getOrElse(effRecordMode) { "Tvheadend 远端" }
                } else {
                    "本地存储"
                },
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleRecordMode(-1) },
                onRight = { actions.cycleRecordMode(1) },
                onClick = { actions.cycleRecordMode(1) },
            )
            MenuRow(
                icon = "swap",
                label = "上下键换台",
                value = TvUiState.ZAP_DIRECTION_LABELS.getOrElse(state.zapDirection) { "下键下一台" },
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleZapDirection(-1) },
                onRight = { actions.cycleZapDirection(1) },
                onClick = { actions.cycleZapDirection(1) },
            )
            MenuRow(
                icon = "recall",
                label = "返回键切回",
                value = if (state.backRecallEnabled) "开启" else "关闭",
                valueColor = if (state.backRecallEnabled) TvColors.Accent else TvColors.TextMuted,
                onLeft = actions::toggleBackRecall,
                onRight = actions::toggleBackRecall,
                onClick = actions::toggleBackRecall,
            )
            MenuRow(
                icon = "dial",
                label = "数字选台等待",
                value = TvUiState.digitTimeoutLabel(state.digitTimeoutMs),
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleDigitTimeout(-1) },
                onRight = { actions.cycleDigitTimeout(1) },
                onClick = { actions.cycleDigitTimeout(1) },
            )
            MenuRow(
                icon = "bell",
                label = "预约提前提醒",
                value = TvUiState.reminderLeadLabel(state.reminderLeadMin),
                valueColor = TvColors.Accent,
                onLeft = { actions.cycleReminderLead(-1) },
                onRight = { actions.cycleReminderLead(1) },
                onClick = { actions.cycleReminderLead(1) },
            )
            MenuRow(
                icon = "logo",
                label = "显示台标",
                value = if (state.showLogos) "开启" else "关闭",
                valueColor = if (state.showLogos) TvColors.Accent else TvColors.TextMuted,
                onLeft = actions::toggleShowLogos,
                onRight = actions::toggleShowLogos,
                onClick = actions::toggleShowLogos,
            )
            MenuRow(
                icon = "remote",
                label = "网页遥控",
                value = if (!state.webRemoteEnabled) "关闭" else (state.webRemoteUrl?.removePrefix("http://") ?: "开启"),
                valueColor = if (state.webRemoteEnabled) TvColors.Accent else TvColors.TextMuted,
                onLeft = actions::toggleWebRemote,
                onRight = actions::toggleWebRemote,
                onClick = actions::toggleWebRemote,
            )
            MenuRow(
                icon = "sync",
                label = "刷新频道与节目单",
                onClick = actions::resyncServer,
            )
            val updateValue = when {
                state.downloadingUpdate -> if (state.updateProgress >= 0) "下载中 ${state.updateProgress}%" else "下载中…"
                state.checkingUpdate -> "检查中…"
                state.availableUpdate != null -> "有新版本 ${state.availableUpdate.tag}"
                state.updateAutoCheckDisabled -> "已关闭"
                else -> "v${state.appVersion}"
            }
            MenuRow(
                icon = "update",
                label = "检查更新",
                value = updateValue,
                valueColor = if (state.downloadingUpdate || state.availableUpdate != null) TvColors.Accent else TvColors.TextMuted,
                onClick = { actions.checkForUpdate(manual = true) },
            )
            val enabledM3uCount = remember(state.m3uSources) { state.m3uSources.count { it.enabled } }
            MenuRow(
                icon = "list",
                label = "直播源管理",
                value = if (state.m3uSources.isNotEmpty()) "$enabledM3uCount/${state.m3uSources.size} M3U" else TvUiState.M3U_GROUP_LABELS.getOrElse(state.m3uGroupMode) { "按内容融合" },
                valueColor = TvColors.Accent,
                onClick = { actions.setOsd(OsdMode.SOURCES) },
            )
            MenuRow(
                icon = "server",
                label = "源与扫码配置",
                onClick = { actions.setOsd(OsdMode.CONNECT) },
            )
        }
    }
}

@Composable
private fun SourcesManagerOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val firstReq = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { firstReq.requestFocus() }
    }

    Column(
        modifier = Modifier
            .widthIn(min = 440.dp, max = 560.dp)
            .heightIn(max = 468.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TvGlyph("server", TvColors.Accent, Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = "直播源管理",
                color = TvColors.Text,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "扫码 / 网页端可增删排序",
                color = TvColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .height(1.dp)
                .background(TvColors.Hairline),
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            MenuRow(
                icon = "list",
                label = "频道分组方式",
                value = TvUiState.M3U_GROUP_LABELS.getOrElse(state.m3uGroupMode) { "按内容融合" },
                valueColor = TvColors.Accent,
                modifier = Modifier.focusRequester(firstReq),
                onLeft = { actions.cycleM3uGroupMode(-1) },
                onRight = { actions.cycleM3uGroupMode(1) },
                onClick = { actions.cycleM3uGroupMode(1) },
            )
            MenuRow(
                icon = "swap",
                label = "同名频道处理",
                value = if (state.mergeDuplicateChannels) "合并多线路" else "独立显示",
                valueColor = if (state.mergeDuplicateChannels) TvColors.Accent else TvColors.Fav,
                onLeft = actions::toggleMergeDuplicateChannels,
                onRight = actions::toggleMergeDuplicateChannels,
                onClick = actions::toggleMergeDuplicateChannels,
            )

            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .height(1.dp)
                    .background(TvColors.Hairline),
            )

            if (state.hasTvheadend) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(TvShapes.Compact)
                        .background(TvColors.PillBg)
                        .padding(horizontal = 10.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(TvShapes.Badge)
                            .background(Color(0x285FA8F5))
                            .padding(horizontal = 5.5.dp, vertical = 2.dp),
                    ) {
                        Text("TVH", color = TvColors.Accent, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Tvheadend · ${state.serverHost.ifEmpty { "主服务器" }}",
                        color = TvColors.Text,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text("主源", color = TvColors.Accent, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }

            if (state.m3uSources.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                ) {
                    Text(
                        text = "尚未配置 M3U 直播源，可打开「源与扫码配置」或网页端添加",
                        color = TvColors.TextMuted,
                        fontSize = 11.5.sp,
                    )
                }
            } else {
                for (src in state.m3uSources) {
                    SourceToggleRow(
                        source = src,
                        onToggle = { actions.toggleM3uSourceEnabled(src.id) },
                    )
                }
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 6.dp)
                .height(1.dp)
                .background(TvColors.Hairline),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "OK 启用/停用   ·   ←/→ 切换策略   ·   返回 菜单",
                color = TvColors.TextMuted,
                fontSize = 10.5.sp,
                modifier = Modifier.weight(1f),
            )
            val qrBtnReq = remember { FocusRequester() }
            ActionButton(
                text = "扫码增删源",
                focusRequester = qrBtnReq,
                primary = false,
                width = 104.dp,
                fontSize = 11.5.sp,
                onClick = { actions.setOsd(OsdMode.CONNECT) },
            )
        }
    }
}

@Composable
private fun SourceToggleRow(
    source: M3uSource,
    onToggle: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val subtitle = if (source.isFile) source.fileName else source.url
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(TvShapes.Compact)
            .background(if (isFocused) TvColors.FocusBg else Color.Transparent)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        onToggle()
                        true
                    }
                    else -> false
                }
            }
            .clickable(onClick = onToggle)
            .padding(horizontal = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(TvShapes.Badge)
                .background(
                    when {
                        isFocused -> Color(0x33FFFFFF)
                        source.isFile -> Color(0x28E8BE5A)
                        else -> Color(0x285FA8F5)
                    },
                )
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = if (source.isFile) "本地" else "链接",
                color = when {
                    isFocused -> TvColors.Text
                    source.isFile -> TvColors.Fav
                    else -> TvColors.Accent
                },
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.displayName(),
                color = if (isFocused || source.enabled) TvColors.Text else TvColors.TextMuted,
                fontSize = 12.5.sp,
                fontWeight = if (isFocused || source.enabled) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    color = if (isFocused) TvColors.TextFocusSub else TvColors.TextMuted,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(TvShapes.Pill)
                .background(
                    when {
                        isFocused -> Color(0x33FFFFFF)
                        source.enabled -> Color(0x285FA8F5)
                        else -> TvColors.PillBg
                    },
                )
                .border(0.6.dp, if (isFocused) TvColors.FocusBorder else TvColors.Edge, TvShapes.Pill)
                .padding(horizontal = 8.dp, vertical = 2.5.dp),
        ) {
            Text(
                text = if (source.enabled) "已启用" else "已停用",
                color = when {
                    isFocused -> TvColors.Text
                    source.enabled -> TvColors.Accent
                    else -> TvColors.TextMuted
                },
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun UpdateAlertCard(
    release: ReleaseInfo,
    currentVersion: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .widthIn(min = 270.dp, max = 340.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .pointerInput(onClick) { detectTapGestures { onClick() } }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TvGlyph("update", TvColors.Accent, Modifier.size(13.dp))
            Spacer(Modifier.width(7.dp))
            Text(
                text = "发现新版本",
                color = TvColors.Accent,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "v$currentVersion → ${release.tag}",
                color = TvColors.TextSub,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }
        val previewNotes = remember(release.notes) { formatReleaseNotesForTv(release.notes) }
        if (previewNotes.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = previewNotes,
                color = TvColors.TextSub,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = "按 OK / 回车查看详情与更新选项",
            color = TvColors.Text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        val updateCountdown = remember(release.tag) { Animatable(1f) }
        LaunchedEffect(release.tag) {
            updateCountdown.snapTo(1f)
            updateCountdown.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 15_000, easing = LinearEasing),
            )
        }
        Spacer(Modifier.height(7.dp))
        LinearProgressIndicator(
            progress = { updateCountdown.value },
            color = TvColors.Accent,
            trackColor = TvColors.Track,
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(TvShapes.Compact),
        )
    }
}

@Composable
private fun UpdateDownloadCard(
    tag: String,
    progress: Int,
    statusText: String,
    onClick: () -> Unit,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = (progress.coerceIn(0, 100) / 100f),
        animationSpec = tween(180),
        label = "updateTopProgress",
    )
    Column(
        modifier = Modifier
            .widthIn(min = 250.dp, max = 310.dp)
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .pointerInput(onClick) { detectTapGestures { onClick() } }
            .padding(horizontal = 15.dp, vertical = 11.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TvGlyph("update", TvColors.Accent, Modifier.size(13.dp))
            Spacer(Modifier.width(7.dp))
            Text(
                text = "正在下载 $tag",
                color = TvColors.Text,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (progress >= 0) "$progress%" else "连接中…",
                color = TvColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(7.dp))
        if (progress < 0) {
            LinearProgressIndicator(
                color = TvColors.Accent,
                trackColor = TvColors.Track,
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(TvShapes.Compact),
            )
        } else {
            LinearProgressIndicator(
                progress = { animatedProgress },
                color = TvColors.Accent,
                trackColor = TvColors.Track,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(TvShapes.Compact),
            )
        }
        if (statusText.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = statusText,
                color = TvColors.TextSub,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UpdateDialogOsd(
    state: TvUiState,
    release: ReleaseInfo,
    actions: TvActions,
) {
    val updateReq = remember { FocusRequester() }
    val ignoreReq = remember { FocusRequester() }
    val skipReq = remember { FocusRequester() }
    val disableReq = remember { FocusRequester() }
    val notesScroll = rememberScrollState()
    val notesScope = rememberCoroutineScope()
    val formattedNotes = remember(release.notes) { formatReleaseNotesForTv(release.notes) }
    val canScrollNotes = notesScroll.maxValue > 0

    LaunchedEffect(release.tag) {
        notesScroll.scrollTo(0)
        repeat(6) {
            withFrameNanos { }
            val ok = runCatching {
                updateReq.requestFocus()
                true
            }.getOrDefault(false)
            if (ok) return@LaunchedEffect
            delay(24L)
        }
    }

    Column(
        modifier = Modifier
            .widthIn(min = 430.dp, max = 520.dp)
            .fillMaxWidth()
            .clip(TvShapes.Panel)
            .background(TvColors.SurfaceSolid)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || notesScroll.maxValue <= 0) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> {
                        notesScope.launch {
                            notesScroll.animateScrollTo((notesScroll.value + 96).coerceAtMost(notesScroll.maxValue))
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> {
                        notesScope.launch {
                            notesScroll.animateScrollTo((notesScroll.value - 96).coerceAtLeast(0))
                        }
                        true
                    }
                    else -> false
                }
            }
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TvGlyph("update", TvColors.Accent, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = "发现新版本 ${release.tag}",
                color = TvColors.Text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (canScrollNotes) "当前 v${state.appVersion} · ↑↓ 滚动" else "当前 v${state.appVersion}",
                color = TvColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
            )
        }

        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
        Spacer(Modifier.height(10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp, max = 210.dp),
        ) {
            Text(
                text = formattedNotes,
                color = TvColors.TextSub,
                fontSize = 12.5.sp,
                lineHeight = 19.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = if (canScrollNotes) 10.dp else 0.dp)
                    .verticalScroll(notesScroll),
            )
            if (canScrollNotes) {
                val frac = (notesScroll.value.toFloat() / notesScroll.maxValue.toFloat()).coerceIn(0f, 1f)
                Canvas(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(3.dp)
                        .height(204.dp)
                        .padding(vertical = 2.dp),
                ) {
                    val trackH = size.height
                    val thumbH = (trackH * 0.34f).coerceIn(22f, trackH)
                    val thumbY = (trackH - thumbH) * frac
                    drawRoundRect(
                        color = TvColors.Track,
                        topLeft = Offset.Zero,
                        size = size,
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width / 2f),
                    )
                    drawRoundRect(
                        color = TvColors.Accent.copy(alpha = 0.8f),
                        topLeft = Offset(0f, thumbY),
                        size = Size(size.width, thumbH),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width / 2f),
                    )
                }
            }
        }

        if (state.downloadingUpdate) {
            val animatedProgress by animateFloatAsState(
                targetValue = (state.updateProgress.coerceIn(0, 100) / 100f),
                animationSpec = tween(180),
                label = "updateDialogProgress",
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = state.updateStatusText.ifEmpty { "正在准备下载…" },
                    color = TvColors.TextSub,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = if (state.updateProgress >= 0) "${state.updateProgress}%" else "连接中…",
                    color = TvColors.Accent,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (state.updateProgress < 0) {
                LinearProgressIndicator(
                    color = TvColors.Accent,
                    trackColor = TvColors.Track,
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(TvShapes.Compact),
                )
            } else {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    color = TvColors.Accent,
                    trackColor = TvColors.Track,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(TvShapes.Compact),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "按返回可切至后台下载，右上角将持续显示进度，完成后自动拉起安装",
                color = TvColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (!state.updateError.isNullOrEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = state.updateError,
                color = TvColors.Error,
                fontSize = 11.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.downloadingUpdate) {
                CompactPill(
                    text = "后台下载",
                    focusRequester = updateReq,
                    primary = true,
                    onClick = { actions.setOsd(OsdMode.NONE) },
                )
            } else {
                CompactPill(
                    text = "更新",
                    focusRequester = updateReq,
                    primary = true,
                    onClick = actions::startUpdateDownload,
                )
                CompactPill(
                    text = "忽略",
                    focusRequester = ignoreReq,
                    onClick = actions::ignoreUpdateOnce,
                )
                CompactPill(
                    text = "本次版本不更新",
                    focusRequester = skipReq,
                    onClick = actions::skipUpdateVersion,
                )
                CompactPill(
                    text = "永久不更新",
                    focusRequester = disableReq,
                    onClick = actions::disableUpdateForever,
                )
            }
        }
    }
}

@Composable
private fun StreamLoadingOverlay(label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(TvShapes.Panel)
            .background(TvColors.Surface)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 18.dp, vertical = 11.dp),
    ) {
        CircularProgressIndicator(
            color = TvColors.Accent,
            trackColor = TvColors.Track,
            strokeWidth = 2.2.dp,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(11.dp))
        Text(
            text = label,
            color = TvColors.Text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlaybackErrorDialogOsd(
    state: TvUiState,
    actions: TvActions,
) {
    val retryReq = remember { FocusRequester() }
    val channelsReq = remember { FocusRequester() }
    val exitReq = remember { FocusRequester() }
    val targetName = state.playingRecording?.title ?: state.tuned?.name.orEmpty()

    LaunchedEffect(state.osd, state.playbackErrorMessage) {
        repeat(6) {
            withFrameNanos { }
            val ok = runCatching {
                retryReq.requestFocus()
                true
            }.getOrDefault(false)
            if (ok) return@LaunchedEffect
            delay(24L)
        }
    }

    Column(
        modifier = Modifier
            .widthIn(min = 380.dp, max = 460.dp)
            .fillMaxWidth()
            .clip(TvShapes.Panel)
            .background(TvColors.SurfaceSolid)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            TvGlyph("alert", TvColors.Error, Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = "播放失败",
                color = TvColors.Text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            if (targetName.isNotEmpty()) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = targetName,
                    color = TvColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(TvColors.Hairline))
        Spacer(Modifier.height(10.dp))

        Text(
            text = state.playbackErrorMessage ?: "多次尝试重连均未成功，请检查网络连接或服务端状态。",
            color = TvColors.TextSub,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
        )

        Spacer(Modifier.height(16.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            CompactPill(
                text = "重新连接",
                focusRequester = retryReq,
                primary = true,
                onClick = actions::retryPlayback,
            )
            if (state.channels.size > 1) {
                CompactPill(
                    text = "切换频道",
                    focusRequester = channelsReq,
                    onClick = { actions.setOsd(OsdMode.CHANNELS) },
                )
            }
            CompactPill(
                text = "退出软件",
                focusRequester = exitReq,
                onClick = actions::exitApp,
            )
        }
    }
}

@Composable
private fun MenuRow(
    icon: String,
    label: String,
    value: String? = null,
    valueIcon: String? = null,
    valueColor: Color = TvColors.TextSub,
    modifier: Modifier = Modifier,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(35.dp)
            .clip(TvShapes.Row)
            .background(if (isFocused) TvColors.FocusBg else Color.Transparent)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> if (onLeft != null) { onLeft(); true } else false
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> if (onRight != null) { onRight(); true } else false
                    else -> false
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
    ) {
        TvGlyph(icon, if (isFocused) TvColors.Text else TvColors.Accent, Modifier.size(16.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = TvColors.Text,
            fontSize = 13.sp,
            fontWeight = if (isFocused) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (value != null || valueIcon != null) {
            Spacer(Modifier.width(8.dp))
            val resolvedValueColor = if (isFocused) TvColors.Text else valueColor
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (valueIcon != null) {
                    TvGlyph(valueIcon, resolvedValueColor, Modifier.size(12.dp))
                    if (value != null) Spacer(Modifier.width(3.dp))
                }
                if (value != null) {
                    Text(
                        text = value,
                        color = resolvedValueColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// =============================================================================
// 5. Minimal Server Connection Card (No Demo Mode)
// =============================================================================

@Composable
private fun ConnectCardOsd(
    state: TvUiState,
    actions: TvActions,
) {
    var address by remember(state.savedAddress) { mutableStateOf(state.savedAddress) }
    var user by remember(state.savedUser) { mutableStateOf(state.savedUser) }
    var password by remember(state.savedPassword) { mutableStateOf(state.savedPassword) }
    var profile by remember(state.savedProfile) { mutableStateOf(state.savedProfile) }
    var m3uUrl by remember(state.savedM3uUrl) { mutableStateOf(state.savedM3uUrl) }
    var xmltvUrl by remember(state.savedXmltvUrl) { mutableStateOf(state.savedXmltvUrl) }

    val hostReq = remember { FocusRequester() }
    val userReq = remember { FocusRequester() }
    val passReq = remember { FocusRequester() }
    val profileReq = remember { FocusRequester() }
    val m3uReq = remember { FocusRequester() }
    val xmltvReq = remember { FocusRequester() }
    val submitReq = remember { FocusRequester() }
    val cancelReq = remember { FocusRequester() }
    val view = LocalView.current

    val qrMatrix = remember(state.lanConfigUrl) {
        state.lanConfigUrl?.let { QrCode.encode(it) }
    }

    // Focus the action button instead of a text field on TV so the IME keyboard doesn't cover the QR code
    LaunchedEffect(Unit) {
        delay(120)
        withFrameNanos { }
        if (!view.isInTouchMode) {
            runCatching { submitReq.requestFocus() }
        }
    }

    val submit = {
        actions.submitConnection(address, user, password, profile, m3uUrl, xmltvUrl)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .widthIn(max = if (qrMatrix != null) 660.dp else 420.dp)
            .fillMaxWidth()
            .clip(TvShapes.Panel)
            .background(TvColors.SurfaceSolid)
            .border(0.8.dp, TvColors.Edge, TvShapes.Panel)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.tvh_icon),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "直播源与服务器配置",
                    color = TvColors.Text,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Spacer(Modifier.height(10.dp))

            TvFormField(
                label = "Tvheadend 服务器（可选）",
                value = address,
                placeholder = "192.168.1.100:9981",
                onValueChange = { address = it },
                focusRequester = hostReq,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                onImeAction = { runCatching { userReq.requestFocus() } },
            )

            Spacer(Modifier.height(7.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) {
                    TvFormField(
                        label = "用户名",
                        value = user,
                        placeholder = "可选",
                        onValueChange = { user = it },
                        focusRequester = userReq,
                        imeAction = ImeAction.Next,
                        onImeAction = { runCatching { passReq.requestFocus() } },
                    )
                }
                Box(Modifier.weight(1f)) {
                    TvFormField(
                        label = "密码",
                        value = password,
                        placeholder = "可选",
                        onValueChange = { password = it },
                        focusRequester = passReq,
                        isPassword = true,
                        imeAction = ImeAction.Next,
                        onImeAction = { runCatching { profileReq.requestFocus() } },
                    )
                }
                Box(Modifier.width(86.dp)) {
                    TvFormField(
                        label = "流配置",
                        value = profile,
                        placeholder = "pass",
                        onValueChange = { profile = it },
                        focusRequester = profileReq,
                        imeAction = ImeAction.Next,
                        onImeAction = { runCatching { m3uReq.requestFocus() } },
                    )
                }
            }

            Spacer(Modifier.height(7.dp))
            TvFormField(
                label = "外部 M3U 地址（可选，或扫码/网页上传本地 M3U）",
                value = m3uUrl,
                placeholder = "https://example.com/live.m3u",
                onValueChange = { m3uUrl = it },
                focusRequester = m3uReq,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Next,
                onImeAction = { runCatching { xmltvReq.requestFocus() } },
            )
            if (state.m3uSources.isNotEmpty()) {
                val enabledCount = state.m3uSources.count { it.enabled }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "已配置 ${state.m3uSources.size} 个 M3U 源（已启用 $enabledCount 个，扫码/网页端可增删排序与开关）",
                    color = TvColors.Accent,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(7.dp))
            TvFormField(
                label = "外部 XMLTV EPG（可选，支持 .xml / .xml.gz）",
                value = xmltvUrl,
                placeholder = "https://example.com/epg.xml.gz",
                onValueChange = { xmltvUrl = it },
                focusRequester = xmltvReq,
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
                onImeAction = submit,
            )

            if (!state.connectError.isNullOrEmpty()) {
                Spacer(Modifier.height(7.dp))
                Text(
                    text = state.connectError,
                    color = TvColors.Error,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.connected) {
                    ActionButton("取消", cancelReq, primary = false, width = 84.dp, onClick = actions::cancelConnection)
                }
                Spacer(Modifier.weight(1f))
                ActionButton(
                    text = if (state.connecting) "连接中…" else "保存并连接",
                    focusRequester = submitReq,
                    primary = true,
                    width = 114.dp,
                    onClick = submit,
                )
            }
        }

        if (qrMatrix != null && state.lanConfigUrl != null) {
            HairlineVertical(height = 220.dp, horizontalPadding = 18.dp)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.width(172.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(144.dp)
                        .clip(TvShapes.Row)
                        .background(Color.White)
                        .padding(10.dp),
                ) {
                    QrCodeCanvas(matrix = qrMatrix, modifier = Modifier.fillMaxSize())
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "手机扫码配置",
                    color = TvColors.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = state.lanConfigUrl,
                    color = TvColors.Accent,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "扫码配置与上传本地 M3U",
                    color = TvColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun QrCodeCanvas(
    matrix: QrMatrix,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val n = matrix.size
        if (n <= 0) return@Canvas
        val cell = minOf(size.width, size.height) / n.toFloat()
        val ox = (size.width - cell * n) / 2f
        val oy = (size.height - cell * n) / 2f
        val cellSize = Size(cell + 0.35f, cell + 0.35f)
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (matrix.get(x, y)) {
                    drawRect(
                        color = Color(0xFF0A101A),
                        topLeft = Offset(ox + x * cell, oy + y * cell),
                        size = cellSize,
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
private val FieldTextStyle = TextStyle(
    color = TvColors.Text,
    fontSize = 13.sp,
    lineHeight = 16.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Suppress("DEPRECATION")
private val FieldPlaceholderStyle = TextStyle(
    color = TvColors.TextMuted,
    fontSize = 13.sp,
    lineHeight = 16.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
private fun TvFormField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    focusRequester: FocusRequester,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: () -> Unit = {},
) {
    var isFocused by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            color = TvColors.TextSub,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(35.dp)
                .clip(TvShapes.Row)
                .background(TvColors.FieldBg)
                .border(
                    width = if (isFocused) 1.4.dp else 0.8.dp,
                    color = if (isFocused) TvColors.Accent else TvColors.FieldStroke,
                    shape = TvShapes.Row,
                ),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = FieldTextStyle,
                cursorBrush = SolidColor(TvColors.Accent),
                visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (isPassword) KeyboardType.Password else keyboardType,
                    imeAction = imeAction,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { onImeAction() },
                    onDone = { onImeAction() },
                ),
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(focusRequester)
                    .onFocusChanged { isFocused = it.isFocused },
                decorationBox = { inner ->
                    Box(
                        contentAlignment = Alignment.CenterStart,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp),
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                style = FieldPlaceholderStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}

// =============================================================================
// Shared Compact Primitives
// =============================================================================

@Composable
private fun CompactPill(
    text: String,
    focusRequester: FocusRequester,
    primary: Boolean = false,
    leadingIcon: String? = null,
    trailingIcon: String? = null,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val bg = when {
        primary && isFocused -> Color(0xFF84BEFA)
        primary -> TvColors.Accent
        isFocused -> TvColors.FocusBg
        else -> TvColors.PillBg
    }
    val fg = if (primary) TvColors.OnAccent else TvColors.Text
    val borderColor = when {
        isFocused -> TvColors.FocusBorder
        primary -> Color(0x885FA8F5)
        else -> TvColors.PillBorder
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier
            .height(27.dp)
            .clip(TvShapes.Pill)
            .background(bg)
            .border(if (isFocused) 1.1.dp else 0.7.dp, borderColor, TvShapes.Pill)
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
    ) {
        if (leadingIcon != null) {
            TvGlyph(leadingIcon, fg, Modifier.size(11.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = if (primary || isFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
        if (trailingIcon != null) {
            Spacer(Modifier.width(4.dp))
            TvGlyph(trailingIcon, fg, Modifier.size(11.dp))
        }
    }
}

@Composable
private fun ActionButton(
    text: String,
    focusRequester: FocusRequester,
    primary: Boolean,
    width: Dp,
    fontSize: TextUnit = 13.sp,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val bg = when {
        primary && isFocused -> Color(0xFF8CC3FA)
        primary -> TvColors.Accent
        isFocused -> TvColors.FocusBg
        else -> TvColors.PillBg
    }
    val borderColor = when {
        isFocused -> TvColors.FocusBorder
        primary -> Color(0x885FA8F5)
        else -> TvColors.PillBorder
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(width)
            .height(36.dp)
            .clip(TvShapes.Pill)
            .background(bg)
            .border(if (isFocused) 1.2.dp else 0.7.dp, borderColor, TvShapes.Pill)
            .focusRequester(focusRequester)
            .onFocusChanged { isFocused = it.isFocused }
            .clickable(onClick = onClick),
    ) {
        Text(
            text = text,
            color = if (primary) TvColors.OnAccent else TvColors.Text,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun HairlineVertical(height: Dp, horizontalPadding: Dp) {
    Box(
        modifier = Modifier
            .padding(horizontal = horizontalPadding)
            .width(1.dp)
            .height(height)
            .background(TvColors.Hairline),
    )
}
