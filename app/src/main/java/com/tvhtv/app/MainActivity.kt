package com.tvhtv.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

@UnstableApi
class MainActivity : ComponentActivity(), TvActions {

    private val uiHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newFixedThreadPool(3)

    private lateinit var prefs: SharedPreferences
    private lateinit var localRecorder: LocalRecorder
    private var displayHdrCaps = BroadcastVideo.DisplayHdrCaps()
    private var hasHardwareTvDeinterlacer: Boolean = false
    private var subtitlesEnabled: Boolean = true
    private val interlacedChannelKeys = HashSet<String>()
    private val hlg10BitChannelKeys = HashSet<String>()
    private val failedAudioSigs = HashSet<String>()
    private var activeDeinterlaceEffect: Boolean = false
    private var deinterlaceFailed: Boolean = false
    private var activeVideoEnhanceEffect: Boolean = false
    private var activeHlgFixEffect: Boolean = false
    private var videoEnhanceFailed: Boolean = false
    private var activeVideoDecoderName: String? = null
    private var activeAudioDecoderName: String? = null
    private var activeChannelId: String? = null
    private var streamStartMs: Long = 0L
    private var lastStreamStartRequestMs: Long = 0L
    private var loggedCuesForStream: Boolean = false
    private var lastObservedChannelId: String? = null
    private var lastObservedProgramKey: String? = null
    private var playerView: PlayerView? = null
    private var subtitleOverlay: SubtitleView? = null
    private var lastRawCues: List<Cue> = emptyList()
    private var player: ExoPlayer? = null
    private var playerVersion by mutableIntStateOf(0)

    private var config: Tvheadend.Config? = null
    private var server: Tvheadend? = null
    private var lanConfigServer: LanConfigServer? = null
    private var webRemoteServer: WebRemoteServer? = null
    private var legacyMuted: Boolean = false
    private var rawLoadedChannels: List<Tvheadend.Channel> = emptyList()
    private val triedRoutesForTune = HashSet<Int>()
    private var previousChannel: Tvheadend.Channel? = null
    private var pendingUpdateApk: java.io.File? = null
    private var guideUntilSec: Long = 0L
    private var digits: String = ""
    private var lastBackMs: Long = 0L
    private var lastRecordingBackMs: Long = 0L
    private var pendingRecordingResumeMs: Long = 0L
    private var scrubActive: Boolean = false
    private var scrubTargetMs: Long = 0L
    private var scrubHoldStartMs: Long = 0L
    private var lastScrubStepAppliedMs: Long = 0L
    private var seekDeltaAccumMs: Long = 0L
    private var lastSeekCommitTargetMs: Long = -1L
    private var lastSeekCommitAtMs: Long = 0L
    private var connectionRequest: Int = 0
    private var playbackRequest: Int = 0
    private var streamRetryAttempt: Int = 0
    private var guideRequest: Int = 0
    private var dvrRequest: Int = 0
    private var updateRequest: Int = 0
    private var resumed: Boolean = false
    private var screenReceiverRegistered: Boolean = false

    private val screenWakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_SCREEN_ON) return
            uiHandler.removeCallbacks(screenWakeRefreshTask)
            uiHandler.postDelayed(screenWakeRefreshTask, 450L)
        }
    }
    private val screenWakeRefreshTask = Runnable {
        if (!resumed || isDestroyed) return@Runnable
        if (System.currentTimeMillis() - lastStreamStartRequestMs < 2_500L) return@Runnable
        if (uiState.connected && (uiState.tuned != null || uiState.playingRecording != null)) {
            startStream(resetRetries = true)
        }
    }
    private val streamRetryTask = Runnable {
        if (resumed && !isDestroyed && uiState.connected && (uiState.tuned != null || uiState.playingRecording != null)) {
            startStream(resetRetries = false)
        }
    }

    private var uiState by mutableStateOf(TvUiState())

    private val hideInfobarTask = Runnable {
        if (uiState.osd == OsdMode.INFOBAR && !scrubActive && !(uiState.playingRecording != null && uiState.recordingPaused)) {
            setOsd(OsdMode.NONE)
        }
    }
    private val commitScrubTask = Runnable { commitScrub() }
    private val clearSeekDeltaTask = Runnable {
        seekDeltaAccumMs = 0L
        if (uiState.recordingSeekDeltaMs != 0L) {
            uiState = uiState.copy(recordingSeekDeltaMs = 0L)
        }
    }
    private val recordingProgressTask = object : Runnable {
        override fun run() {
            val rec = uiState.playingRecording
            if (!resumed || isDestroyed || rec == null || uiState.osd != OsdMode.INFOBAR) return
            if (!scrubActive) {
                syncRecordingProgress()
            }
            uiHandler.postDelayed(this, 500L)
        }
    }
    private val commitDigitsTask = Runnable { commitDigits() }
    private val hideBadgeTask = Runnable {
        uiState = uiState.copy(badgeText = null)
    }
    private val hideProgramAlertTask = Runnable {
        if (uiState.programAlert != null) {
            uiState = uiState.copy(programAlert = null)
        }
    }
    private val hideUpdateToastTask = Runnable {
        if (uiState.showUpdateToast) {
            uiState = uiState.copy(showUpdateToast = false)
        }
    }
    private val startupUpdateCheckTask = Runnable {
        if (!uiState.updateAutoCheckDisabled) {
            checkForUpdate(manual = false)
        }
    }
    private val bufferingWatchdogTask = Runnable {
        handleBufferingStall()
    }
    private val tickerTask = object : Runnable {
        override fun run() {
            val now = epochSec()
            val st = uiState
            var nextState = st
            // Avoid recomposing Compose OSD unless a time-bearing OSD (Infobar/EPG) needs a 30s tick
            val recordingTick = st.localRecordingChannelId != null
                && (st.osd == OsdMode.MENU || st.osd == OsdMode.INFOBAR)
            val needsClockTick = st.osd == OsdMode.INFOBAR || st.osd == OsdMode.EPG
            if ((recordingTick && now != st.clockEpochSec)
                || (needsClockTick && now / 30L != st.clockEpochSec / 30L)
            ) {
                nextState = nextState.copy(clockEpochSec = now)
            }
            val tuned = st.tuned
            // Check any user-reserved EPG program reminders across all channels (supports early lead time)
            if (st.reminders.isNotEmpty() && st.guide.isNotEmpty()) {
                val leadSec = st.reminderLeadMin.coerceAtLeast(0) * 60L
                var firedKey: String? = null
                var firedAlert: ProgramAlert? = null
                outer@ for (ch in st.channels) {
                    val progs = st.guide[ch.id] ?: continue
                    for (p in progs) {
                        val key = st.reminderKey(p)
                        if (key in st.reminders && now >= p.start - leadSec && now < p.start + 120L) {
                            val minsBefore = if (p.start > now) {
                                ((p.start - now + 59L) / 60L).toInt().coerceAtLeast(1)
                            } else 0
                            firedKey = key
                            firedAlert = ProgramAlert(
                                channelId = ch.id,
                                channelName = ch.name,
                                channelNumber = ch.number,
                                logoUrl = st.logoUrlFor(ch),
                                current = p,
                                next = progs.firstOrNull { it.start >= p.end },
                                isReminder = true,
                                leadMinutes = minsBefore,
                                triggeredAtMs = System.currentTimeMillis(),
                            )
                            break@outer
                        }
                    }
                }
                if (firedKey != null && firedAlert != null) {
                    val remaining = st.reminders - firedKey
                    prefs.edit().putStringSet("reminders", remaining).apply()
                    nextState = nextState.copy(
                        clockEpochSec = now,
                        reminders = remaining,
                        programAlert = firedAlert,
                    )
                    uiHandler.removeCallbacks(hideProgramAlertTask)
                    uiHandler.postDelayed(hideProgramAlertTask, REMINDER_ALERT_TIMEOUT_MS)
                }
            }
            if (tuned != null && nextState.programAlert?.isReminder != true) {
                val curProg = st.currentProgram(tuned.id, now)
                val curKey = curProg?.let { "${tuned.id}|${it.id}|${it.start}" }
                if (lastObservedChannelId != tuned.id) {
                    lastObservedChannelId = tuned.id
                    lastObservedProgramKey = curKey
                } else if (curKey != null && curKey != lastObservedProgramKey) {
                    val hadPrevious = lastObservedProgramKey != null
                    lastObservedProgramKey = curKey
                    if (hadPrevious && st.osd == OsdMode.NONE) {
                        val nextProg = st.nextProgram(tuned.id, now)
                        nextState = nextState.copy(
                            clockEpochSec = now,
                            programAlert = ProgramAlert(
                                channelId = tuned.id,
                                channelName = tuned.name,
                                channelNumber = tuned.number,
                                logoUrl = st.logoUrlFor(tuned),
                                current = curProg,
                                next = nextProg,
                            ),
                        )
                        uiHandler.removeCallbacks(hideProgramAlertTask)
                        uiHandler.postDelayed(hideProgramAlertTask, PROGRAM_ALERT_TIMEOUT_MS)
                    }
                }
            }
            if (nextState !== st) {
                uiState = nextState
            }
            if ((server != null || uiState.savedXmltvUrl.isNotEmpty()) && guideUntilSec > 0L && now >= guideUntilSec && !uiState.loadingGuide) {
                loadGuide()
            }
            uiHandler.postDelayed(this, 10_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = handleBack()
        })
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        runCatching { WindowCompat.setDecorFitsSystemWindows(window, false) }

        displayHdrCaps = BroadcastVideo.probeDisplayHdrCaps(this)
        hasHardwareTvDeinterlacer = BroadcastVideo.hasHardwareTvDeinterlacer(this)
        prefs = getSharedPreferences("tvh", MODE_PRIVATE)
        localRecorder = LocalRecorder(this)
        val savedAddress = prefs.getString("address", "").orEmpty()
        val savedUser = prefs.getString("user", "").orEmpty()
        val savedPassword = prefs.getString("password", "").orEmpty()
        val savedProfile = prefs.getString("profile", "pass").orEmpty().ifBlank { "pass" }
        val savedM3uUrl = prefs.getString("m3u_url", "").orEmpty()
        val savedXmltvUrl = prefs.getString("xmltv_url", "").orEmpty()
        val savedDeinterlace = prefs.getInt("deinterlace", BroadcastVideo.DEINTERLACE_AUTO)
            .coerceIn(0, TvUiState.DEINTERLACE_LABELS.lastIndex)
        val savedHdrMode = prefs.getInt("hdr_mode", BroadcastVideo.HDR_AUTO)
            .coerceIn(0, TvUiState.HDR_LABELS.lastIndex)
        val savedVideoDecoderMode = prefs.getInt("video_decoder_mode", BroadcastVideo.VIDEO_DECODER_HARDWARE)
            .coerceIn(0, TvUiState.VIDEO_DECODER_LABELS.lastIndex)
        val savedAudioDecoderMode = prefs.getInt("audio_decoder_mode", BroadcastVideo.AUDIO_DECODER_SOFTWARE)
            .coerceIn(0, TvUiState.AUDIO_DECODER_LABELS.lastIndex)
        val savedHlgFixMode = prefs.getInt("hlg_fix_mode", BroadcastVideo.HLG_FIX_OFF)
            .coerceIn(0, TvUiState.HLG_FIX_LABELS.lastIndex)
        val savedSharpenMode = prefs.getInt("sharpen_mode", BroadcastVideo.SHARPEN_OFF)
            .coerceIn(0, TvUiState.SHARPEN_LABELS.lastIndex)
        val savedRecordMode = prefs.getInt("record_mode", TvUiState.RECORD_MODE_REMOTE)
            .coerceIn(0, TvUiState.RECORD_MODE_LABELS.lastIndex)
        val savedZapDirection = prefs.getInt("zap_direction", TvUiState.ZAP_DOWN_NEXT)
            .coerceIn(0, TvUiState.ZAP_DIRECTION_LABELS.lastIndex)
        val savedBackRecall = prefs.getBoolean("back_recall_enabled", true)
        val savedDigitTimeoutMs = prefs.getInt("digit_timeout_ms", 2500)
            .let { if (it in TvUiState.DIGIT_TIMEOUT_OPTIONS) it else 2500 }
        val savedReminderLead = prefs.getInt("reminder_lead_min", 1)
            .let { if (it in TvUiState.REMINDER_LEAD_OPTIONS) it else 1 }
        val savedShowLogos = prefs.getBoolean("show_logos", true)
        val savedWebRemoteEnabled = prefs.getBoolean("web_remote_enabled", true)
        val savedM3uGroupMode = prefs.getInt("m3u_group_mode", TvUiState.M3U_GROUP_MERGE)
            .coerceIn(0, TvUiState.M3U_GROUP_LABELS.lastIndex)
        val savedMergeDuplicates = prefs.getBoolean("merge_duplicate_channels", true)
        val savedM3uSources = M3uSourceStore.loadAndMigrate(prefs, filesDir)
        val effectiveM3uUrl = savedM3uSources.firstOrNull { it.isUrl && it.enabled }?.url
            ?: savedM3uSources.firstOrNull { it.isUrl }?.url
            ?: savedM3uUrl
        val savedUploadedM3uName = savedM3uSources.firstOrNull { it.isFile && it.enabled }?.fileName
            ?: savedM3uSources.firstOrNull { it.isFile }?.fileName.orEmpty()
        subtitlesEnabled = prefs.getBoolean("subtitles_enabled", true)
        interlacedChannelKeys.clear()
        interlacedChannelKeys.addAll(prefs.getStringSet("interlaced_channels", emptySet()).orEmpty())
        val savedFavs = prefs.getStringSet("favorites", emptySet()).orEmpty().toSet()
        val appVersion = AppUpdater.currentVersionName(this)
        val savedUpdateAutoDisabled = prefs.getBoolean("update_auto_disabled", false)
        val savedSkippedUpdate = prefs.getString("update_skipped_version", "").orEmpty()
        val nowSec = epochSec()
        val savedReminders = prefs.getStringSet("reminders", emptySet()).orEmpty()
            .filter { key ->
                val startPart = key.split('|').getOrNull(1)?.toLongOrNull() ?: 0L
                startPart > nowSec - 600L
            }
            .toSet()

        val hasEnabledM3u = savedM3uSources.any { it.enabled }
        val hasAnySource = savedAddress.isNotEmpty() || hasEnabledM3u
        uiState = TvUiState(
            osd = if (hasAnySource) OsdMode.NONE else OsdMode.CONNECT,
            savedAddress = savedAddress,
            savedUser = savedUser,
            savedPassword = savedPassword,
            savedProfile = savedProfile,
            savedM3uUrl = effectiveM3uUrl,
            savedXmltvUrl = savedXmltvUrl,
            uploadedM3uName = savedUploadedM3uName,
            m3uSources = savedM3uSources,
            m3uGroupMode = savedM3uGroupMode,
            mergeDuplicateChannels = savedMergeDuplicates,
            webRemoteEnabled = savedWebRemoteEnabled,
            ratioIndex = 0,
            deinterlaceMode = savedDeinterlace,
            hdrMode = savedHdrMode,
            videoDecoderMode = savedVideoDecoderMode,
            audioDecoderMode = savedAudioDecoderMode,
            hlgFixMode = savedHlgFixMode,
            sharpenMode = savedSharpenMode,
            recordMode = savedRecordMode,
            zapDirection = savedZapDirection,
            backRecallEnabled = savedBackRecall,
            digitTimeoutMs = savedDigitTimeoutMs,
            reminderLeadMin = savedReminderLead,
            showLogos = savedShowLogos,
            favorites = savedFavs,
            reminders = savedReminders,
            appVersion = appVersion,
            updateAutoCheckDisabled = savedUpdateAutoDisabled,
            skippedUpdateVersion = savedSkippedUpdate,
            clockEpochSec = nowSec,
        )

        setContent {
            val tvDensity = rememberTvDensity()
            CompositionLocalProvider(LocalDensity provides tvDensity) {
                TvHTheme {
                    val state = uiState
                    val pVer = playerVersion
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(TvColors.WindowBg),
                    ) {
                        VideoSurface(
                            ratioIndex = state.ratioIndex,
                            playerVersion = pVer,
                            playerProvider = ::currentPlayer,
                            onBindView = ::bindPlayerView,
                            onTapZone = ::handleVideoTap,
                        )

                        TvOsdOverlay(state = state, actions = this@MainActivity)
                    }
                }
            }
        }

        window.decorView.post { hideSystemBars() }

        if (hasAnySource) {
            val candidate = if (savedAddress.isNotEmpty()) {
                runCatching { Tvheadend.Config(savedAddress, savedUser, savedPassword, savedProfile) }.getOrNull()
            } else null
            if (candidate != null || hasEnabledM3u) {
                connect(candidate, savedM3uSources, savedXmltvUrl)
            } else {
                setOsd(OsdMode.CONNECT)
            }
        } else {
            startLanConfigServer()
        }
        if (savedWebRemoteEnabled) {
            startWebRemoteServer()
        }

        if (!savedUpdateAutoDisabled) {
            uiHandler.postDelayed(startupUpdateCheckTask, 5_000L)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenWakeReceiver,
                IntentFilter(Intent.ACTION_SCREEN_ON),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            screenReceiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        window.decorView.post { hideSystemBars() }
        if (uiState.osd == OsdMode.CONNECT) startLanConfigServer()
        if (uiState.webRemoteEnabled) startWebRemoteServer()
        if (uiState.connected && (uiState.tuned != null || uiState.playingRecording != null)) {
            val exo = player
            val needsRestart = exo == null
                || exo.playerError != null
                || exo.playbackState == Player.STATE_IDLE
                || exo.playbackState == Player.STATE_ENDED
                || uiState.osd == OsdMode.PLAYBACK_ERROR
                || uiState.statusRetry
            if (needsRestart) {
                startStream(resetRetries = true)
            }
        }
        val pendingApk = pendingUpdateApk
        if (pendingApk != null && pendingApk.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                pendingUpdateApk = null
                runCatching { AppUpdater.installApk(this, pendingApk) }
            }
        }
        uiHandler.removeCallbacks(tickerTask)
        uiHandler.post(tickerTask)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        uiHandler.removeCallbacks(tickerTask)
        uiHandler.removeCallbacks(recordingProgressTask)
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        scrubActive = false
        seekDeltaAccumMs = 0L
        lastSeekCommitTargetMs = -1L
        uiHandler.removeCallbacks(screenWakeRefreshTask)
        uiHandler.removeCallbacks(streamRetryTask)
        releasePlayer()
    }

    override fun onStop() {
        super.onStop()
        resumed = false
        uiHandler.removeCallbacks(tickerTask)
        uiHandler.removeCallbacks(recordingProgressTask)
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        scrubActive = false
        seekDeltaAccumMs = 0L
        lastSeekCommitTargetMs = -1L
        uiHandler.removeCallbacks(screenWakeRefreshTask)
        uiHandler.removeCallbacks(streamRetryTask)
        stopLanConfigServer()
        stopWebRemoteServer()
        releasePlayer()
    }

    override fun onDestroy() {
        if (screenReceiverRegistered) {
            screenReceiverRegistered = false
            runCatching { unregisterReceiver(screenWakeReceiver) }
        }
        stopLanConfigServer()
        stopWebRemoteServer()
        if (::localRecorder.isInitialized) {
            runCatching { localRecorder.stopRecording() }
        }
        uiHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        runCatching {
            val decor = window.decorView
            if (Build.VERSION.SDK_INT >= 30) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                WindowCompat.getInsetsController(window, decor).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            } else {
                decor.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                )
            }
        }
    }

    private fun currentPlayer(): ExoPlayer? = player

    private fun bindPlayerView(pv: PlayerView) {
        playerView = pv
        if (subtitleOverlay == null || subtitleOverlay?.parent == null) {
            pv.subtitleView?.visibility = View.GONE
            val frame = pv.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_content_frame)
            if (frame != null) {
                val existing = frame.findViewWithTag<SubtitleView>("tvhtv_subtitles")
                val sv = existing ?: SubtitleView(pv.context).apply {
                    tag = "tvhtv_subtitles"
                    BroadcastVideo.styleSubtitleView(this)
                    frame.addView(
                        this,
                        ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }
                subtitleOverlay = sv
            }
        }
        if (pv.player !== player) pv.player = player
    }

    private fun currentVideoAspect(exo: ExoPlayer?): Float {
        val vs = exo?.videoSize ?: return 0f
        if (vs.width <= 0 || vs.height <= 0) return 0f
        val par = if (vs.pixelWidthHeightRatio > 0f) vs.pixelWidthHeightRatio else 1f
        var aspect = (vs.width.toFloat() * par) / vs.height.toFloat()
        // Guard against half-height interlaced field reporting (e.g. 1920x540 -> 3.55)
        if (aspect > 2.5f) aspect /= 2f
        return aspect.coerceIn(1.0f, 2.4f)
    }

    private fun renderCues(exo: ExoPlayer?, rawCues: List<Cue>) {
        lastRawCues = rawCues
        val aspect = currentVideoAspect(exo)
        if (rawCues.isNotEmpty() && !loggedCuesForStream) {
            loggedCuesForStream = true
            val first = rawCues.first()
            val bmp = first.bitmap
            Log.i(
                "TvH-Diag",
                "cues=${rawCues.size} aspect=$aspect bmp=${bmp?.width}x${bmp?.height} size=${first.size} bmpH=${first.bitmapHeight} pos=${first.position} line=${first.line} text=${first.text?.take(24)}",
            )
        }
        val normalized = BroadcastVideo.normalizeCuesForAspect(rawCues, aspect)
        subtitleOverlay?.setCues(normalized)
    }

    private fun handleVideoTap(xFraction: Float) {
        val st = uiState
        when {
            st.osd == OsdMode.CONNECT -> Unit
            st.osd != OsdMode.NONE -> setOsd(OsdMode.NONE)
            st.statusRetry && !st.statusMessage.isNullOrEmpty() -> startStream()
            !st.connected -> setOsd(OsdMode.CONNECT)
            xFraction < 0.28f -> setOsd(OsdMode.CHANNELS)
            xFraction > 0.72f -> setOsd(OsdMode.MENU)
            else -> setOsd(OsdMode.INFOBAR)
        }
    }

    // =========================================================================
    // TvActions Implementation
    // =========================================================================

    override fun setOsd(mode: OsdMode) {
        uiHandler.removeCallbacks(hideInfobarTask)
        uiHandler.removeCallbacks(recordingProgressTask)
        val keepReminder = uiState.programAlert?.isReminder == true && mode == OsdMode.INFOBAR
        if (mode != OsdMode.NONE && !keepReminder) {
            uiHandler.removeCallbacks(hideProgramAlertTask)
        }
        val wasConnect = uiState.osd == OsdMode.CONNECT
        if (wasConnect && mode != OsdMode.CONNECT) {
            hideKeyboard()
            stopLanConfigServer()
        }
        uiState = uiState.copy(
            osd = mode,
            epgDetail = if (mode != OsdMode.EPG) null else uiState.epgDetail,
            connectError = if (mode == OsdMode.CONNECT) uiState.connectError else null,
            programAlert = if (mode != OsdMode.NONE && !keepReminder) null else uiState.programAlert,
            clockEpochSec = epochSec(),
        )
        if (mode == OsdMode.CONNECT) {
            uiHandler.removeCallbacks(streamRetryTask)
            uiState = uiState.copy(streamLoading = false, streamLoadingText = null)
            startLanConfigServer()
        } else if (mode == OsdMode.INFOBAR) {
            if (uiState.playingRecording != null) {
                if (!scrubActive) syncRecordingProgress()
                uiHandler.postDelayed(recordingProgressTask, 500L)
                if (!uiState.recordingPaused && !scrubActive) {
                    uiHandler.postDelayed(hideInfobarTask, INFOBAR_TIMEOUT_MS)
                }
            } else {
                uiHandler.postDelayed(hideInfobarTask, INFOBAR_TIMEOUT_MS)
            }
        }
    }

    override fun selectFilter(filter: String) {
        uiState = uiState.copy(filter = filter)
    }

    override fun tune(channel: Tvheadend.Channel) {
        tuneInternal(channel, showInfobar = true)
    }

    private fun tuneInternal(channel: Tvheadend.Channel, showInfobar: Boolean) {
        pendingRecordingResumeMs = 0L
        scrubActive = false
        seekDeltaAccumMs = 0L
        lastSeekCommitTargetMs = -1L
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        uiHandler.removeCallbacks(recordingProgressTask)
        val prev = uiState.tuned
        val changed = prev?.id != channel.id || uiState.playingRecording != null
        if (prev != null && prev.id != channel.id) {
            previousChannel = prev
        }
        if (changed) {
            failedAudioSigs.clear()
            triedRoutesForTune.clear()
            lastObservedChannelId = channel.id
            val curProg = uiState.currentProgram(channel.id, epochSec())
            lastObservedProgramKey = curProg?.let { "${channel.id}|${it.id}|${it.start}" }
        }
        val targetRouteIdx = if (changed) loadChannelRouteIndex(channel) else uiState.activeRouteIndex.coerceIn(0, (channel.routes.size - 1).coerceAtLeast(0))
        uiHandler.removeCallbacks(hideProgramAlertTask)
        val targetRatio = loadChannelRatio(channel.id)
        val targetVideoDecoder = loadChannelVideoDecoder(channel.id)
        val targetAudioDecoder = loadChannelAudioDecoder(channel.id)
        val targetHlgFix = loadChannelHlgFix(channel.id)
        val hasVideoOverride = hasChannelVideoDecoder(channel.id)
        val hasAudioOverride = hasChannelAudioDecoder(channel.id)
        val hasHlgOverride = hasChannelHlgFix(channel.id)
        playerView?.resizeMode = RESIZE_MODES[targetRatio]
        uiState = uiState.copy(
            tuned = channel,
            activeRouteIndex = targetRouteIdx,
            playingRecording = null,
            ratioIndex = targetRatio,
            videoDecoderMode = targetVideoDecoder,
            audioDecoderMode = targetAudioDecoder,
            videoDecoderPerChannel = hasVideoOverride,
            audioDecoderPerChannel = hasAudioOverride,
            hlgFixMode = targetHlgFix,
            hlgFixPerChannel = hasHlgOverride,
            programAlert = null,
            streamMeta = if (changed) "" else uiState.streamMeta,
            streamDiagnostics = if (changed) emptyList() else uiState.streamDiagnostics,
            colorSourceHint = if (changed) "" else uiState.colorSourceHint,
            audioOptions = if (changed) emptyList() else uiState.audioOptions,
            subtitleOptions = if (changed) emptyList() else uiState.subtitleOptions,
        )
        if (uiState.connected) {
            prefs.edit().putString("channel", channel.id).apply()
            if (changed || player == null || player?.playerError != null) startStream()
        }
        if (showInfobar) setOsd(OsdMode.INFOBAR)
    }

    override fun toggleFavorite(channel: Tvheadend.Channel) {
        if (!uiState.connected) return
        val key = uiState.favoriteKey(channel)
        val next = uiState.favorites.toMutableSet()
        val added = next.add(key)
        if (!added) next.remove(key)
        prefs.edit().putStringSet("favorites", next.toSet()).apply()
        uiState = uiState.copy(favorites = next.toSet())
        showNotice(if (added) "已收藏 ${channel.name}" else "已取消收藏 ${channel.name}")
    }

    override fun setProgramAction(
        channel: Tvheadend.Channel,
        program: Tvheadend.Program,
        remind: Boolean,
        record: Boolean,
    ) {
        val st = uiState
        val key = st.reminderKey(program)
        val nextRem = st.reminders.toMutableSet()
        if (remind) nextRem.add(key) else nextRem.remove(key)
        if (nextRem != st.reminders) {
            prefs.edit().putStringSet("reminders", nextRem.toSet()).apply()
            uiState = uiState.copy(reminders = nextRem.toSet())
        }

        val useLocal = st.effectiveRecordMode() == TvUiState.RECORD_MODE_LOCAL || channel.isExternal()
        val isAiring = program.start <= epochSec() && program.end > epochSec()
        if (useLocal) {
            val isLocallyRecordingThis = st.localRecordingChannelId == channel.id && isAiring
            if (record && isAiring && !isLocallyRecordingThis) {
                startLocalRecordingFor(channel, program.title)
                if (remind) showNotice("已预约提醒并开始本地录制：${program.title}")
            } else if (!record && isLocallyRecordingThis) {
                stopLocalRecordingInternal(notice = if (remind) "已停止本地录制，保留开播提醒" else "已停止本地录制")
            } else {
                showNotice(if (remind) "已预约开播提醒 ${program.title}" else "已取消预约 ${program.title}")
            }
            return
        }

        val activeServer = server
        if (!st.hasTvheadend || activeServer == null) {
            showNotice(if (remind) "已预约开播提醒 ${program.title}" else "已取消预约 ${program.title}")
            return
        }

        val existingDvr = st.dvrEntryFor(program)
        val wantsRecord = record && st.canDvrRecord(program)

        if (wantsRecord && existingDvr == null) {
            val label = if (remind) "已预约开播提醒并录制 ${program.title}" else "已提交服务端录制 ${program.title}"
            worker.execute {
                try {
                    activeServer.createDvrByEvent(program.id)
                    uiHandler.post {
                        if (isDestroyed) return@post
                        showNotice(label)
                        refreshRecordings()
                    }
                } catch (e: Exception) {
                    uiHandler.post {
                        if (!isDestroyed) showNotice(e.message ?: "服务端录制失败")
                    }
                }
            }
        } else if (!record && existingDvr != null) {
            worker.execute {
                try {
                    activeServer.cancelDvrEntry(existingDvr.uuid)
                    uiHandler.post {
                        if (isDestroyed) return@post
                        showNotice(if (remind) "已取消录制，保留开播提醒" else "已取消预约与录制")
                        refreshRecordings()
                    }
                } catch (e: Exception) {
                    uiHandler.post {
                        if (!isDestroyed) showNotice(e.message ?: "取消录制失败")
                    }
                }
            }
        } else {
            val msg = when {
                remind && existingDvr != null -> "已设为提醒并录制 ${program.title}"
                remind -> "已预约开播提醒 ${program.title}"
                existingDvr != null -> "仅保留服务端录制 ${program.title}"
                else -> "已取消预约 ${program.title}"
            }
            showNotice(msg)
        }
    }

    override fun openRecordings() {
        setOsd(OsdMode.RECORDINGS)
        refreshRecordings()
    }

    override fun refreshRecordings() {
        val activeServer = if (uiState.hasTvheadend) server else null
        val req = ++dvrRequest
        uiState = uiState.copy(loadingDvr = true)
        worker.execute {
            val localEntries = runCatching { localRecorder.listAsDvrEntries() }.getOrDefault(emptyList())
            var remoteError: String? = null
            val remoteEntries = if (activeServer != null) {
                try {
                    activeServer.dvrEntries()
                } catch (e: Exception) {
                    remoteError = e.message ?: "读取远端录制列表失败"
                    emptyList()
                }
            } else emptyList()
            val merged = (localEntries + remoteEntries).sortedByDescending { it.start }
            uiHandler.post {
                if (req != dvrRequest || isDestroyed) return@post
                uiState = uiState.copy(dvrEntries = merged, loadingDvr = false)
                if (remoteError != null && uiState.osd == OsdMode.RECORDINGS) {
                    showNotice(remoteError)
                }
            }
        }
    }

    override fun playRecording(entry: Tvheadend.DvrEntry) {
        val isLocal = LocalRecorder.isLocalUuid(entry.uuid)
        if (!isLocal && (!uiState.hasTvheadend || server == null)) {
            showNotice("远端录像需要连接 Tvheadend 服务器")
            return
        }
        if (!entry.finished && !entry.recording) {
            showNotice("该节目尚未开始录制")
            return
        }
        pendingRecordingResumeMs = 0L
        scrubActive = false
        seekDeltaAccumMs = 0L
        lastSeekCommitTargetMs = -1L
        lastRecordingBackMs = 0L
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        val estDurMs = ((entry.stop - entry.start) * 1000L).coerceAtLeast(0L)
        val recChId = entry.channelId.orEmpty()
        val recVideoDecoder = if (recChId.isNotEmpty()) loadChannelVideoDecoder(recChId) else globalVideoDecoderMode()
        val recAudioDecoder = if (recChId.isNotEmpty()) loadChannelAudioDecoder(recChId) else globalAudioDecoderMode()
        val recHlgFix = if (recChId.isNotEmpty()) loadChannelHlgFix(recChId) else globalHlgFixMode()
        val recVideoOverride = recChId.isNotEmpty() && hasChannelVideoDecoder(recChId)
        val recAudioOverride = recChId.isNotEmpty() && hasChannelAudioDecoder(recChId)
        val recHlgOverride = recChId.isNotEmpty() && hasChannelHlgFix(recChId)
        uiState = uiState.copy(
            playingRecording = entry,
            videoDecoderMode = recVideoDecoder,
            audioDecoderMode = recAudioDecoder,
            videoDecoderPerChannel = recVideoOverride,
            audioDecoderPerChannel = recAudioOverride,
            hlgFixMode = recHlgFix,
            hlgFixPerChannel = recHlgOverride,
            recordingPosMs = 0L,
            recordingDurMs = estDurMs,
            recordingPaused = false,
            recordingSeekDeltaMs = 0L,
            streamMeta = "",
            streamDiagnostics = emptyList(),
            colorSourceHint = "",
            audioOptions = emptyList(),
            subtitleOptions = emptyList(),
        )
        setOsd(OsdMode.INFOBAR)
        startStream()
    }

    override fun toggleRecordingPlayPause() {
        val exo = player ?: return
        if (uiState.playingRecording == null) return
        if (scrubActive) commitScrub()
        val nextPlay = !exo.playWhenReady
        exo.playWhenReady = nextPlay
        uiState = uiState.copy(recordingPaused = !nextPlay)
        setOsd(OsdMode.INFOBAR)
    }

    override fun cancelRecording(entry: Tvheadend.DvrEntry) {
        if (LocalRecorder.isLocalUuid(entry.uuid)) {
            worker.execute {
                val ok = localRecorder.deleteRecording(entry.uuid)
                val stillRec = localRecorder.isRecording()
                uiHandler.post {
                    if (isDestroyed) return@post
                    if (!stillRec && uiState.localRecordingChannelId != null) {
                        uiState = uiState.copy(
                            localRecordingChannelId = null,
                            localRecordingChannelName = null,
                            localRecordingStartedSec = 0L,
                        )
                    }
                    if (uiState.playingRecording?.uuid == entry.uuid) {
                        stopRecordingPlayback()
                    }
                    showNotice(if (ok) "已删除本地录像：${entry.title}" else "删除本地录像失败")
                    refreshRecordings()
                }
            }
            return
        }
        if (!uiState.hasTvheadend) return
        val activeServer = server ?: return
        worker.execute {
            try {
                activeServer.cancelDvrEntry(entry.uuid)
                uiHandler.post {
                    if (isDestroyed) return@post
                    if (uiState.playingRecording?.uuid == entry.uuid) {
                        stopRecordingPlayback()
                    }
                    showNotice("已删除录像：${entry.title}")
                    refreshRecordings()
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (!isDestroyed) showNotice(e.message ?: "删除录像失败")
                }
            }
        }
    }

    override fun stopRecordingPlayback() {
        if (uiState.playingRecording == null) return
        pendingRecordingResumeMs = 0L
        scrubActive = false
        seekDeltaAccumMs = 0L
        lastSeekCommitTargetMs = -1L
        lastRecordingBackMs = 0L
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        uiHandler.removeCallbacks(recordingProgressTask)
        val tunedId = uiState.tuned?.id
        val liveVideoDecoder = if (tunedId != null) loadChannelVideoDecoder(tunedId) else globalVideoDecoderMode()
        val liveAudioDecoder = if (tunedId != null) loadChannelAudioDecoder(tunedId) else globalAudioDecoderMode()
        val liveHlgFix = if (tunedId != null) loadChannelHlgFix(tunedId) else globalHlgFixMode()
        val liveVideoOverride = tunedId != null && hasChannelVideoDecoder(tunedId)
        val liveAudioOverride = tunedId != null && hasChannelAudioDecoder(tunedId)
        val liveHlgOverride = tunedId != null && hasChannelHlgFix(tunedId)
        uiState = uiState.copy(
            playingRecording = null,
            videoDecoderMode = liveVideoDecoder,
            audioDecoderMode = liveAudioDecoder,
            videoDecoderPerChannel = liveVideoOverride,
            audioDecoderPerChannel = liveAudioOverride,
            hlgFixMode = liveHlgFix,
            hlgFixPerChannel = liveHlgOverride,
            recordingPosMs = 0L,
            recordingDurMs = 0L,
            recordingPaused = false,
            recordingSeekDeltaMs = 0L,
        )
        if (uiState.tuned != null) {
            setOsd(OsdMode.INFOBAR)
            startStream()
            showNotice("已返回直播：${uiState.tuned?.name.orEmpty()}")
        } else {
            releasePlayer()
        }
    }

    private fun resolveRecordingDurationMs(exo: ExoPlayer?, entry: Tvheadend.DvrEntry?): Long {
        val exoDur = exo?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
        if (exoDur > 0L) return exoDur
        val est = if (entry != null) ((entry.stop - entry.start) * 1000L).coerceAtLeast(0L) else 0L
        return est.coerceAtLeast(uiState.recordingDurMs)
    }

    private fun syncRecordingProgress() {
        val rec = uiState.playingRecording ?: return
        val exo = player ?: return
        val now = System.currentTimeMillis()
        // Avoid snapping back to pre-seek position while ExoPlayer is still settling right after commitScrub
        if (lastSeekCommitTargetMs >= 0L && now - lastSeekCommitAtMs < 900L && exo.playbackState == Player.STATE_BUFFERING) {
            return
        }
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = resolveRecordingDurationMs(exo, rec)
        val paused = !exo.playWhenReady
        if (pos != uiState.recordingPosMs
            || dur != uiState.recordingDurMs
            || paused != uiState.recordingPaused
        ) {
            uiState = uiState.copy(
                recordingPosMs = pos,
                recordingDurMs = dur,
                recordingPaused = paused,
            )
        }
    }

    private fun stepRecordingScrub(dir: Int, repeatCount: Int) {
        val rec = uiState.playingRecording ?: return
        val exo = player ?: return
        val now = System.currentTimeMillis()
        // Throttle ~50ms hardware key repeats to a smooth, controllable cadence
        if (repeatCount > 0 && now - lastScrubStepAppliedMs < SCRUB_REPEAT_INTERVAL_MS) {
            return
        }
        val dur = resolveRecordingDurationMs(exo, rec)
        if (!scrubActive) {
            scrubActive = true
            scrubTargetMs = if (lastSeekCommitTargetMs >= 0L && now - lastSeekCommitAtMs < 1_200L) {
                lastSeekCommitTargetMs
            } else {
                exo.currentPosition.coerceAtLeast(0L)
            }
            if (uiState.recordingSeekDeltaMs == 0L) {
                seekDeltaAccumMs = 0L
            }
        }
        if (repeatCount == 0) {
            scrubHoldStartMs = now
        }
        lastScrubStepAppliedMs = now

        val heldMs = (now - scrubHoldStartMs).coerceAtLeast(0L)
        val stepMs = when {
            repeatCount == 0 -> 10_000L
            heldMs < 1_200L -> 10_000L
            heldMs < 2_800L -> 20_000L
            heldMs < 4_800L -> 30_000L
            else -> 60_000L
        }
        val prevTarget = scrubTargetMs
        val rawNext = prevTarget + dir * stepMs
        scrubTargetMs = if (dur > 0L) rawNext.coerceIn(0L, dur) else rawNext.coerceAtLeast(0L)
        seekDeltaAccumMs += (scrubTargetMs - prevTarget)

        uiHandler.removeCallbacks(hideInfobarTask)
        uiHandler.removeCallbacks(commitScrubTask)
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        val needsOpen = uiState.osd != OsdMode.INFOBAR
        uiState = uiState.copy(
            osd = OsdMode.INFOBAR,
            recordingPosMs = scrubTargetMs,
            recordingDurMs = dur,
            recordingSeekDeltaMs = seekDeltaAccumMs,
            clockEpochSec = epochSec(),
        )
        if (needsOpen) {
            uiHandler.removeCallbacks(recordingProgressTask)
            uiHandler.postDelayed(recordingProgressTask, 500L)
        }
        uiHandler.postDelayed(commitScrubTask, 360L)
    }

    private fun commitScrub() {
        if (!scrubActive) return
        uiHandler.removeCallbacks(commitScrubTask)
        val target = scrubTargetMs
        scrubActive = false
        lastSeekCommitTargetMs = target
        lastSeekCommitAtMs = System.currentTimeMillis()
        val exo = player
        if (exo != null && uiState.playingRecording != null) {
            exo.seekTo(target)
        }
        uiState = uiState.copy(
            recordingPosMs = target,
        )
        uiHandler.removeCallbacks(clearSeekDeltaTask)
        if (uiState.recordingSeekDeltaMs != 0L) {
            uiHandler.postDelayed(clearSeekDeltaTask, SEEK_DELTA_HOLD_MS)
        }
        if (uiState.osd == OsdMode.INFOBAR && !uiState.recordingPaused) {
            uiHandler.removeCallbacks(hideInfobarTask)
            uiHandler.postDelayed(hideInfobarTask, INFOBAR_TIMEOUT_MS)
        }
    }

    override fun openEpg(channelId: String?) {
        val target = channelId ?: uiState.tuned?.id ?: uiState.channels.firstOrNull()?.id
        uiState = uiState.copy(
            guideOffset = 0,
            epgChannelId = target,
            epgDetail = null,
        )
        setOsd(OsdMode.EPG)
        if ((server != null || uiState.savedXmltvUrl.isNotEmpty()) && (uiState.guide.isEmpty() || guideUntilSec == 0L)) {
            loadGuide()
        }
    }

    override fun selectEpgChannel(channelId: String) {
        uiState = uiState.copy(epgChannelId = channelId, epgDetail = null)
    }

    override fun shiftGuideDay(delta: Int) {
        val nextOffset = uiState.guideOffset + delta
        if (nextOffset < -1 || nextOffset > 6) {
            showNotice("已到节目单范围边界")
            return
        }
        uiState = uiState.copy(guideOffset = nextOffset, epgDetail = null)
        loadGuide()
    }

    override fun refreshGuide() {
        loadGuide()
    }

    override fun showEpgDetail(program: Tvheadend.Program?) {
        uiState = uiState.copy(epgDetail = program)
    }

    override fun cycleRatio(delta: Int) {
        val next = (uiState.ratioIndex + delta + RESIZE_MODES.size) % RESIZE_MODES.size
        uiState.tuned?.let { ch ->
            prefs.edit().putInt("ch_ratio_${channelPrefKey(ch.id)}", next).apply()
        }
        playerView?.resizeMode = RESIZE_MODES[next]
        uiState = uiState.copy(ratioIndex = next)
    }

    override fun cycleAudio(delta: Int) {
        val p = player ?: return
        val options = collectAudioOptions(p)
        if (options.size <= 1) return
        val cur = options.indexOfFirst { it.selected }.let { if (it >= 0) it else 0 }
        val next = options[(cur + delta + options.size) % options.size]
        failedAudioSigs.remove(next.signature)
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(next.group, next.index))
            .build()
        uiState.tuned?.let { ch ->
            prefs.edit().putString("ch_audio_${channelPrefKey(ch.id)}", next.signature).apply()
        }
        uiState = uiState.copy(
            audioOptions = options.map { it.copy(selected = it.group == next.group && it.index == next.index) },
        )
    }

    override fun cycleSubtitle(delta: Int) {
        val p = player ?: return
        val options = collectSubtitleOptions(p)
        if (options.size <= 1) {
            showNotice("当前频道无可用字幕")
            return
        }
        val cur = options.indexOfFirst { it.selected }.let { if (it >= 0) it else 0 }
        val next = options[(cur + delta + options.size) % options.size]
        val builder = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (next.group == null) {
            subtitlesEnabled = false
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            subtitlesEnabled = true
            builder
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .addOverride(TrackSelectionOverride(next.group, next.index))
        }
        prefs.edit().apply {
            putBoolean("subtitles_enabled", subtitlesEnabled)
            uiState.tuned?.let { ch ->
                putString("ch_sub_${channelPrefKey(ch.id)}", next.signature)
            }
            apply()
        }
        p.trackSelectionParameters = builder.build()
        uiState = uiState.copy(
            subtitleOptions = options.map { it.copy(selected = it.group == next.group && it.index == next.index) },
        )
        if (uiState.osd != OsdMode.MENU) {
            showNotice("字幕：${next.label}")
        }
    }

    override fun cycleDeinterlace(delta: Int) {
        val size = TvUiState.DEINTERLACE_LABELS.size
        val next = (uiState.deinterlaceMode + delta + size) % size
        prefs.edit().putInt("deinterlace", next).apply()
        uiState = uiState.copy(deinterlaceMode = next)
        if (uiState.connected && (uiState.tuned != null || uiState.playingRecording != null) && resumed) {
            startStream()
        }
        showNotice("反交错：${TvUiState.DEINTERLACE_LABELS[next]}")
    }

    override fun cycleHdrMode(delta: Int) {
        val size = TvUiState.HDR_LABELS.size
        val next = (uiState.hdrMode + delta + size) % size
        prefs.edit().putInt("hdr_mode", next).apply()
        uiState = uiState.copy(hdrMode = next)
        if (uiState.connected && (uiState.tuned != null || uiState.playingRecording != null) && resumed) {
            startStream()
        }
        showNotice("HDR 输出：${TvUiState.HDR_LABELS[next]}")
    }

    override fun cycleHlgFixMode(delta: Int) {
        val size = TvUiState.HLG_FIX_LABELS.size
        val next = (uiState.hlgFixMode + delta + size) % size
        val activeRec = uiState.playingRecording
        val activeCh = uiState.tuned
        val targetChannelId = when {
            activeRec != null -> activeRec.channelId.orEmpty().takeIf { it.isNotEmpty() }
            activeCh != null -> activeCh.id
            else -> null
        }
        val targetChannelName = when {
            activeRec != null -> activeRec.channelName.orEmpty().ifEmpty { activeRec.title }
            activeCh != null -> activeCh.name
            else -> null
        }
        val perChannel = targetChannelId != null
        if (targetChannelId != null) {
            prefs.edit().putInt("ch_hlgfix_${channelPrefKey(targetChannelId)}", next).apply()
        } else {
            prefs.edit().putInt("hlg_fix_mode", next).apply()
        }
        videoEnhanceFailed = false
        uiState = uiState.copy(
            hlgFixMode = next,
            hlgFixPerChannel = perChannel,
        )
        if (uiState.connected && (activeCh != null || activeRec != null) && resumed) {
            startStream()
        }
        val label = TvUiState.HLG_FIX_LABELS[next]
        showNotice(
            if (targetChannelName != null) "HLG 识别：$label（已记住 $targetChannelName）"
            else "HLG 识别：$label",
        )
    }

    override fun cycleSharpenMode(delta: Int) {
        val size = TvUiState.SHARPEN_LABELS.size
        val next = (uiState.sharpenMode + delta + size) % size
        prefs.edit().putInt("sharpen_mode", next).apply()
        videoEnhanceFailed = false
        uiState = uiState.copy(sharpenMode = next)
        if (uiState.connected && (uiState.tuned != null || uiState.playingRecording != null) && resumed) {
            startStream()
        }
        showNotice("GPU 锐化：${TvUiState.SHARPEN_LABELS[next]}")
    }

    override fun cycleVideoDecoderMode(delta: Int) {
        val size = TvUiState.VIDEO_DECODER_LABELS.size
        val next = (uiState.videoDecoderMode + delta + size) % size
        val activeRec = uiState.playingRecording
        val activeCh = uiState.tuned
        val targetChannelId = when {
            activeRec != null -> activeRec.channelId.orEmpty().takeIf { it.isNotEmpty() }
            activeCh != null -> activeCh.id
            else -> null
        }
        val targetChannelName = when {
            activeRec != null -> activeRec.channelName.orEmpty().ifEmpty { activeRec.title }
            activeCh != null -> activeCh.name
            else -> null
        }
        val perChannel = targetChannelId != null
        if (targetChannelId != null) {
            prefs.edit().putInt("ch_vdec_${channelPrefKey(targetChannelId)}", next).apply()
        } else {
            prefs.edit().putInt("video_decoder_mode", next).apply()
        }
        uiState = uiState.copy(
            videoDecoderMode = next,
            videoDecoderPerChannel = perChannel,
            streamMeta = "",
        )
        if (uiState.connected && (activeCh != null || activeRec != null) && resumed) {
            startStream()
        }
        val label = TvUiState.VIDEO_DECODER_LABELS[next]
        showNotice(
            if (targetChannelName != null) "$targetChannelName · 视频解码：$label（已记住本台）"
            else "视频解码：$label",
        )
    }

    override fun cycleAudioDecoderMode(delta: Int) {
        val size = TvUiState.AUDIO_DECODER_LABELS.size
        val next = (uiState.audioDecoderMode + delta + size) % size
        val activeRec = uiState.playingRecording
        val activeCh = uiState.tuned
        val targetChannelId = when {
            activeRec != null -> activeRec.channelId.orEmpty().takeIf { it.isNotEmpty() }
            activeCh != null -> activeCh.id
            else -> null
        }
        val targetChannelName = when {
            activeRec != null -> activeRec.channelName.orEmpty().ifEmpty { activeRec.title }
            activeCh != null -> activeCh.name
            else -> null
        }
        val perChannel = targetChannelId != null
        if (targetChannelId != null) {
            prefs.edit().putInt("ch_adec_${channelPrefKey(targetChannelId)}", next).apply()
        } else {
            prefs.edit().putInt("audio_decoder_mode", next).apply()
        }
        failedAudioSigs.clear()
        uiState = uiState.copy(
            audioDecoderMode = next,
            audioDecoderPerChannel = perChannel,
        )
        if (uiState.connected && (activeCh != null || activeRec != null) && resumed) {
            startStream()
        }
        val label = TvUiState.AUDIO_DECODER_LABELS[next]
        showNotice(
            if (targetChannelName != null) "$targetChannelName · 音频解码：$label（已记住本台）"
            else "音频解码：$label",
        )
    }

    override fun cycleRecordMode(delta: Int) {
        if (!uiState.hasTvheadend) {
            showNotice("当前为 M3U 直播源，默认使用本地存储录制")
            return
        }
        val size = TvUiState.RECORD_MODE_LABELS.size
        val next = (uiState.recordMode + delta + size) % size
        prefs.edit().putInt("record_mode", next).apply()
        uiState = uiState.copy(recordMode = next)
        showNotice("录制方式：${TvUiState.RECORD_MODE_LABELS[next]}")
    }

    override fun toggleLiveRecording() {
        if (localRecorder.isRecording()) {
            stopLocalRecordingInternal("已停止本地录制")
            return
        }
        val ch = uiState.tuned
        if (ch == null) {
            showNotice("请先播放一个频道后再录制")
            return
        }
        val curProg = uiState.currentProgram(ch.id)
        val effectiveMode = uiState.effectiveRecordMode()
        if (effectiveMode == TvUiState.RECORD_MODE_REMOTE && !ch.isExternal()) {
            val activeServer = server
            if (activeServer != null && curProg != null && uiState.canDvrRecord(curProg)) {
                worker.execute {
                    try {
                        activeServer.createDvrByEvent(curProg.id)
                        uiHandler.post {
                            if (isDestroyed) return@post
                            showNotice("已提交 Tvheadend 远端录制：${curProg.title}")
                            refreshRecordings()
                        }
                    } catch (e: Exception) {
                        uiHandler.post {
                            if (!isDestroyed) showNotice(e.message ?: "远端录制失败")
                        }
                    }
                }
                return
            }
            // Fallback to local recording if current channel has no TVH EPG event
            startLocalRecordingFor(ch, curProg?.title ?: ch.name)
            return
        }
        startLocalRecordingFor(ch, curProg?.title ?: ch.name)
    }

    private fun startLocalRecordingFor(channel: Tvheadend.Channel, title: String) {
        val routeIdx = uiState.activeRouteIndex.coerceIn(0, (channel.routes.size - 1).coerceAtLeast(0))
        val activeRoute = channel.routes.getOrNull(routeIdx)
        val activeServer = server
        worker.execute {
            try {
                val stream: Tvheadend.Stream = when {
                    activeRoute != null && activeRoute.isExternal() ->
                        Tvheadend.Stream(java.net.URI.create(activeRoute.streamUrl))
                    activeRoute == null && channel.isExternal() ->
                        Tvheadend.Stream(java.net.URI.create(channel.streamUrl))
                    activeServer != null -> activeServer.stream(channel)
                    else -> throw IllegalStateException("未找到可用的录制流地址")
                }
                val started = localRecorder.startRecording(
                    channelId = channel.id,
                    channelName = channel.name,
                    title = title.ifBlank { channel.name },
                    streamUrl = stream.url,
                    headers = stream.headers,
                    onChanged = {
                        uiHandler.post {
                            if (isDestroyed) return@post
                            if (!localRecorder.isRecording() && uiState.localRecordingChannelId == channel.id) {
                                uiState = uiState.copy(
                                    localRecordingChannelId = null,
                                    localRecordingChannelName = null,
                                    localRecordingStartedSec = 0L,
                                )
                            }
                            refreshRecordings()
                        }
                    },
                    onError = { err ->
                        uiHandler.post {
                            if (isDestroyed) return@post
                            if (uiState.localRecordingChannelId == channel.id) {
                                uiState = uiState.copy(
                                    localRecordingChannelId = null,
                                    localRecordingChannelName = null,
                                    localRecordingStartedSec = 0L,
                                )
                            }
                            showNotice("本地录制已中断：$err")
                            refreshRecordings()
                        }
                    },
                )
                uiHandler.post {
                    if (isDestroyed) return@post
                    uiState = uiState.copy(
                        localRecordingChannelId = started.channelId,
                        localRecordingChannelName = started.channelName,
                        localRecordingStartedSec = started.startSec,
                        clockEpochSec = epochSec(),
                    )
                    showNotice("开始本地录制：${started.title}")
                    refreshRecordings()
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (!isDestroyed) showNotice(e.message ?: "启动本地录制失败")
                }
            }
        }
    }

    private fun stopLocalRecordingInternal(notice: String) {
        worker.execute {
            localRecorder.stopRecording()
            uiHandler.post {
                if (isDestroyed) return@post
                uiState = uiState.copy(
                    localRecordingChannelId = null,
                    localRecordingChannelName = null,
                    localRecordingStartedSec = 0L,
                )
                showNotice(notice)
                refreshRecordings()
            }
        }
    }

    override fun cycleZapDirection(delta: Int) {
        val size = TvUiState.ZAP_DIRECTION_LABELS.size
        val next = (uiState.zapDirection + delta + size) % size
        prefs.edit().putInt("zap_direction", next).apply()
        uiState = uiState.copy(zapDirection = next)
        showNotice("上下键换台：${TvUiState.ZAP_DIRECTION_LABELS[next]}")
    }

    override fun toggleBackRecall() {
        val next = !uiState.backRecallEnabled
        prefs.edit().putBoolean("back_recall_enabled", next).apply()
        uiState = uiState.copy(backRecallEnabled = next)
        showNotice(if (next) "返回键切回上一台：已开启" else "返回键切回上一台：已关闭")
    }

    override fun cycleDigitTimeout(delta: Int) {
        val opts = TvUiState.DIGIT_TIMEOUT_OPTIONS
        val curIdx = opts.indexOf(uiState.digitTimeoutMs).let { if (it < 0) 1 else it }
        val next = opts[(curIdx + delta + opts.size) % opts.size]
        prefs.edit().putInt("digit_timeout_ms", next).apply()
        uiState = uiState.copy(digitTimeoutMs = next)
        showNotice("数字选台等待：${TvUiState.digitTimeoutLabel(next)}（按确认可立即跳转）")
    }

    override fun cycleReminderLead(delta: Int) {
        val opts = TvUiState.REMINDER_LEAD_OPTIONS
        val curIdx = opts.indexOf(uiState.reminderLeadMin).let { if (it < 0) 1 else it }
        val next = opts[(curIdx + delta + opts.size) % opts.size]
        prefs.edit().putInt("reminder_lead_min", next).apply()
        uiState = uiState.copy(reminderLeadMin = next)
        showNotice("预约提前提醒：${TvUiState.reminderLeadLabel(next)}")
    }

    override fun toggleShowLogos() {
        val next = !uiState.showLogos
        prefs.edit().putBoolean("show_logos", next).apply()
        uiState = uiState.copy(showLogos = next)
        showNotice(if (next) "频道台标：已开启" else "频道台标：已关闭")
    }

    override fun toggleWebRemote() {
        val next = !uiState.webRemoteEnabled
        prefs.edit().putBoolean("web_remote_enabled", next).apply()
        uiState = uiState.copy(webRemoteEnabled = next)
        if (next) {
            startWebRemoteServer(notifyOnStart = true)
        } else {
            stopWebRemoteServer()
            showNotice("网页遥控已关闭")
        }
    }

    override fun cycleRoute(delta: Int) {
        val ch = uiState.tuned ?: return
        if (uiState.playingRecording != null) return
        val total = ch.routes.size
        if (total <= 1) {
            showNotice("当前频道仅有一条线路")
            return
        }
        val cur = uiState.activeRouteIndex.coerceIn(0, total - 1)
        val next = (cur + delta + total) % total
        triedRoutesForTune.clear()
        failedAudioSigs.clear()
        val route = ch.routes[next]
        saveChannelRoutePref(ch, route)
        uiState = uiState.copy(
            activeRouteIndex = next,
            streamMeta = "",
            audioOptions = emptyList(),
            subtitleOptions = emptyList(),
        )
        startStream(resetRetries = true)
        val label = route.sourceName.ifBlank { "线路 ${next + 1}" }
        showNotice("已切换：线路 ${next + 1}/$total · $label")
    }

    override fun cycleM3uGroupMode(delta: Int) {
        val size = TvUiState.M3U_GROUP_LABELS.size
        val next = (uiState.m3uGroupMode + delta + size) % size
        prefs.edit().putInt("m3u_group_mode", next).apply()
        uiState = uiState.copy(m3uGroupMode = next)
        reassembleChannelsInPlace()
        showNotice("频道分组：${TvUiState.M3U_GROUP_LABELS[next]}")
    }

    override fun toggleMergeDuplicateChannels() {
        val next = !uiState.mergeDuplicateChannels
        prefs.edit().putBoolean("merge_duplicate_channels", next).apply()
        uiState = uiState.copy(mergeDuplicateChannels = next)
        reassembleChannelsInPlace()
        showNotice(if (next) "同名频道：已合并为多线路" else "同名频道：按来源独立显示")
    }

    override fun toggleM3uSourceEnabled(sourceId: String) {
        val current = uiState.m3uSources
        val idx = current.indexOfFirst { it.id == sourceId }
        if (idx < 0) return
        val target = current[idx]
        val nextList = current.toMutableList()
        nextList[idx] = target.copy(enabled = !target.enabled)
        applyUpdatedM3uSources(nextList, notice = "${target.displayName()}：${if (!target.enabled) "已启用" else "已停用"}")
    }

    private fun applyUpdatedM3uSources(nextSources: List<M3uSource>, notice: String? = null) {
        M3uSourceStore.save(prefs, nextSources)
        val firstUrl = nextSources.firstOrNull { it.isUrl && it.enabled }?.url
            ?: nextSources.firstOrNull { it.isUrl }?.url.orEmpty()
        val firstFile = nextSources.firstOrNull { it.isFile && it.enabled }?.fileName
            ?: nextSources.firstOrNull { it.isFile }?.fileName.orEmpty()
        uiState = uiState.copy(
            m3uSources = nextSources,
            savedM3uUrl = firstUrl,
            uploadedM3uName = firstFile,
        )
        val candidate = if (uiState.savedAddress.isNotEmpty()) {
            runCatching {
                Tvheadend.Config(uiState.savedAddress, uiState.savedUser, uiState.savedPassword, uiState.savedProfile)
            }.getOrNull()
        } else config
        if (candidate != null || nextSources.any { it.enabled }) {
            connect(candidate, nextSources, uiState.savedXmltvUrl)
            if (notice != null) showNotice(notice)
        } else {
            rawLoadedChannels = emptyList()
            releasePlayer()
            uiState = uiState.copy(
                connected = false,
                channels = emptyList(),
                tuned = null,
                activeRouteIndex = 0,
                guide = emptyMap(),
                osd = OsdMode.CONNECT,
            )
            startLanConfigServer()
            showNotice(notice ?: "所有直播源均已停用")
        }
    }

    private fun reassembleChannelsInPlace() {
        val raw = rawLoadedChannels
        if (raw.isEmpty() || !uiState.connected) return
        val assembled = ExternalSources.assembleChannels(
            rawChannels = raw,
            groupMode = uiState.m3uGroupMode,
            mergeDuplicates = uiState.mergeDuplicateChannels,
            maxTotal = MAX_TOTAL_CHANNELS,
        )
        val cur = uiState.tuned
        val curRoute = uiState.activeRouteOf(cur)
        val matched = cur?.let { prev ->
            assembled.firstOrNull { it.id == prev.id }
                ?: assembled.firstOrNull { ch ->
                    curRoute != null && ch.routes.any { r ->
                        if (curRoute.isExternal()) r.streamUrl == curRoute.streamUrl else !r.isExternal() && r.rawChannelId == curRoute.rawChannelId
                    }
                }
                ?: assembled.firstOrNull { ExternalSources.normalizeChannelMergeKey(it.name) == ExternalSources.normalizeChannelMergeKey(prev.name) }
        } ?: assembled.firstOrNull()
        val matchedRouteIdx = if (matched != null && curRoute != null) {
            matched.routes.indexOfFirst { r ->
                if (curRoute.isExternal()) r.streamUrl == curRoute.streamUrl else !r.isExternal() && r.rawChannelId == curRoute.rawChannelId
            }.let { if (it >= 0) it else loadChannelRouteIndex(matched) }
        } else {
            matched?.let { loadChannelRouteIndex(it) } ?: 0
        }
        val validFilter = if (uiState.filter == TvUiState.FILTER_ALL || uiState.filter == TvUiState.FILTER_FAV) {
            uiState.filter
        } else {
            val cats = assembled.flatMap { it.tags }.toSet()
            val curTag = uiState.filter.removePrefix("tag:")
            if (curTag in cats) uiState.filter else TvUiState.FILTER_ALL
        }
        val matchedVDec = matched?.let { loadChannelVideoDecoder(it.id) } ?: globalVideoDecoderMode()
        val matchedADec = matched?.let { loadChannelAudioDecoder(it.id) } ?: globalAudioDecoderMode()
        val matchedVOverride = matched != null && hasChannelVideoDecoder(matched.id)
        val matchedAOverride = matched != null && hasChannelAudioDecoder(matched.id)
        uiState = uiState.copy(
            channels = assembled,
            tuned = matched,
            activeRouteIndex = matchedRouteIdx,
            videoDecoderMode = matchedVDec,
            audioDecoderMode = matchedADec,
            videoDecoderPerChannel = matchedVOverride,
            audioDecoderPerChannel = matchedAOverride,
            filter = validFilter,
            epgChannelId = matched?.id ?: uiState.epgChannelId,
        )
        if (uiState.savedXmltvUrl.isNotEmpty() || server != null) {
            loadGuide()
        }
    }

    override fun resyncServer() {
        val cfg = config
        val sources = uiState.m3uSources
        val xmltv = uiState.savedXmltvUrl
        if (cfg != null || sources.any { it.enabled }) {
            setOsd(OsdMode.NONE)
            connect(cfg, sources, xmltv)
        } else {
            setOsd(OsdMode.CONNECT)
        }
    }

    override fun retryPlayback() {
        startStream(resetRetries = true)
    }

    override fun exitApp() {
        finish()
    }

    override fun submitConnection(
        address: String,
        user: String,
        password: String,
        profile: String,
        m3uUrl: String,
        xmltvUrl: String,
    ) {
        val trimmedAddr = address.trim()
        val trimmedM3u = m3uUrl.trim()
        val trimmedXmltv = xmltvUrl.trim()
        val currentSources = uiState.m3uSources
        val updatedSources = ArrayList(currentSources)
        if (trimmedM3u.isNotEmpty()) {
            try {
                val lines = trimmedM3u.split('\n', '\r')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                for (rawLine in lines) {
                    val norm = ExternalSources.normalizeUrl(rawLine)
                    val existingIdx = updatedSources.indexOfFirst { it.isUrl && it.url == norm }
                    if (existingIdx >= 0) {
                        val existing = updatedSources[existingIdx]
                        if (!existing.enabled) {
                            updatedSources[existingIdx] = existing.copy(enabled = true)
                        }
                    } else if (lines.size == 1 && updatedSources.count { it.isUrl } == 1 && currentSources.none { it.isUrl && it.url == norm }) {
                        // Single-URL edit from TV Connect form replaces that single URL source
                        val idx = updatedSources.indexOfFirst { it.isUrl }
                        val prev = updatedSources[idx]
                        updatedSources[idx] = prev.copy(
                            url = norm,
                            name = M3uSource.defaultNameFromUrl(norm),
                            enabled = true,
                        )
                    } else {
                        updatedSources.add(
                            M3uSource(
                                id = M3uSource.newId(),
                                name = M3uSource.defaultNameFromUrl(norm),
                                type = M3uSource.TYPE_URL,
                                url = norm,
                                enabled = true,
                            ),
                        )
                    }
                }
            } catch (ex: IllegalArgumentException) {
                uiState = uiState.copy(connectError = ex.message)
                return
            }
        } else if (updatedSources.count { it.isUrl } == 1 && uiState.savedM3uUrl.isNotEmpty()) {
            // User explicitly cleared the single URL field
            updatedSources.removeAll { it.isUrl }
        }

        if (trimmedAddr.isEmpty() && updatedSources.none { it.enabled }) {
            uiState = uiState.copy(connectError = "请填写 Tvheadend / M3U 地址，或在网页端上传本地 M3U 文件")
            return
        }
        try {
            val candidate = if (trimmedAddr.isNotEmpty()) {
                Tvheadend.Config(trimmedAddr, user, password, profile)
            } else null
            val normXmltv = if (trimmedXmltv.isNotEmpty()) ExternalSources.normalizeUrl(trimmedXmltv) else ""
            M3uSourceStore.save(prefs, updatedSources)
            connect(candidate, updatedSources, normXmltv)
        } catch (ex: IllegalArgumentException) {
            uiState = uiState.copy(connectError = ex.message)
        }
    }

    override fun cancelConnection() {
        if (uiState.connected) setOsd(OsdMode.NONE)
        else finish()
    }

    override fun checkForUpdate(manual: Boolean) {
        if (manual && (uiState.downloadingUpdate || uiState.availableUpdate != null)) {
            openUpdateDialog()
            return
        }
        if (uiState.checkingUpdate) return
        val req = ++updateRequest
        val currentVer = uiState.appVersion
        uiState = uiState.copy(checkingUpdate = true, updateError = null)
        if (manual && uiState.osd != OsdMode.MENU) showNotice("正在检查更新…")
        worker.execute {
            try {
                val release = AppUpdater.checkLatest(currentVer)
                uiHandler.post {
                    if (req != updateRequest || isDestroyed) return@post
                    if (release == null) {
                        uiState = uiState.copy(checkingUpdate = false, availableUpdate = null)
                        if (manual) showNotice("当前已是最新版本 v$currentVer")
                        return@post
                    }
                    val shouldAutoNotify = !uiState.updateAutoCheckDisabled
                        && release.versionName != uiState.skippedUpdateVersion
                    uiState = uiState.copy(
                        checkingUpdate = false,
                        availableUpdate = release,
                        showUpdateToast = if (manual) false else shouldAutoNotify,
                        updateError = null,
                    )
                    if (manual) {
                        setOsd(OsdMode.UPDATE)
                    } else if (shouldAutoNotify) {
                        uiHandler.removeCallbacks(hideUpdateToastTask)
                        uiHandler.postDelayed(hideUpdateToastTask, UPDATE_TOAST_TIMEOUT_MS)
                    }
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (req != updateRequest || isDestroyed) return@post
                    uiState = uiState.copy(checkingUpdate = false)
                    if (manual) showNotice(e.message ?: "检查更新失败")
                }
            }
        }
    }

    override fun openUpdateDialog() {
        uiHandler.removeCallbacks(hideUpdateToastTask)
        uiState = uiState.copy(showUpdateToast = false, updateError = null)
        if (uiState.availableUpdate != null) {
            setOsd(OsdMode.UPDATE)
        } else {
            checkForUpdate(manual = true)
        }
    }

    override fun startUpdateDownload() {
        val release = uiState.availableUpdate ?: return
        if (uiState.downloadingUpdate) return
        // Re-enable auto checks if user manually decides to update
        if (uiState.updateAutoCheckDisabled) {
            prefs.edit().putBoolean("update_auto_disabled", false).apply()
        }
        val cached = pendingUpdateApk
        if (cached != null && cached.exists()) {
            val started = runCatching { AppUpdater.installApk(this, cached) }.getOrDefault(false)
            if (!started) {
                showNotice("请先允许 TvH-TV 安装未知应用，授权后返回将自动继续安装")
            }
            return
        }
        uiState = uiState.copy(
            downloadingUpdate = true,
            updateProgress = -1,
            updateStatusText = "正在连接加速节点…",
            updateError = null,
            updateAutoCheckDisabled = false,
        )
        worker.execute {
            try {
                val apkFile = AppUpdater.downloadApk(this, release) { prog ->
                    uiHandler.post {
                        if (!isDestroyed && uiState.downloadingUpdate) {
                            uiState = uiState.copy(
                                updateProgress = prog.percent,
                                updateStatusText = prog.statusText,
                            )
                        }
                    }
                }
                uiHandler.post {
                    if (isDestroyed) return@post
                    uiState = uiState.copy(
                        downloadingUpdate = false,
                        updateProgress = 100,
                        updateStatusText = "",
                    )
                    pendingUpdateApk = apkFile
                    val started = runCatching { AppUpdater.installApk(this, apkFile) }.getOrElse { ex ->
                        uiState = uiState.copy(
                            osd = OsdMode.UPDATE,
                            updateError = ex.message ?: "拉起系统安装器失败",
                        )
                        return@post
                    }
                    if (started) {
                        pendingUpdateApk = null
                        if (uiState.osd == OsdMode.UPDATE) setOsd(OsdMode.NONE)
                    } else {
                        showNotice("请在系统设置中允许 TvH-TV 安装应用，返回后自动安装")
                    }
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (!isDestroyed) {
                        val errMsg = e.message ?: "下载安装包失败，请检查网络连接"
                        uiState = uiState.copy(
                            downloadingUpdate = false,
                            updateProgress = -1,
                            updateStatusText = "",
                            updateError = errMsg,
                        )
                        if (uiState.osd == OsdMode.NONE || uiState.osd == OsdMode.INFOBAR) {
                            setOsd(OsdMode.UPDATE)
                        } else if (uiState.osd != OsdMode.UPDATE) {
                            showNotice("更新下载失败：$errMsg")
                        }
                    }
                }
            }
        }
    }

    override fun ignoreUpdateOnce() {
        uiHandler.removeCallbacks(hideUpdateToastTask)
        uiState = uiState.copy(showUpdateToast = false)
        if (uiState.osd == OsdMode.UPDATE) setOsd(OsdMode.NONE)
    }

    override fun skipUpdateVersion() {
        val ver = uiState.availableUpdate?.versionName.orEmpty()
        uiHandler.removeCallbacks(hideUpdateToastTask)
        if (ver.isNotEmpty()) {
            prefs.edit().putString("update_skipped_version", ver).apply()
        }
        uiState = uiState.copy(
            skippedUpdateVersion = ver,
            showUpdateToast = false,
        )
        if (uiState.osd == OsdMode.UPDATE) setOsd(OsdMode.NONE)
        showNotice("已跳过 v$ver，后续新版本再提醒")
    }

    override fun disableUpdateForever() {
        uiHandler.removeCallbacks(hideUpdateToastTask)
        prefs.edit().putBoolean("update_auto_disabled", true).apply()
        uiState = uiState.copy(
            updateAutoCheckDisabled = true,
            showUpdateToast = false,
        )
        if (uiState.osd == OsdMode.UPDATE) setOsd(OsdMode.NONE)
        showNotice("已永久关闭自动更新提醒（仍可在菜单手动检查）")
    }

    private val m3uWebController = object : M3uWebController {
        private fun <T> runOnUiSync(fallback: T, block: () -> T): T {
            if (Looper.myLooper() == Looper.getMainLooper()) return block()
            val latch = java.util.concurrent.CountDownLatch(1)
            var result: T = fallback
            uiHandler.post {
                try {
                    if (!isDestroyed) result = block()
                } finally {
                    latch.countDown()
                }
            }
            latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
            return result
        }

        private fun snapshotNow(): M3uWebSnapshot {
            val st = uiState
            return M3uWebSnapshot(
                sources = st.m3uSources,
                groupMode = st.m3uGroupMode,
                mergeDuplicates = st.mergeDuplicateChannels,
            )
        }

        override fun getSnapshot(): M3uWebSnapshot = runOnUiSync(
            M3uWebSnapshot(emptyList(), TvUiState.M3U_GROUP_MERGE, true),
        ) { snapshotNow() }

        override fun addUrls(name: String, rawUrls: String): M3uActionResult {
            val lines = rawUrls.split('\n', '\r')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) {
                return M3uActionResult(ok = false, error = "请输入至少一个有效的 M3U 链接")
            }
            val normalized = ArrayList<String>(lines.size)
            for (line in lines) {
                try {
                    normalized.add(ExternalSources.normalizeUrl(line))
                } catch (e: IllegalArgumentException) {
                    return M3uActionResult(ok = false, error = "链接格式无效：$line")
                }
            }
            return runOnUiSync(M3uActionResult(ok = false, error = "电视端未响应")) {
                val cur = ArrayList(uiState.m3uSources)
                var added = 0
                for ((idx, url) in normalized.withIndex()) {
                    val existingIdx = cur.indexOfFirst { it.isUrl && it.url == url }
                    val customLabel = if (name.isNotEmpty()) {
                        if (normalized.size == 1) name else "$name ${idx + 1}"
                    } else {
                        M3uSource.defaultNameFromUrl(url)
                    }
                    if (existingIdx >= 0) {
                        val old = cur[existingIdx]
                        cur[existingIdx] = old.copy(
                            name = if (name.isNotEmpty()) customLabel else old.name,
                            enabled = true,
                        )
                    } else {
                        cur.add(
                            M3uSource(
                                id = M3uSource.newId(),
                                name = customLabel.take(24),
                                type = M3uSource.TYPE_URL,
                                url = url,
                                enabled = true,
                            ),
                        )
                        added++
                    }
                }
                applyUpdatedM3uSources(
                    cur,
                    notice = if (added > 0) "已添加 $added 个 M3U 源" else "已更新 M3U 源",
                )
                M3uActionResult(ok = true, addedCount = if (added > 0) added else normalized.size, snapshot = snapshotNow())
            }
        }

        override fun toggleSource(id: String): M3uActionResult = runOnUiSync(
            M3uActionResult(ok = false, error = "电视端未响应"),
        ) {
            val idx = uiState.m3uSources.indexOfFirst { it.id == id }
            if (idx < 0) return@runOnUiSync M3uActionResult(ok = false, error = "未找到该直播源", snapshot = snapshotNow())
            toggleM3uSourceEnabled(id)
            M3uActionResult(ok = true, snapshot = snapshotNow())
        }

        override fun moveSource(id: String, delta: Int): M3uActionResult = runOnUiSync(
            M3uActionResult(ok = false, error = "电视端未响应"),
        ) {
            val cur = uiState.m3uSources.toMutableList()
            val idx = cur.indexOfFirst { it.id == id }
            val targetIdx = idx + delta
            if (idx < 0 || targetIdx !in cur.indices || delta == 0) {
                return@runOnUiSync M3uActionResult(ok = true, snapshot = snapshotNow())
            }
            val item = cur.removeAt(idx)
            cur.add(targetIdx, item)
            applyUpdatedM3uSources(cur, notice = "已调整「${item.displayName()}」线路优先级")
            M3uActionResult(ok = true, snapshot = snapshotNow())
        }

        override fun deleteSource(id: String): M3uActionResult = runOnUiSync(
            M3uActionResult(ok = false, error = "电视端未响应"),
        ) {
            val cur = uiState.m3uSources
            val target = cur.firstOrNull { it.id == id }
                ?: return@runOnUiSync M3uActionResult(ok = false, error = "未找到该直播源", snapshot = snapshotNow())
            if (target.isFile) {
                M3uSourceStore.deleteSourceFile(filesDir, target.id)
            }
            val next = cur.filterNot { it.id == id }
            applyUpdatedM3uSources(next, notice = "已删除直播源：${target.displayName()}")
            M3uActionResult(ok = true, snapshot = snapshotNow())
        }

        override fun updateSettings(groupMode: Int?, mergeDuplicates: Boolean?): M3uActionResult = runOnUiSync(
            M3uActionResult(ok = false, error = "电视端未响应"),
        ) {
            var changed = false
            val editor = prefs.edit()
            var nextGroup = uiState.m3uGroupMode
            var nextMerge = uiState.mergeDuplicateChannels
            if (groupMode != null) {
                val clamped = groupMode.coerceIn(0, TvUiState.M3U_GROUP_LABELS.lastIndex)
                if (clamped != nextGroup) {
                    nextGroup = clamped
                    editor.putInt("m3u_group_mode", clamped)
                    changed = true
                }
            }
            if (mergeDuplicates != null && mergeDuplicates != nextMerge) {
                nextMerge = mergeDuplicates
                editor.putBoolean("merge_duplicate_channels", mergeDuplicates)
                changed = true
            }
            if (changed) {
                editor.apply()
                uiState = uiState.copy(
                    m3uGroupMode = nextGroup,
                    mergeDuplicateChannels = nextMerge,
                )
                reassembleChannelsInPlace()
                showNotice("已更新分组与同名频道策略")
            }
            M3uActionResult(ok = true, snapshot = snapshotNow())
        }

        override fun uploadFile(customName: String, filename: String, bytes: ByteArray): M3uUploadResult =
            handleUploadedM3u(customName, filename, bytes)
    }

    private fun applyServerAndXmltv(
        address: String,
        user: String,
        password: String,
        profile: String,
        xmltvUrl: String,
    ) {
        val trimmedAddr = address.trim()
        val trimmedXmltv = xmltvUrl.trim()
        val sources = uiState.m3uSources
        if (trimmedAddr.isEmpty() && sources.none { it.enabled }) {
            uiState = uiState.copy(connectError = "请填写 Tvheadend 地址，或先在下方添加并启用至少一个 M3U 源")
            return
        }
        try {
            val candidate = if (trimmedAddr.isNotEmpty()) {
                Tvheadend.Config(trimmedAddr, user, password, profile)
            } else null
            val normXmltv = if (trimmedXmltv.isNotEmpty()) ExternalSources.normalizeUrl(trimmedXmltv) else ""
            connect(candidate, sources, normXmltv)
        } catch (ex: IllegalArgumentException) {
            uiState = uiState.copy(connectError = ex.message)
        }
    }

    private fun startLanConfigServer() {
        if (lanConfigServer == null) {
            lanConfigServer = LanConfigServer(
                currentConfigProvider = {
                    val st = uiState
                    LanConfigServer.ConfigSnapshot(
                        address = st.savedAddress,
                        user = st.savedUser,
                        password = st.savedPassword,
                        profile = st.savedProfile,
                        xmltvUrl = st.savedXmltvUrl,
                        webRemoteUrl = if (st.webRemoteEnabled) st.webRemoteUrl else null,
                    )
                },
                onApplyConfig = { snap ->
                    uiHandler.post {
                        if (!isDestroyed) {
                            applyServerAndXmltv(
                                address = snap.address,
                                user = snap.user,
                                password = snap.password,
                                profile = snap.profile,
                                xmltvUrl = snap.xmltvUrl,
                            )
                        }
                    }
                },
                m3uController = m3uWebController,
            )
        }
        val srv = lanConfigServer ?: return
        worker.execute {
            val url = srv.start()
            uiHandler.post {
                if (!isDestroyed && uiState.osd == OsdMode.CONNECT) {
                    uiState = uiState.copy(lanConfigUrl = url)
                }
            }
        }
    }

    private fun stopLanConfigServer() {
        lanConfigServer?.stop()
        if (uiState.lanConfigUrl != null) {
            uiState = uiState.copy(lanConfigUrl = null)
        }
    }

    private fun startWebRemoteServer(notifyOnStart: Boolean = false) {
        if (webRemoteServer == null) {
            webRemoteServer = WebRemoteServer(
                statusProvider = {
                    val st = uiState
                    val ch = st.tuned
                    val curProg = ch?.let { st.currentProgram(it.id) }
                    WebRemoteServer.RemoteStatusSnapshot(
                        channelId = ch?.id.orEmpty(),
                        channelNumber = ch?.number.orEmpty(),
                        channelName = ch?.name.orEmpty(),
                        programTitle = curProg?.title.orEmpty(),
                        osdName = st.osd.name,
                        channelCount = st.channels.size,
                        uploadedM3uName = st.uploadedM3uName,
                        appVersion = st.appVersion,
                    )
                },
                channelsProvider = {
                    val st = uiState
                    val tunedId = st.tuned?.id
                    st.channels.map { ch ->
                        WebRemoteServer.RemoteChannelItem(
                            id = ch.id,
                            number = ch.number,
                            name = ch.name,
                            group = ch.tags.firstOrNull().orEmpty(),
                            tuned = ch.id == tunedId,
                            routeCount = ch.routes.size,
                        )
                    }
                },
                onKeyCommand = { key ->
                    uiHandler.post {
                        if (!isDestroyed) handleWebRemoteKey(key)
                    }
                },
                onTuneChannel = { id ->
                    val target = uiState.channels.firstOrNull { it.id == id }
                    if (target != null) {
                        uiHandler.post {
                            if (!isDestroyed) {
                                if (uiState.osd != OsdMode.NONE && uiState.osd != OsdMode.INFOBAR) {
                                    setOsd(OsdMode.NONE)
                                }
                                tune(target)
                            }
                        }
                        true
                    } else false
                },
                m3uController = m3uWebController,
            )
        }
        val srv = webRemoteServer ?: return
        worker.execute {
            val url = srv.start()
            uiHandler.post {
                if (!isDestroyed && uiState.webRemoteEnabled) {
                    uiState = uiState.copy(webRemoteUrl = url)
                    if (notifyOnStart) {
                        showNotice(if (url != null) "网页遥控已开启：$url" else "网页遥控已开启（未检测到局域网 IP）")
                    }
                }
            }
        }
    }

    private fun stopWebRemoteServer() {
        webRemoteServer?.stop()
        if (uiState.webRemoteUrl != null) {
            uiState = uiState.copy(webRemoteUrl = null)
        }
    }

    private fun handleUploadedM3u(customName: String, filename: String, bytes: ByteArray): M3uUploadResult {
        if (bytes.isEmpty()) return M3uUploadResult(ok = false, error = "文件内容为空")
        if (bytes.size > WebRemoteServer.MAX_M3U_UPLOAD_BYTES) {
            return M3uUploadResult(ok = false, error = "文件过大（上限 12 MB）")
        }
        val parsed = try {
            ExternalSources.parseM3uBytes(bytes, startNumber = 1, defaultGroup = "本地 M3U")
        } catch (e: Exception) {
            return M3uUploadResult(ok = false, error = "解析 M3U 失败：${e.message ?: "格式错误"}")
        }
        if (parsed.isEmpty()) {
            return M3uUploadResult(ok = false, error = "未在文件中找到有效的 http/https/rtsp 直播源")
        }
        val safeName = WebRemoteServer.sanitizeFilename(filename)
        val sourceId = M3uSource.newId()
        val sourceName = customName.trim().ifEmpty { M3uSource.defaultNameFromFile(safeName) }.take(24)
        try {
            M3uSourceStore.writeSourceBytes(filesDir, sourceId, bytes)
        } catch (e: Exception) {
            return M3uUploadResult(ok = false, error = "保存文件失败：${e.message ?: "存储异常"}")
        }
        val newSrc = M3uSource(
            id = sourceId,
            name = sourceName,
            type = M3uSource.TYPE_FILE,
            fileName = safeName,
            enabled = true,
        )
        val latch = java.util.concurrent.CountDownLatch(1)
        uiHandler.post {
            try {
                if (!isDestroyed) {
                    val nextSources = uiState.m3uSources + newSrc
                    applyUpdatedM3uSources(nextSources, notice = "已添加本地 M3U：$sourceName")
                }
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        return M3uUploadResult(ok = true, filename = safeName, channelCount = parsed.size)
    }

    private fun dispatchSyntheticKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun handleWebRemoteKey(key: String) {
        if (key.length == 1 && key[0] in '0'..'9') {
            dispatchSyntheticKey(KeyEvent.KEYCODE_0 + (key[0] - '0'))
            return
        }
        when (key) {
            "UP" -> dispatchSyntheticKey(KeyEvent.KEYCODE_DPAD_UP)
            "DOWN" -> dispatchSyntheticKey(KeyEvent.KEYCODE_DPAD_DOWN)
            "LEFT" -> dispatchSyntheticKey(KeyEvent.KEYCODE_DPAD_LEFT)
            "RIGHT" -> dispatchSyntheticKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            "OK" -> dispatchSyntheticKey(KeyEvent.KEYCODE_DPAD_CENTER)
            "BACK" -> handleBack()
            "MENU" -> setOsd(if (uiState.osd == OsdMode.MENU) OsdMode.NONE else OsdMode.MENU)
            "EPG" -> if (uiState.osd == OsdMode.EPG) setOsd(OsdMode.NONE) else openEpg(null)
            "CHANNELS" -> setOsd(if (uiState.osd == OsdMode.CHANNELS) OsdMode.NONE else OsdMode.CHANNELS)
            "INFO" -> setOsd(if (uiState.osd == OsdMode.INFOBAR) OsdMode.NONE else OsdMode.INFOBAR)
            "CONFIG" -> setOsd(if (uiState.osd == OsdMode.CONNECT) OsdMode.NONE else OsdMode.CONNECT)
            "CH_UP" -> stepChannel(1)
            "CH_DOWN" -> stepChannel(-1)
            "FAV" -> uiState.tuned?.let { toggleFavorite(it) }
            "RATIO" -> cycleRatio(1)
            "AUDIO" -> cycleAudio(1)
            "SUB" -> cycleSubtitle(1)
            "REFRESH" -> resyncServer()
            "VOL_UP" -> runCatching {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
            "VOL_DOWN" -> runCatching {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
            "MUTE" -> runCatching {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                } else {
                    legacyMuted = !legacyMuted
                    @Suppress("DEPRECATION")
                    am.setStreamMute(AudioManager.STREAM_MUSIC, legacyMuted)
                    showNotice(if (legacyMuted) "已静音" else "已取消静音")
                }
            }
        }
    }

    override fun showNotice(message: String) {
        showBadge(message, 1800L)
    }

    // =========================================================================
    // Tvheadend Connection, Streaming & EPG
    // =========================================================================

    private fun connect(candidate: Tvheadend.Config?, m3uSources: List<M3uSource>, xmltvUrl: String) {
        hideKeyboard()
        val req = ++connectionRequest
        uiState = uiState.copy(
            connecting = true,
            connectError = null,
            statusMessage = if (uiState.osd != OsdMode.CONNECT) "正在加载频道列表…" else uiState.statusMessage,
            statusRetry = false,
        )

        val source = candidate?.let { Tvheadend(it) }
        val enabledSources = m3uSources.filter { it.enabled }
        worker.execute {
            try {
                val rawCombined = ArrayList<Tvheadend.Channel>(128)
                val seenIds = HashSet<String>()
                val failedSourceNames = ArrayList<String>()
                var lastM3uError: Exception? = null
                if (source != null) {
                    for (ch in source.channels()) {
                        if (seenIds.add(ch.id)) rawCombined.add(ch)
                    }
                }
                for (src in enabledSources) {
                    if (rawCombined.size >= MAX_TOTAL_CHANNELS) break
                    val label = src.displayName()
                    try {
                        val loaded = if (src.isFile) {
                            val f = M3uSourceStore.fileFor(filesDir, src.id)
                            ExternalSources.parseM3uFile(
                                f,
                                startNumber = rawCombined.size + 1,
                                defaultGroup = label,
                                sourceId = src.id,
                                sourceName = label,
                            )
                        } else {
                            ExternalSources.fetchM3uChannels(
                                src.url,
                                startNumber = rawCombined.size + 1,
                                sourceId = src.id,
                                sourceName = label,
                            )
                        }
                        for (ch in loaded) {
                            if (rawCombined.size >= MAX_TOTAL_CHANNELS) break
                            if (seenIds.add(ch.id)) rawCombined.add(ch)
                        }
                    } catch (e: Exception) {
                        lastM3uError = e
                        failedSourceNames.add(label)
                    }
                }
                if (source == null && rawCombined.isEmpty() && lastM3uError != null) {
                    throw lastM3uError
                }
                val activeGroupMode = uiState.m3uGroupMode
                val activeMergeDup = uiState.mergeDuplicateChannels
                val combined = ExternalSources.assembleChannels(
                    rawChannels = rawCombined,
                    groupMode = activeGroupMode,
                    mergeDuplicates = activeMergeDup,
                    maxTotal = MAX_TOTAL_CHANNELS,
                )
                val m3uWarn = if (failedSourceNames.isNotEmpty()) {
                    "部分 M3U 加载失败已跳过：${failedSourceNames.take(2).joinToString("、")}" +
                        if (failedSourceNames.size > 2) " 等 ${failedSourceNames.size} 个" else ""
                } else null
                uiHandler.post {
                    if (req != connectionRequest || isDestroyed) return@post
                    rawLoadedChannels = rawCombined
                    triedRoutesForTune.clear()
                    val firstUrl = m3uSources.firstOrNull { it.isUrl && it.enabled }?.url
                        ?: m3uSources.firstOrNull { it.isUrl }?.url.orEmpty()
                    val firstFileName = m3uSources.firstOrNull { it.isFile && it.enabled }?.fileName
                        ?: m3uSources.firstOrNull { it.isFile }?.fileName.orEmpty()
                    val sameSource = (config?.address ?: "") == (candidate?.address ?: "")
                        && uiState.m3uSources == m3uSources
                    val currentTuned = uiState.tuned
                    val preferredId = if (sameSource && currentTuned != null) {
                        currentTuned.id
                    } else {
                        prefs.getString("channel", "").orEmpty()
                    }

                    releasePlayer()
                    config = candidate
                    server = source
                    ChannelLogoLoader.setTvheadend(source)
                    previousChannel = null
                    val selected = combined.firstOrNull { it.id == preferredId } ?: combined.firstOrNull()
                    val selectedRouteIdx = selected?.let { loadChannelRouteIndex(it) } ?: 0

                    val savedAddr = candidate?.address.orEmpty()
                    val savedUsr = candidate?.user.orEmpty()
                    val savedPwd = candidate?.password.orEmpty()
                    val savedProf = candidate?.profile ?: "pass"
                    M3uSourceStore.save(prefs, m3uSources)
                    prefs.edit()
                        .putString("address", savedAddr)
                        .putString("user", savedUsr)
                        .putString("password", savedPwd)
                        .putString("profile", savedProf)
                        .putString("xmltv_url", xmltvUrl)
                        .apply()

                    guideUntilSec = 0L
                    failedAudioSigs.clear()
                    val prefScope = savedAddr.ifEmpty {
                        firstUrl.ifEmpty { firstFileName.ifEmpty { "local_m3u" } }
                    }
                    val selectedRatio = selected?.let { loadChannelRatio(it.id, prefScope) } ?: 0
                    val selectedVideoDecoder = selected?.let { loadChannelVideoDecoder(it.id, prefScope) }
                        ?: globalVideoDecoderMode()
                    val selectedAudioDecoder = selected?.let { loadChannelAudioDecoder(it.id, prefScope) }
                        ?: globalAudioDecoderMode()
                    val selectedHlgFix = selected?.let { loadChannelHlgFix(it.id, prefScope) }
                        ?: globalHlgFixMode()
                    val selectedVideoOverride = selected != null && hasChannelVideoDecoder(selected.id, prefScope)
                    val selectedAudioOverride = selected != null && hasChannelAudioDecoder(selected.id, prefScope)
                    val selectedHlgOverride = selected != null && hasChannelHlgFix(selected.id, prefScope)
                    playerView?.resizeMode = RESIZE_MODES[selectedRatio]
                    val host = when {
                        savedAddr.isNotEmpty() -> Uri.parse(savedAddr).host.orEmpty()
                        enabledSources.size > 1 -> "${enabledSources.size} 个 M3U 源"
                        enabledSources.size == 1 -> enabledSources[0].displayName()
                        firstUrl.isNotEmpty() -> Uri.parse(firstUrl).host.orEmpty().ifEmpty { "外部 M3U" }
                        firstFileName.isNotEmpty() -> firstFileName
                        else -> ""
                    }
                    uiState = uiState.copy(
                        connected = true,
                        hasTvheadend = source != null,
                        connecting = false,
                        connectError = null,
                        serverHost = host,
                        savedAddress = savedAddr,
                        savedUser = savedUsr,
                        savedPassword = savedPwd,
                        savedProfile = savedProf,
                        savedM3uUrl = firstUrl,
                        savedXmltvUrl = xmltvUrl,
                        uploadedM3uName = firstFileName,
                        m3uSources = m3uSources,
                        channels = combined,
                        channelLogos = emptyMap(),
                        tuned = selected,
                        activeRouteIndex = selectedRouteIdx,
                        playingRecording = null,
                        ratioIndex = selectedRatio,
                        videoDecoderMode = selectedVideoDecoder,
                        audioDecoderMode = selectedAudioDecoder,
                        videoDecoderPerChannel = selectedVideoOverride,
                        audioDecoderPerChannel = selectedAudioOverride,
                        hlgFixMode = selectedHlgFix,
                        hlgFixPerChannel = selectedHlgOverride,
                        filter = TvUiState.FILTER_ALL,
                        guide = emptyMap(),
                        guideOffset = 0,
                        epgChannelId = selected?.id,
                        epgDetail = null,
                        streamMeta = "",
                        streamDiagnostics = emptyList(),
                        colorSourceHint = "",
                        audioOptions = emptyList(),
                        subtitleOptions = emptyList(),
                        statusMessage = if (selected == null) "没有可用频道" else null,
                        statusRetry = false,
                    )

                    loadGuide()
                    refreshRecordings()
                    if (selected != null) {
                        setOsd(OsdMode.INFOBAR)
                        startStream()
                    } else {
                        setOsd(OsdMode.NONE)
                    }
                    showNotice(m3uWarn ?: "已加载 ${combined.size} 个频道")
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (req != connectionRequest || isDestroyed) return@post
                    val msg = e.message ?: "连接失败"
                    if (uiState.osd == OsdMode.CONNECT || !uiState.connected) {
                        uiState = uiState.copy(
                            osd = OsdMode.CONNECT,
                            connecting = false,
                            connectError = msg,
                            statusMessage = null,
                            statusRetry = false,
                        )
                        startLanConfigServer()
                    } else {
                        uiState = uiState.copy(connecting = false, statusMessage = null, statusRetry = false)
                        showNotice(msg)
                    }
                }
            }
        }
    }

    private fun startStream(resetRetries: Boolean = true) {
        uiHandler.removeCallbacks(streamRetryTask)
        uiHandler.removeCallbacks(screenWakeRefreshTask)
        lastStreamStartRequestMs = System.currentTimeMillis()
        if (resetRetries) {
            streamRetryAttempt = 0
        }
        releasePlayer(keepRetryState = !resetRetries)
        if (!resumed) return
        val rec = uiState.playingRecording
        val ch = uiState.tuned
        if (rec == null && ch == null) return

        val gen = playbackRequest
        val routeIdx = if (rec == null && ch != null && ch.routes.isNotEmpty()) {
            uiState.activeRouteIndex.coerceIn(0, ch.routes.lastIndex)
        } else 0
        val activeRoute = if (rec == null && ch != null) ch.routes.getOrNull(routeIdx) else null
        if (rec == null && ch != null) {
            triedRoutesForTune.add(routeIdx)
        }
        val loadingLabel = if (streamRetryAttempt > 0) {
            "正在重新连接 ($streamRetryAttempt/${STREAM_RETRY_DELAYS_MS.size})…"
        } else if (ch != null && ch.routes.size > 1 && activeRoute != null) {
            "正在缓冲（线路 ${routeIdx + 1}/${ch.routes.size}）…"
        } else {
            "正在缓冲…"
        }
        uiState = uiState.copy(
            osd = if (uiState.osd == OsdMode.PLAYBACK_ERROR) OsdMode.NONE else uiState.osd,
            streamLoading = true,
            streamLoadingText = loadingLabel,
            playbackErrorMessage = null,
            statusMessage = null,
            statusRetry = false,
        )
        worker.execute {
            try {
                val stream: Tvheadend.Stream
                val streamKeyId: String
                if (rec != null) {
                    if (LocalRecorder.isLocalUuid(rec.uuid)) {
                        val file = localRecorder.fileForUuid(rec.uuid)
                            ?: throw IllegalStateException("本地录像文件不存在或已被删除")
                        stream = Tvheadend.Stream(file.toURI())
                    } else {
                        val active = server ?: throw IllegalStateException("未连接 Tvheadend 服务器")
                        stream = active.dvrStream(rec.uuid)
                    }
                    streamKeyId = "dvr_${rec.uuid}"
                } else if (ch != null && activeRoute != null && activeRoute.isExternal()) {
                    stream = Tvheadend.Stream(java.net.URI.create(activeRoute.streamUrl))
                    streamKeyId = ch.id
                } else if (ch != null && activeRoute == null && ch.isExternal()) {
                    stream = Tvheadend.Stream(java.net.URI.create(ch.streamUrl))
                    streamKeyId = ch.id
                } else if (ch != null) {
                    val active = server ?: throw IllegalStateException("未连接 Tvheadend 服务器")
                    stream = active.stream(ch)
                    streamKeyId = ch.id
                } else {
                    return@execute
                }
                uiHandler.post {
                    if (gen != playbackRequest || !resumed) return@post
                    activeChannelId = streamKeyId
                    playStream(stream, streamKeyId)
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (gen == playbackRequest && resumed) {
                        scheduleStreamRetryOrFail(
                            reason = e.message ?: "无法获取播放流，请检查网络或服务端连接",
                            allowRetry = true,
                        )
                    }
                }
            }
        }
    }

    private fun scheduleStreamRetryOrFail(reason: String, allowRetry: Boolean = true) {
        if (!resumed || isDestroyed) return
        // Multi-route automatic failover: after 1 quick retry on a failing route, move to next untried route
        val liveCh = if (uiState.playingRecording == null) uiState.tuned else null
        if (allowRetry && liveCh != null && liveCh.routes.size > 1 && streamRetryAttempt >= 1) {
            val total = liveCh.routes.size
            val curIdx = uiState.activeRouteIndex.coerceIn(0, total - 1)
            val nextIdx = (1 until total)
                .map { (curIdx + it) % total }
                .firstOrNull { it !in triedRoutesForTune }
            if (nextIdx != null) {
                val nextRoute = liveCh.routes[nextIdx]
                triedRoutesForTune.add(nextIdx)
                streamRetryAttempt = 0
                failedAudioSigs.clear()
                uiState = uiState.copy(
                    activeRouteIndex = nextIdx,
                    streamMeta = "",
                    audioOptions = emptyList(),
                    subtitleOptions = emptyList(),
                )
                val label = nextRoute.sourceName.ifBlank { "线路 ${nextIdx + 1}" }
                showNotice("线路 ${curIdx + 1} 不可用，已切换至线路 ${nextIdx + 1}/$total · $label")
                startStream(resetRetries = true)
                return
            }
        }
        if (allowRetry && streamRetryAttempt < STREAM_RETRY_DELAYS_MS.size) {
            val delayMs = STREAM_RETRY_DELAYS_MS[streamRetryAttempt]
            streamRetryAttempt++
            releasePlayer(keepRetryState = true)
            uiState = uiState.copy(
                osd = if (uiState.osd == OsdMode.PLAYBACK_ERROR) OsdMode.NONE else uiState.osd,
                streamLoading = true,
                streamLoadingText = "正在重新连接 ($streamRetryAttempt/${STREAM_RETRY_DELAYS_MS.size})…",
                playbackErrorMessage = null,
                statusMessage = null,
                statusRetry = false,
            )
            uiHandler.removeCallbacks(streamRetryTask)
            uiHandler.postDelayed(streamRetryTask, delayMs)
        } else {
            releasePlayer(keepRetryState = false)
            uiState = uiState.copy(
                osd = if (uiState.osd == OsdMode.CONNECT || uiState.osd == OsdMode.UPDATE) uiState.osd else OsdMode.PLAYBACK_ERROR,
                streamLoading = false,
                streamLoadingText = null,
                playbackErrorMessage = reason,
                statusMessage = null,
                statusRetry = true,
            )
        }
    }

    private fun playStream(stream: Tvheadend.Stream, channelId: String) {
        displayHdrCaps = BroadcastVideo.probeDisplayHdrCaps(this)
        streamStartMs = System.currentTimeMillis()
        loggedCuesForStream = false
        val chKey = channelPrefKey(channelId)
        val activeHdrMode = uiState.hdrMode
        val activeDeinterlace = uiState.deinterlaceMode
        val activeVideoDecoder = uiState.videoDecoderMode
        val activeAudioDecoder = uiState.audioDecoderMode
        activeVideoDecoderName = null
        activeAudioDecoderName = null
        val useHwTvDeint = hasHardwareTvDeinterlacer && activeVideoDecoder != BroadcastVideo.VIDEO_DECODER_SOFTWARE
        val allowAutoGpuDeint = !useHwTvDeint && !BroadcastVideo.isLowRamDevice(this)
        val shouldDeinterlaceNow = !deinterlaceFailed && (
            activeDeinterlace == BroadcastVideo.DEINTERLACE_GPU
                || (activeDeinterlace == BroadcastVideo.DEINTERLACE_AUTO
                    && allowAutoGpuDeint
                    && interlacedChannelKeys.contains(chKey))
            )
        val activeHlgFixMode = uiState.hlgFixMode
        val activeSharpenMode = uiState.sharpenMode
        val shouldHlgFixNow = !videoEnhanceFailed && (
            activeHlgFixMode == BroadcastVideo.HLG_FIX_EXTENDED
                || (activeHlgFixMode == BroadcastVideo.HLG_FIX_AUTO_10BIT && hlg10BitChannelKeys.contains(chKey))
            )
        val sharpenStrength = if (!videoEnhanceFailed) BroadcastVideo.sharpenStrength(activeSharpenMode) else 0f
        activeDeinterlaceEffect = false
        activeVideoEnhanceEffect = false
        activeHlgFixEffect = false

        val savedAudioPref = prefs.getString("ch_audio_$chKey", null)
        val savedSubPref = prefs.getString("ch_sub_$chKey", null)
        val initialSubEnabled = when (savedSubPref) {
            "OFF" -> false
            null -> subtitlesEnabled
            else -> true
        }

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("TvH-TV/1.0")
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(stream.headers)
        val dataSourceFactory = DefaultDataSource.Factory(this, http)
        val isHlsUrl = stream.url.lowercase(Locale.ROOT).let {
            it.contains(".m3u8") || it.contains("format=m3u8") || it.contains("type=m3u8")
        }
        val mediaSourceFactory: androidx.media3.exoplayer.source.MediaSource.Factory = if (isHlsUrl) {
            androidx.media3.exoplayer.hls.HlsMediaSource.Factory(http)
                .setExtractorFactory(BroadcastVideo.createHlsExtractorFactory())
        } else {
            DefaultMediaSourceFactory(dataSourceFactory, BroadcastVideo.createExtractorsFactory())
        }
        val renderersFactory = BroadcastRenderersFactory(
            context = this,
            displayCaps = displayHdrCaps,
            hdrMode = activeHdrMode,
            videoDecoderMode = activeVideoDecoder,
            audioDecoderMode = activeAudioDecoder,
        )

        val trackSelector = BroadcastTrackSelector(
            context = this,
            savedAudioSig = savedAudioPref,
            savedSubSig = savedSubPref,
            failedAudioSigs = failedAudioSigs.toSet(),
        ).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !initialSubEnabled)
                .setPreferredTextLanguages("zh", "zho", "chi", "cmn", Locale.getDefault().language)
                .setSelectUndeterminedTextLanguage(initialSubEnabled)
                .build()
        }

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(BroadcastVideo.createLiveLoadControl(this))
            .setAudioAttributes(BroadcastVideo.createAudioAttributes(), /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()

        val effects = ArrayList<androidx.media3.common.Effect>(2)
        if (shouldDeinterlaceNow) {
            effects.add(DeinterlaceGlEffect())
        }
        if (shouldHlgFixNow || sharpenStrength > 0.01f) {
            effects.add(VideoEnhanceGlEffect(applyHlgFix = shouldHlgFixNow, sharpenStrength = sharpenStrength))
        }
        if (effects.isNotEmpty()) {
            val applied = runCatching {
                exo.setVideoEffects(effects)
                true
            }.getOrElse {
                if (shouldDeinterlaceNow) deinterlaceFailed = true
                if (shouldHlgFixNow || sharpenStrength > 0.01f) videoEnhanceFailed = true
                false
            }
            if (applied) {
                activeDeinterlaceEffect = shouldDeinterlaceNow
                activeVideoEnhanceEffect = shouldHlgFixNow || sharpenStrength > 0.01f
                activeHlgFixEffect = shouldHlgFixNow
            }
        }

        player = exo
        playerView?.let { pv ->
            bindPlayerView(pv)
            pv.player = exo
        }
        renderCues(exo, emptyList())
        playerVersion++

        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                activeVideoDecoderName = decoderName
                Log.i("TvH-Diag", "videoDecoder=$decoderName pref=${TvUiState.VIDEO_DECODER_LABELS[activeVideoDecoder]}")
                updateVideoFormatState(exo, channelId, exo.videoSize.height, activeHdrMode)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                activeAudioDecoderName = decoderName
                Log.i("TvH-Diag", "audioDecoder=$decoderName pref=${TvUiState.AUDIO_DECODER_LABELS[activeAudioDecoder]}")
            }
        })

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        streamRetryAttempt = 0
                        uiHandler.removeCallbacks(streamRetryTask)
                        uiHandler.removeCallbacks(bufferingWatchdogTask)
                        val elapsed = System.currentTimeMillis() - streamStartMs
                        Log.i(
                            "TvH-Diag",
                            "STATE_READY in ${elapsed}ms video=${exo.videoFormat?.sampleMimeType} ${exo.videoSize.width}x${exo.videoSize.height} audio=${exo.audioFormat?.sampleMimeType} ch=${exo.audioFormat?.channelCount} gpuDeint=$activeDeinterlaceEffect hwTvDeint=$hasHardwareTvDeinterlacer",
                        )
                        uiState = uiState.copy(
                            osd = if (uiState.osd == OsdMode.PLAYBACK_ERROR) OsdMode.NONE else uiState.osd,
                            streamLoading = false,
                            streamLoadingText = null,
                            playbackErrorMessage = null,
                            statusMessage = null,
                            statusRetry = false,
                        )
                        if (uiState.playingRecording != null) {
                            val resumeAt = pendingRecordingResumeMs
                            if (resumeAt > 2_000L) {
                                pendingRecordingResumeMs = 0L
                                exo.seekTo(resumeAt)
                            }
                            syncRecordingProgress()
                        }
                        updateVideoFormatState(exo, channelId, exo.videoSize.height, activeHdrMode)
                    }
                    Player.STATE_BUFFERING -> {
                        val loadingLabel = if (streamRetryAttempt > 0) {
                            "正在重新连接 ($streamRetryAttempt/${STREAM_RETRY_DELAYS_MS.size})…"
                        } else {
                            "正在缓冲…"
                        }
                        uiState = uiState.copy(
                            streamLoading = true,
                            streamLoadingText = loadingLabel,
                            statusMessage = null,
                            statusRetry = false,
                        )
                        armBufferingWatchdog()
                    }
                    Player.STATE_ENDED -> {
                        uiHandler.removeCallbacks(bufferingWatchdogTask)
                        if (uiState.playingRecording != null) {
                            showNotice("录像播放完毕，已自动返回直播")
                            stopRecordingPlayback()
                        } else {
                            scheduleStreamRetryOrFail("直播流已中断，多次重连仍未恢复", allowRetry = true)
                        }
                    }
                    else -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) {
                    Log.i(
                        "TvH-Diag",
                        "videoSize=${videoSize.width}x${videoSize.height} par=${videoSize.pixelWidthHeightRatio}",
                    )
                    updateVideoFormatState(exo, channelId, videoSize.height, activeHdrMode)
                    if (lastRawCues.isNotEmpty()) {
                        renderCues(exo, lastRawCues)
                    }
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                renderCues(exo, cueGroup.cues)
            }

            override fun onTracksChanged(tracks: Tracks) {
                val audio = collectAudioOptions(exo)
                val subs = collectSubtitleOptions(exo)
                uiState = uiState.copy(
                    audioOptions = audio,
                    subtitleOptions = subs,
                )
                updateVideoFormatState(exo, channelId, exo.videoSize.height, activeHdrMode)
            }

            override fun onPlayerError(error: PlaybackException) {
                uiHandler.removeCallbacks(bufferingWatchdogTask)
                if ((activeDeinterlaceEffect || activeVideoEnhanceEffect) && activeChannelId == channelId) {
                    if (activeDeinterlaceEffect) deinterlaceFailed = true
                    if (activeVideoEnhanceEffect) videoEnhanceFailed = true
                    if (resumed) {
                        uiHandler.post { if (resumed && activeChannelId == channelId) startStream(resetRetries = true) }
                        return
                    }
                }
                if (isAudioFallbackError(error) && tryFallbackAudio(exo, "音轨不兼容")) {
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) {
                    scheduleStreamRetryOrFail(
                        reason = "当前流编码格式不受支持，请在菜单更换流配置或解码器",
                        allowRetry = false,
                    )
                } else {
                    scheduleStreamRetryOrFail(
                        reason = "多次尝试重连均未成功，请检查网络连接或服务端状态",
                        allowRetry = true,
                    )
                }
            }
        })

        try {
            exo.setMediaItem(MediaItem.fromUri(stream.url))
            exo.prepare()
            exo.play()
            armBufferingWatchdog()
        } catch (e: Exception) {
            Log.e("TvH-TV", "Failed to prepare media source for ${stream.url}", e)
            scheduleStreamRetryOrFail(
                reason = "当前流协议或地址无法解析（${e.message ?: "不支持的流格式"}）",
                allowRetry = false,
            )
        }
    }

    private fun armBufferingWatchdog() {
        uiHandler.removeCallbacks(bufferingWatchdogTask)
        uiHandler.postDelayed(bufferingWatchdogTask, BUFFERING_WATCHDOG_MS)
    }

    private fun handleBufferingStall() {
        val exo = player ?: return
        if (!resumed || exo.playbackState != Player.STATE_BUFFERING) return
        if (activeDeinterlaceEffect && !deinterlaceFailed) {
            deinterlaceFailed = true
            showNotice("GPU反交错缓冲较慢，已切回硬解")
            startStream(resetRetries = true)
        } else {
            scheduleStreamRetryOrFail("连接超时，流媒体长时间无响应", allowRetry = true)
        }
    }

    private fun findSelectedVideoFormat(exo: ExoPlayer): Format? {
        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) return group.getTrackFormat(i)
            }
            if (group.length > 0) return group.getTrackFormat(0)
        }
        return null
    }

    private fun updateVideoFormatState(
        exo: ExoPlayer,
        channelId: String,
        fallbackHeight: Int,
        activeHdrMode: Int,
    ) {
        val chKey = channelPrefKey(channelId)
        val vf = exo.videoFormat ?: findSelectedVideoFormat(exo)
        val detectedInterlaced = BroadcastVideo.isInterlacedFormat(vf)
        if (detectedInterlaced && interlacedChannelKeys.add(chKey)) {
            prefs.edit().putStringSet("interlaced_channels", interlacedChannelKeys.toSet()).apply()
        }
        val isInterlaced = detectedInterlaced || interlacedChannelKeys.contains(chKey)

        val enableHdrWindow = BroadcastVideo.isHdrFormat(vf)
            && !BroadcastVideo.shouldToneMapToSdr(vf, displayHdrCaps, activeHdrMode)
        BroadcastVideo.applyWindowHdrMode(this, enableHdrWindow)
        val videoSwActive = BroadcastVideo.isSoftwareCodecName(activeVideoDecoderName)
        val meta = BroadcastVideo.buildVideoMeta(
            format = vf,
            fallbackHeight = fallbackHeight,
            interlaced = isInterlaced,
            deinterlaceMode = uiState.deinterlaceMode,
            gpuDeinterlaceActive = activeDeinterlaceEffect,
            videoSoftwareActive = videoSwActive,
            caps = displayHdrCaps,
            hdrMode = activeHdrMode,
        )
        val diag = BroadcastVideo.buildStreamDiagnostics(
            format = vf,
            fallbackHeight = fallbackHeight,
            interlaced = isInterlaced,
            deinterlaceMode = uiState.deinterlaceMode,
            gpuDeinterlaceActive = activeDeinterlaceEffect,
            videoSoftwareActive = videoSwActive,
            videoDecoderName = activeVideoDecoderName,
            audioFormat = exo.audioFormat,
            audioDecoderName = activeAudioDecoderName,
            caps = displayHdrCaps,
            hdrMode = activeHdrMode,
            hlgFixActive = activeHlgFixEffect,
            sharpenMode = if (activeVideoEnhanceEffect) uiState.sharpenMode else BroadcastVideo.SHARPEN_OFF,
        )
        val colorHint = BroadcastVideo.colorSourceLabel(vf, activeHlgFixEffect)
        if ((meta.isNotEmpty() && meta != uiState.streamMeta)
            || diag != uiState.streamDiagnostics
            || colorHint != uiState.colorSourceHint
        ) {
            uiState = uiState.copy(
                streamMeta = if (meta.isNotEmpty()) meta else uiState.streamMeta,
                streamDiagnostics = diag,
                colorSourceHint = colorHint,
            )
        }

        // If "打开 (10bit)" HLG fix is enabled and we just detected a 10-bit undeclared stream,
        // engage VideoEnhanceGlEffect automatically on this channel.
        if (
            BroadcastVideo.shouldApplyHlgFix(vf, uiState.hlgFixMode)
            && !activeHlgFixEffect
            && !videoEnhanceFailed
            && resumed
            && activeChannelId == channelId
        ) {
            hlg10BitChannelKeys.add(chKey)
            uiHandler.post {
                if (resumed && activeChannelId == channelId && !activeHlgFixEffect && !videoEnhanceFailed) {
                    startStream()
                }
            }
        }

        // On devices without a dedicated hardware TV deinterlacer (e.g. phones/tablets),
        // automatically engage GPU decomb when an interlaced ("1080i" / "576i") stream is detected.
        // Hardware TV SoCs (Amlogic/MTK/Realtek/Hisilicon) deinterlace directly on the VFM plane.
        val allowAutoGpuDeint = !(hasHardwareTvDeinterlacer && !videoSwActive) && !BroadcastVideo.isLowRamDevice(this)
        if (
            isInterlaced
            && uiState.deinterlaceMode == BroadcastVideo.DEINTERLACE_AUTO
            && allowAutoGpuDeint
            && !activeDeinterlaceEffect
            && !deinterlaceFailed
            && !BroadcastVideo.isHdrFormat(vf)
            && resumed
            && activeChannelId == channelId
        ) {
            uiHandler.post {
                if (resumed && activeChannelId == channelId && !activeDeinterlaceEffect && !deinterlaceFailed) {
                    startStream()
                }
            }
        }
    }

    private fun releasePlayer(keepRetryState: Boolean = false) {
        playbackRequest++
        uiHandler.removeCallbacks(bufferingWatchdogTask)
        if (!keepRetryState) {
            uiHandler.removeCallbacks(streamRetryTask)
            streamRetryAttempt = 0
        }
        BroadcastVideo.applyWindowHdrMode(this, false)
        lastRawCues = emptyList()
        subtitleOverlay?.setCues(emptyList())
        val exo = player ?: return
        if (uiState.playingRecording != null) {
            val pos = if (scrubActive) scrubTargetMs else exo.currentPosition
            if (pos > 2_000L) pendingRecordingResumeMs = pos
        }
        player = null
        // Release ExoPlayer before clearing PlayerView to avoid Amlogic MediaCodec.setOutputSurface crash
        exo.release()
        if (playerView?.player === exo) {
            playerView?.player = null
        }
        playerVersion++
    }

    private fun loadGuide() {
        val source = server
        val xmltvUrl = uiState.savedXmltvUrl
        val stations = uiState.channels
        if (stations.isEmpty() || (source == null && xmltvUrl.isEmpty())) return
        val offset = uiState.guideOffset
        val req = ++guideRequest
        val start = midnightSec(offset)
        val end = midnightSec(offset + 1)
        val nowStart = midnightSec(0)
        val nowEnd = midnightSec(2)
        val fetchStart = minOf(start, nowStart)
        val fetchEnd = maxOf(end, nowEnd)

        uiState = uiState.copy(loadingGuide = true, guideError = null)
        worker.execute {
            try {
                val indexed = LinkedHashMap<String, MutableList<Tvheadend.Program>>()
                var nativeErr: Exception? = null
                if (source != null) {
                    try {
                        val nativeStations = stations.filterNot { it.isExternal() }
                        val basePrograms = source.guide(nativeStations, nowStart, nowEnd)
                        val allPrograms = if (start < nowStart || end > nowEnd) {
                            val combined = ArrayList(basePrograms)
                            for (p in source.guide(nativeStations, start, end)) {
                                if (p.end <= nowStart || p.start >= nowEnd) combined.add(p)
                            }
                            combined
                        } else {
                            basePrograms
                        }
                        for (p in allPrograms) {
                            indexed.getOrPut(p.channelId) { ArrayList() }.add(p)
                        }
                    } catch (e: Exception) {
                        nativeErr = e
                    }
                }

                // Supplement missing channels/days with external XMLTV (.xml / .xml.gz)
                var xmlLogos: Map<String, String> = emptyMap()
                if (xmltvUrl.isNotEmpty()) {
                    val xmlResult = ExternalSources.fetchXmltvGuide(xmltvUrl, stations, fetchStart, fetchEnd)
                    xmlLogos = xmlResult.channelLogos
                    val nativeCovered = indexed.keys.toSet()
                    for (p in xmlResult.programs) {
                        if (p.channelId !in nativeCovered) {
                            indexed.getOrPut(p.channelId) { ArrayList() }.add(p)
                        }
                    }
                } else if (nativeErr != null) {
                    throw nativeErr
                }

                for (list in indexed.values) {
                    list.sortBy { it.start }
                }

                uiHandler.post {
                    if (req != guideRequest || isDestroyed) return@post
                    guideUntilSec = epochSec() + 900L
                    val mergedLogos = if (xmlLogos.isNotEmpty()) {
                        if (uiState.channelLogos.isEmpty()) xmlLogos else uiState.channelLogos + xmlLogos
                    } else {
                        uiState.channelLogos
                    }
                    uiState = uiState.copy(
                        loadingGuide = false,
                        guideError = null,
                        guide = indexed,
                        channelLogos = mergedLogos,
                        clockEpochSec = epochSec(),
                    )
                }
            } catch (e: Exception) {
                uiHandler.post {
                    if (req != guideRequest || isDestroyed) return@post
                    guideUntilSec = 0L
                    uiState = uiState.copy(loadingGuide = false, guideError = e.message ?: "读取节目单失败")
                }
            }
        }
    }

    private fun currentPrefScope(): String =
        config?.address
            ?: uiState.savedAddress.ifEmpty { uiState.savedM3uUrl }.ifEmpty { uiState.uploadedM3uName.ifEmpty { "local_m3u" } }

    private fun channelPrefKey(
        channelId: String,
        address: String = currentPrefScope(),
    ): String = "$address|$channelId"

    private fun loadChannelRatio(
        channelId: String,
        address: String = currentPrefScope(),
    ): Int = prefs.getInt("ch_ratio_${channelPrefKey(channelId, address)}", 0).coerceIn(0, RESIZE_MODES.lastIndex)

    private fun globalVideoDecoderMode(): Int =
        prefs.getInt("video_decoder_mode", BroadcastVideo.VIDEO_DECODER_HARDWARE)
            .coerceIn(0, TvUiState.VIDEO_DECODER_LABELS.lastIndex)

    private fun globalAudioDecoderMode(): Int =
        prefs.getInt("audio_decoder_mode", BroadcastVideo.AUDIO_DECODER_SOFTWARE)
            .coerceIn(0, TvUiState.AUDIO_DECODER_LABELS.lastIndex)

    private fun hasChannelVideoDecoder(
        channelId: String,
        address: String = currentPrefScope(),
    ): Boolean = prefs.contains("ch_vdec_${channelPrefKey(channelId, address)}")

    private fun loadChannelVideoDecoder(
        channelId: String,
        address: String = currentPrefScope(),
    ): Int = prefs.getInt("ch_vdec_${channelPrefKey(channelId, address)}", globalVideoDecoderMode())
        .coerceIn(0, TvUiState.VIDEO_DECODER_LABELS.lastIndex)

    private fun hasChannelAudioDecoder(
        channelId: String,
        address: String = currentPrefScope(),
    ): Boolean = prefs.contains("ch_adec_${channelPrefKey(channelId, address)}")

    private fun loadChannelAudioDecoder(
        channelId: String,
        address: String = currentPrefScope(),
    ): Int = prefs.getInt("ch_adec_${channelPrefKey(channelId, address)}", globalAudioDecoderMode())
        .coerceIn(0, TvUiState.AUDIO_DECODER_LABELS.lastIndex)

    private fun globalHlgFixMode(): Int =
        prefs.getInt("hlg_fix_mode", BroadcastVideo.HLG_FIX_OFF)
            .coerceIn(0, TvUiState.HLG_FIX_LABELS.lastIndex)

    private fun hasChannelHlgFix(
        channelId: String,
        address: String = currentPrefScope(),
    ): Boolean = prefs.contains("ch_hlgfix_${channelPrefKey(channelId, address)}")

    private fun loadChannelHlgFix(
        channelId: String,
        address: String = currentPrefScope(),
    ): Int = prefs.getInt("ch_hlgfix_${channelPrefKey(channelId, address)}", globalHlgFixMode())
        .coerceIn(0, TvUiState.HLG_FIX_LABELS.lastIndex)

    private fun loadChannelRouteIndex(channel: Tvheadend.Channel): Int {
        if (channel.routes.size <= 1) return 0
        val prefSourceId = prefs.getString("ch_route_${channelPrefKey(channel.id)}", "").orEmpty()
        if (prefSourceId.isEmpty()) return 0
        val idx = channel.routes.indexOfFirst { it.sourceId == prefSourceId }
        return if (idx >= 0) idx else 0
    }

    private fun saveChannelRoutePref(channel: Tvheadend.Channel, route: Tvheadend.ChannelRoute) {
        prefs.edit().putString("ch_route_${channelPrefKey(channel.id)}", route.sourceId).apply()
    }

    private fun isAudioFallbackError(error: PlaybackException): Boolean = when (error.errorCode) {
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> true
        else -> false
    }

    private fun tryFallbackAudio(exo: ExoPlayer, reason: String): Boolean {
        val options = collectAudioOptions(exo)
        if (options.size <= 1) return false
        val current = options.firstOrNull { it.selected } ?: return false
        failedAudioSigs.add(current.signature)
        val fallback = options
            .filterNot { it.signature in failedAudioSigs }
            .maxByOrNull { it.qualityScore }
            ?: return false

        showNotice("$reason，已切换至 ${fallback.label}")
        if (resumed && uiState.connected && (uiState.tuned != null || uiState.playingRecording != null)) {
            startStream()
        }
        return true
    }

    private fun collectAudioOptions(exo: ExoPlayer): List<AudioOption> {
        val out = ArrayList<AudioOption>()
        var idx = 1
        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val lang = fmt.language?.takeIf { it.isNotEmpty() && it != "und" }
                    ?.uppercase(Locale.ROOT) ?: "音轨 $idx"
                val codec = shortCodec(fmt.sampleMimeType)
                val chLabel = if (fmt.channelCount >= 6) "5.1" else ""
                val label = listOf(lang, codec, chLabel).filter { it.isNotEmpty() }.joinToString(" ")
                val sig = BroadcastVideo.audioSignature(fmt, idx)
                out.add(
                    AudioOption(
                        group = group.mediaTrackGroup,
                        index = i,
                        label = label,
                        selected = group.isTrackSelected(i),
                        signature = sig,
                        qualityScore = BroadcastVideo.audioQualityScore(fmt),
                    ),
                )
                idx++
            }
        }
        return out
    }

    private fun collectSubtitleOptions(exo: ExoPlayer): List<SubtitleOption> {
        val tracks = ArrayList<SubtitleOption>()
        var anySelected = false
        var idx = 1
        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val friendly = BroadcastVideo.friendlyLang(fmt.language)
                val lang = fmt.label?.takeIf { it.isNotBlank() }
                    ?: friendly.ifEmpty { "字幕 $idx" }
                val codec = BroadcastVideo.shortSubtitleCodec(fmt.sampleMimeType, fmt.codecs)
                val label = if (codec.isEmpty() || lang.contains(codec, ignoreCase = true)) lang else "$codec·$lang"
                val sel = group.isTrackSelected(i)
                if (sel) anySelected = true
                val sig = BroadcastVideo.subtitleSignature(fmt, idx)
                tracks.add(SubtitleOption(group.mediaTrackGroup, i, label, sel, sig))
                idx++
            }
        }
        if (tracks.isEmpty()) return emptyList()
        val off = SubtitleOption(group = null, index = -1, label = "关闭", selected = !anySelected, signature = "OFF")
        return buildList(tracks.size + 1) {
            add(off)
            addAll(tracks)
        }
    }

    private fun shortCodec(mime: String?): String = when {
        mime == null -> ""
        mime.contains("eac3") || mime.contains("ec-3") -> "EAC3"
        mime.contains("ac3") -> "AC3"
        mime.contains("mp4a") || mime.contains("aac") -> "AAC"
        mime.contains("mpeg") -> "MP2"
        mime.contains("opus") -> "OPUS"
        mime.contains("dts") -> "DTS"
        mime.contains("dra") -> "DRA"
        mime.contains("flac") -> "FLAC"
        else -> ""
    }

    // =========================================================================
    // TV Viewport Density & Remote Control Key Dispatch (Enigma2 / DIYP Harmony)
    // =========================================================================

    @Composable
    @Suppress("DEPRECATION")
    private fun rememberTvDensity(): Density {
        val config = LocalConfiguration.current
        return remember(config.screenWidthDp, config.screenHeightDp, config.orientation) {
            var pxW = 0
            var pxH = 0
            runCatching {
                if (Build.VERSION.SDK_INT >= 30) {
                    val b = windowManager.currentWindowMetrics.bounds
                    pxW = b.width()
                    pxH = b.height()
                } else {
                    val dm = android.util.DisplayMetrics()
                    windowManager.defaultDisplay.getRealMetrics(dm)
                    pxW = dm.widthPixels
                    pxH = dm.heightPixels
                }
            }
            if (pxW <= 0 || pxH <= 0) {
                val dm = resources.displayMetrics
                pxW = dm.widthPixels
                pxH = dm.heightPixels
            }
            val w = maxOf(pxW, pxH).toFloat()
            val h = minOf(pxW, pxH).toFloat()
            val scale = minOf(w / 960f, h / 540f).coerceAtLeast(0.4f)
            Density(density = scale, fontScale = 1f)
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (handleRemoteKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleBack() {
        if (digits.isNotEmpty()) {
            digits = ""
            uiHandler.removeCallbacks(commitDigitsTask)
            uiHandler.removeCallbacks(hideBadgeTask)
            uiState = uiState.copy(badgeText = null)
            return
        }
        val st = uiState
        when {
            st.osd == OsdMode.EPG && st.epgDetail != null -> showEpgDetail(null)
            st.osd == OsdMode.SOURCES -> setOsd(OsdMode.MENU)
            st.osd == OsdMode.CONNECT -> cancelConnection()
            st.osd != OsdMode.NONE -> setOsd(OsdMode.NONE)
            st.playingRecording != null -> {
                val now = System.currentTimeMillis()
                if (now - lastRecordingBackMs < EXIT_CONFIRM_MS) {
                    stopRecordingPlayback()
                } else {
                    lastRecordingBackMs = now
                    showBadge("再按一次返回回到直播", EXIT_CONFIRM_MS)
                }
            }
            st.programAlert != null -> {
                uiHandler.removeCallbacks(hideProgramAlertTask)
                uiState = st.copy(programAlert = null)
            }
            st.showUpdateToast -> {
                uiHandler.removeCallbacks(hideUpdateToastTask)
                uiState = st.copy(showUpdateToast = false)
            }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackMs < EXIT_CONFIRM_MS) {
                    finish()
                    return
                }
                val prev = previousChannel
                if (st.backRecallEnabled && prev != null && prev.id != st.tuned?.id) {
                    lastBackMs = now
                    tuneInternal(prev, showInfobar = false)
                    val label = if (prev.number.isNotEmpty()) "${prev.number} ${prev.name}" else prev.name
                    showBadge("已切回 $label · 再按返回退出", EXIT_CONFIRM_MS)
                } else {
                    lastBackMs = now
                    showNotice("再按一次返回退出")
                }
            }
        }
    }

    private fun handleRemoteKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            if (scrubActive && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                commitScrub()
                return true
            }
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false

        if (code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.repeatCount == 0) handleBack()
            return true
        }

        // Let Compose BasicTextField handle all keys in CONNECT mode
        if (uiState.osd == OsdMode.CONNECT) return false

        // Global remote hotkeys
        when (code) {
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_PROG_RED,
            KeyEvent.KEYCODE_PROG_BLUE -> {
                setOsd(if (uiState.osd == OsdMode.MENU) OsdMode.NONE else OsdMode.MENU)
                return true
            }
            KeyEvent.KEYCODE_GUIDE,
            KeyEvent.KEYCODE_PROG_GREEN -> {
                if (uiState.osd == OsdMode.EPG) setOsd(OsdMode.NONE)
                else openEpg(null)
                return true
            }
            KeyEvent.KEYCODE_CAPTIONS -> {
                cycleSubtitle(1)
                return true
            }
            KeyEvent.KEYCODE_INFO -> {
                if (uiState.osd == OsdMode.INFOBAR) {
                    setOsd(OsdMode.NONE)
                    return true
                }
                if (uiState.osd == OsdMode.NONE) {
                    setOsd(OsdMode.INFOBAR)
                    return true
                }
                return false
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> {
                stepChannel(1)
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                stepChannel(-1)
                return true
            }
            KeyEvent.KEYCODE_PROG_YELLOW -> {
                val tuned = uiState.tuned
                if (uiState.osd != OsdMode.CHANNELS && tuned != null) {
                    toggleFavorite(tuned)
                    return true
                }
            }
        }

        // Numeric channel zapping (0-9) with configurable wait & instant OK confirm
        if (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
            if (event.repeatCount != 0) return true
            if (digits.length >= 4) digits = ""
            digits += ('0' + (code - KeyEvent.KEYCODE_0))
            val waitMs = uiState.digitTimeoutMs.toLong()
            uiHandler.removeCallbacks(commitDigitsTask)
            uiHandler.postDelayed(commitDigitsTask, waitMs)
            val match = matchByNumber(digits)
            val label = if (match != null) "$digits  ${match.name} · 按 OK 立即跳转" else "频道 $digits"
            showBadge(label, waitMs + 400L)
            return true
        }
        if (digits.isNotEmpty()
            && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
        ) {
            uiHandler.removeCallbacks(commitDigitsTask)
            commitDigits()
            return true
        }

        // Direct D-pad behavior when watching live TV or DVR playback (NONE or INFOBAR)
        if (uiState.osd == OsdMode.NONE || uiState.osd == OsdMode.INFOBAR) {
            // Global OK/Enter quick-jump during 15s reminder popup or update toast
            val alert = uiState.programAlert
            if (alert != null
                && alert.isReminder
                && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
            ) {
                val target = uiState.channels.firstOrNull { it.id == alert.channelId }
                uiHandler.removeCallbacks(hideProgramAlertTask)
                uiState = uiState.copy(programAlert = null)
                if (target != null) tune(target)
                return true
            }
            if (uiState.osd == OsdMode.NONE
                && uiState.showUpdateToast
                && uiState.availableUpdate != null
                && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)
            ) {
                openUpdateDialog()
                return true
            }

            // DVR recording playback transport controls (progressive scrub, pause/resume, OSD toggle)
            if (uiState.playingRecording != null) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (event.repeatCount == 0) toggleRecordingPlayPause()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        stepRecordingScrub(dir = -1, repeatCount = event.repeatCount)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        stepRecordingScrub(dir = 1, repeatCount = event.repeatCount)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.repeatCount == 0) {
                            setOsd(if (uiState.osd == OsdMode.INFOBAR) OsdMode.NONE else OsdMode.INFOBAR)
                        }
                        return true
                    }
                }
            }

            when (code) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (uiState.statusRetry && !uiState.statusMessage.isNullOrEmpty()) startStream()
                    else setOsd(OsdMode.CHANNELS)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (uiState.osd == OsdMode.INFOBAR) setOsd(OsdMode.NONE)
                    else setOsd(OsdMode.INFOBAR)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    openEpg(null)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    stepChannel(if (uiState.zapDirection == TvUiState.ZAP_DOWN_NEXT) -1 else 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    stepChannel(if (uiState.zapDirection == TvUiState.ZAP_DOWN_NEXT) 1 else -1)
                    return true
                }
            }
        }
        return false
    }

    private fun formatMediaPos(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSec = ms / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun stepChannel(direction: Int) {
        val list = uiState.visibleChannels().ifEmpty { uiState.channels }
        if (list.isEmpty()) return
        val cur = list.indexOfFirst { it.id == uiState.tuned?.id }
        val next = if (cur < 0) {
            if (direction > 0) 0 else list.lastIndex
        } else {
            (cur + direction + list.size) % list.size
        }
        tune(list[next])
    }

    private fun commitDigits() {
        val input = digits
        digits = ""
        val match = matchByNumber(input)
        if (match != null) tune(match)
        else showNotice("未找到频道 $input")
    }

    private fun matchByNumber(num: String): Tvheadend.Channel? {
        if (num.isEmpty()) return null
        val stripped = num.replaceFirst(Regex("^0+(?=\\d)"), "")
        return uiState.channels.firstOrNull { ch ->
            ch.number == num || ch.number.replaceFirst(Regex("^0+(?=\\d)"), "") == stripped
        }
    }

    private fun showBadge(text: String, durationMs: Long) {
        uiState = uiState.copy(badgeText = text)
        uiHandler.removeCallbacks(hideBadgeTask)
        uiHandler.postDelayed(hideBadgeTask, durationMs)
    }

    private fun hideKeyboard() {
        val view = currentFocus ?: return
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    companion object {
        internal val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
        )
        private const val INFOBAR_TIMEOUT_MS = 5500L
        private const val SEEK_DELTA_HOLD_MS = 4000L
        private const val SCRUB_REPEAT_INTERVAL_MS = 180L
        private const val PROGRAM_ALERT_TIMEOUT_MS = 8500L
        private const val REMINDER_ALERT_TIMEOUT_MS = 15_000L
        private const val UPDATE_TOAST_TIMEOUT_MS = 15_000L
        private const val EXIT_CONFIRM_MS = 2000L
        private const val BUFFERING_WATCHDOG_MS = 9000L
        private const val MAX_TOTAL_CHANNELS = 8000
        private val STREAM_RETRY_DELAYS_MS = longArrayOf(1200L, 2000L, 3000L, 4000L)

        private fun epochSec(): Long = System.currentTimeMillis() / 1000L

        private fun midnightSec(offsetDays: Int): Long {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, offsetDays)
            }
            return cal.timeInMillis / 1000L
        }
    }
}

@UnstableApi
@Composable
private fun VideoSurface(
    ratioIndex: Int,
    playerVersion: Int,
    playerProvider: () -> ExoPlayer?,
    onBindView: (PlayerView) -> Unit,
    onTapZone: (Float) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(onTapZone) {
                detectTapGestures { offset ->
                    val frac = if (size.width > 0) offset.x / size.width.toFloat() else 0.5f
                    onTapZone(frac)
                }
            },
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShutterBackgroundColor(0xFF090C11.toInt())
                    resizeMode = MainActivity.RESIZE_MODES[ratioIndex]
                    isFocusable = false
                    isFocusableInTouchMode = false
                    BroadcastVideo.styleSubtitleView(subtitleView)
                    player = playerProvider()
                    onBindView(this)
                }
            },
            update = { pv ->
                // Read playerVersion so update runs whenever player instance swaps
                if (playerVersion >= 0) {
                    val targetResize = MainActivity.RESIZE_MODES[ratioIndex]
                    if (pv.resizeMode != targetResize) pv.resizeMode = targetResize
                    onBindView(pv)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
