package com.tvhtv.app

import android.net.Uri
import android.util.Log
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.NalUnitUtil
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.BundledHlsMediaChunkExtractor
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * MPEG-TS demuxer extension adding native AVS / AVS+ (stream_type 0x42, video/avs),
 * AVS2 (stream_type 0xD2, video/avs2), and AVS3 (stream_type 0xD4, video/avs3) video support
 * for Android TV devices with hardware MediaCodec decoders (e.g. Amlogic, HiSilicon, MediaTek).
 */
@UnstableApi
object AvsTsSupport {
    const val MIME_VIDEO_AVS = "video/avs"
    const val MIME_VIDEO_AVS2 = "video/avs2"
    const val MIME_VIDEO_AVS3 = "video/avs3"
    const val MIME_AUDIO_DRA = "audio/dra"
    const val MIME_AUDIO_VND_DRA = "audio/vnd.dra"

    // Standard Chinese GB/T 20090.2 (AVS/AVS+), GB/T 33475.2 (AVS2), T/AI 109.2 (AVS3) TS stream types
    const val TS_STREAM_TYPE_AVS = 0x42
    const val TS_STREAM_TYPE_AVS2 = 0xD2
    const val TS_STREAM_TYPE_AVS3 = 0xD4
    // Some OTT/IPTV muxers use private stream_type 0xDA directly for DRA; standard broadcast uses
    // stream_type 0x06 + registration_descriptor "DRA1" (0x05) or DRA audio descriptor (0xA0).
    const val TS_STREAM_TYPE_DRA = 0xDA
    private const val DESCRIPTOR_TAG_REGISTRATION = 0x05
    private const val DESCRIPTOR_TAG_DRA_AUDIO = 0xA0

    private val FRAME_RATES = floatArrayOf(
        0f,
        24000f / 1001f, // 1: 23.976
        24f,            // 2: 24
        25f,            // 3: 25
        30000f / 1001f, // 4: 29.97
        30f,            // 5: 30
        50f,            // 6: 50
        60000f / 1001f, // 7: 59.94
        60f,            // 8: 60
    )

    fun isAvsMime(mime: String?): Boolean =
        mime == MIME_VIDEO_AVS || mime == MIME_VIDEO_AVS2 || mime == MIME_VIDEO_AVS3

    fun isDraMime(mime: String?): Boolean =
        mime == MIME_AUDIO_DRA || mime == MIME_AUDIO_VND_DRA

    /**
     * Detects Chinese DRA (GB/T 22726 / GY/T 220.1) audio elementary streams from MPEG-TS PMT info.
     * Note: Media3 TsExtractor.PmtReader overwrites stream_type=0x06 with esInfo.streamType (-1)
     * when the registration descriptor isn't built-in, while preserving all raw PMT descriptors in
     * [TsPayloadReader.EsInfo.descriptorBytes].
     */
    fun isDraEsInfo(streamType: Int, esInfo: TsPayloadReader.EsInfo): Boolean {
        if (streamType == TS_STREAM_TYPE_DRA) return true
        val bytes = esInfo.descriptorBytes ?: return false
        if (bytes.size < 2) return false
        val isPrivateOrUnmapped = streamType == -1 || streamType == 0x06
        var pos = 0
        while (pos + 2 <= bytes.size) {
            val tag = bytes[pos].toInt() and 0xFF
            val len = bytes[pos + 1].toInt() and 0xFF
            val valStart = pos + 2
            val valEnd = valStart + len
            if (valEnd > bytes.size) break
            if (tag == DESCRIPTOR_TAG_REGISTRATION && len >= 4
                && bytes[valStart] == 'D'.code.toByte()
                && bytes[valStart + 1] == 'R'.code.toByte()
                && bytes[valStart + 2] == 'A'.code.toByte()
                && bytes[valStart + 3] == '1'.code.toByte()
            ) {
                return true
            }
            if (isPrivateOrUnmapped && tag == DESCRIPTOR_TAG_DRA_AUDIO && len >= 1) {
                return true
            }
            pos = valEnd
        }
        return false
    }

    fun shortCodecTag(format: Format?): String {
        val mime = format?.sampleMimeType ?: return ""
        return when (mime) {
            MIME_VIDEO_AVS -> if (format.codecs == "avs+") "AVS+" else "AVS"
            MIME_VIDEO_AVS2 -> "AVS2"
            MIME_VIDEO_AVS3 -> "AVS3"
            else -> ""
        }
    }

    /**
     * Parses progressive_sequence flag from an AVS / AVS+ / AVS2 sequence header (00 00 01 B0 ...).
     * Returns true if interlaced (progressive_sequence == 0), false otherwise.
     */
    fun isInterlacedSequenceHeader(mime: String, data: ByteArray): Boolean {
        if (data.size < 10) return false
        var offset = 0
        while (offset + 6 < data.size) {
            if (data[offset] == 0.toByte()
                && data[offset + 1] == 0.toByte()
                && data[offset + 2] == 1.toByte()
                && (data[offset + 3].toInt() and 0xFF) == 0xB0
            ) {
                val progressiveSeq = (data[offset + 6].toInt() shr 7) and 0x01
                return progressiveSeq == 0
            }
            offset++
        }
        return false
    }

    internal data class AvsSeqInfo(
        val width: Int,
        val height: Int,
        val pixelWidthHeightRatio: Float,
        val frameRate: Float,
        val interlaced: Boolean,
        val codecTag: String,
    )

    internal fun parseSequenceHeader(data: ByteArray, length: Int, mimeType: String): AvsSeqInfo? {
        if (length < 12) return null
        // Locate 00 00 01 B0 prefix
        var start = -1
        var i = 0
        while (i + 11 < length) {
            if (data[i] == 0.toByte()
                && data[i + 1] == 0.toByte()
                && data[i + 2] == 1.toByte()
                && (data[i + 3].toInt() and 0xFF) == 0xB0
            ) {
                start = i + 4
                break
            }
            i++
        }
        if (start < 0 || start + 8 > length) return null

        val br = SimpleBitReader(data, start, length)
        val profileId = br.readBits(8)
        br.readBits(8) // level_id
        val progressiveSeq = br.readBits(1)
        val isAvs2 = mimeType == MIME_VIDEO_AVS2
        val isAvs3 = mimeType == MIME_VIDEO_AVS3
        if (isAvs2 || isAvs3) {
            br.readBits(1) // field_coded_sequence
        }
        val width = br.readBits(14)
        val height = br.readBits(14)
        br.readBits(2) // chroma_format
        br.readBits(3) // sample_precision
        if (isAvs2 && profileId == 0x22) {
            br.readBits(3) // encoding_precision (Main10)
        }
        val aspectCode = br.readBits(4)
        val fpsCode = br.readBits(4)

        if (width !in 64..7680 || height !in 64..4320) return null
        val fps = if (fpsCode in FRAME_RATES.indices) FRAME_RATES[fpsCode] else 0f
        val par = when (aspectCode) {
            2 -> (4f * height) / (3f * width)
            3 -> (16f * height) / (9f * width)
            4 -> (2.21f * height) / width
            else -> 1f
        }.let { if (it in 0.5f..2.5f) it else 1f }

        val codecTag = when (mimeType) {
            MIME_VIDEO_AVS2 -> "avs2"
            MIME_VIDEO_AVS3 -> "avs3"
            else -> if (profileId == 0x48) "avs+" else "avs"
        }
        return AvsSeqInfo(
            width = width,
            height = height,
            pixelWidthHeightRatio = par,
            frameRate = fps,
            interlaced = progressiveSeq == 0,
            codecTag = codecTag,
        )
    }

    private class SimpleBitReader(
        private val buf: ByteArray,
        private val startByte: Int,
        private val endByte: Int,
    ) {
        private var bitPos = startByte * 8
        private val endBit = endByte * 8

        fun readBits(count: Int): Int {
            var v = 0
            for (k in 0 until count) {
                if (bitPos >= endBit) return v
                val b = buf[bitPos ushr 3].toInt() and 0xFF
                val bit = (b ushr (7 - (bitPos and 7))) and 1
                v = (v shl 1) or bit
                bitPos++
            }
            return v
        }
    }
}

/**
 * Wraps [DefaultTsPayloadReaderFactory] to also handle AVS/AVS+ (0x42), AVS2 (0xD2), and AVS3 (0xD4).
 */
@UnstableApi
class AvsTsPayloadReaderFactory(
    flags: Int,
    closedCaptionFormats: List<Format> = emptyList(),
) : TsPayloadReader.Factory {
    private val delegate = DefaultTsPayloadReaderFactory(flags, closedCaptionFormats)

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> =
        delegate.createInitialPayloadReaders()

    override fun createPayloadReader(
        streamType: Int,
        esInfo: TsPayloadReader.EsInfo,
    ): TsPayloadReader? = when {
        streamType == AvsTsSupport.TS_STREAM_TYPE_AVS ->
            PesReader(AvsVideoReader(AvsTsSupport.MIME_VIDEO_AVS))
        streamType == AvsTsSupport.TS_STREAM_TYPE_AVS2 ->
            PesReader(AvsVideoReader(AvsTsSupport.MIME_VIDEO_AVS2))
        streamType == AvsTsSupport.TS_STREAM_TYPE_AVS3 ->
            PesReader(AvsVideoReader(AvsTsSupport.MIME_VIDEO_AVS3))
        AvsTsSupport.isDraEsInfo(streamType, esInfo) ->
            PesReader(DraAudioReader(esInfo.language, esInfo.getRoleFlags()))
        else -> delegate.createPayloadReader(streamType, esInfo)
    }
}

/**
 * Elementary stream reader for AVS / AVS+ / AVS2 / AVS3 video inside MPEG-TS PES packets.
 * Splits access units on start codes (00 00 01 B0 / B3 / B6), extracts sequence header metadata
 * as csd-0, and feeds clean frames with timestamps and keyframe flags to Media3's MediaCodec pipeline.
 */
@UnstableApi
class AvsVideoReader(
    private val mimeType: String,
) : ElementaryStreamReader {

    private var formatId: String? = null
    private lateinit var output: TrackOutput

    private val prefixFlags = BooleanArray(4)
    private val csdBuffer = CsdBuffer(128)
    private var hasOutputFormat = false
    private var frameDurationUs = C.TIME_UNSET

    private var totalBytesWritten = 0L
    private var pesTimeUs = C.TIME_UNSET
    private var startedFirstSample = false
    private var samplePosition = 0L
    private var sampleTimeUs = C.TIME_UNSET
    private var sampleIsKeyframe = false
    private var sampleHasPicture = false

    override fun seek() {
        NalUnitUtil.clearPrefixFlags(prefixFlags)
        csdBuffer.reset()
        totalBytesWritten = 0L
        startedFirstSample = false
        pesTimeUs = C.TIME_UNSET
        sampleTimeUs = C.TIME_UNSET
        sampleIsKeyframe = false
        sampleHasPicture = false
    }

    override fun createTracks(
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) {
        idGenerator.generateNewId()
        formatId = idGenerator.formatId
        output = extractorOutput.track(idGenerator.trackId, C.TRACK_TYPE_VIDEO)
    }

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        this.pesTimeUs = pesTimeUs
    }

    override fun consume(data: ParsableByteArray) {
        var offset = data.position
        val limit = data.limit()
        val dataArray = data.data

        totalBytesWritten += data.bytesLeft()
        output.sampleData(data, data.bytesLeft())

        while (true) {
            val startCodeOffset = NalUnitUtil.findNalUnit(dataArray, offset, limit, prefixFlags)
            if (startCodeOffset == limit) {
                if (!hasOutputFormat) {
                    csdBuffer.onData(dataArray, offset, limit)
                }
                return
            }

            val startCodeValue = dataArray[startCodeOffset + 3].toInt() and 0xFF
            val lengthToStartCode = startCodeOffset - offset

            if (!hasOutputFormat) {
                if (lengthToStartCode > 0) {
                    csdBuffer.onData(dataArray, offset, startCodeOffset)
                }
                val bytesAlreadyPassed = if (lengthToStartCode < 0) -lengthToStartCode else 0
                if (csdBuffer.onStartCode(startCodeValue, bytesAlreadyPassed)) {
                    emitFormatFromCsd()
                }
            }

            val isPictureStart = startCodeValue == START_I_PICTURE || startCodeValue == START_PB_PICTURE
            val isSeqStart = startCodeValue == START_SEQUENCE

            if (isPictureStart || isSeqStart) {
                val bytesWrittenPastStartCode = limit - startCodeOffset
                if (sampleHasPicture && hasOutputFormat && sampleTimeUs != C.TIME_UNSET) {
                    val flags = if (sampleIsKeyframe) C.BUFFER_FLAG_KEY_FRAME else 0
                    val size = (totalBytesWritten - samplePosition).toInt() - bytesWrittenPastStartCode
                    if (size > 0) {
                        output.sampleMetadata(sampleTimeUs, flags, size, bytesWrittenPastStartCode, null)
                    }
                }

                if (!startedFirstSample || sampleHasPicture) {
                    samplePosition = totalBytesWritten - bytesWrittenPastStartCode
                    sampleTimeUs = when {
                        pesTimeUs != C.TIME_UNSET -> pesTimeUs
                        sampleTimeUs != C.TIME_UNSET && frameDurationUs != C.TIME_UNSET -> sampleTimeUs + frameDurationUs
                        else -> C.TIME_UNSET
                    }
                    sampleIsKeyframe = false
                    sampleHasPicture = false
                    pesTimeUs = C.TIME_UNSET
                    startedFirstSample = true
                } else if (sampleTimeUs == C.TIME_UNSET && pesTimeUs != C.TIME_UNSET) {
                    sampleTimeUs = pesTimeUs
                    pesTimeUs = C.TIME_UNSET
                }

                if (isPictureStart) {
                    sampleHasPicture = true
                    if (startCodeValue == START_I_PICTURE) {
                        sampleIsKeyframe = true
                    }
                }
            }

            offset = startCodeOffset + 3
        }
    }

    override fun packetFinished(isEndOfInput: Boolean) {
        if (isEndOfInput && sampleHasPicture && hasOutputFormat && sampleTimeUs != C.TIME_UNSET) {
            val size = (totalBytesWritten - samplePosition).toInt()
            if (size > 0) {
                val flags = if (sampleIsKeyframe) C.BUFFER_FLAG_KEY_FRAME else 0
                output.sampleMetadata(sampleTimeUs, flags, size, 0, null)
            }
            sampleHasPicture = false
        }
    }

    private fun emitFormatFromCsd() {
        val csdBytes = csdBuffer.data.copyOf(csdBuffer.length)
        val info = AvsTsSupport.parseSequenceHeader(csdBytes, csdBytes.size, mimeType)
        val width = info?.width ?: 1920
        val height = info?.height ?: 1080
        val par = info?.pixelWidthHeightRatio ?: 1f
        val fps = info?.frameRate ?: 25f
        if (fps > 1f) {
            frameDurationUs = (C.MICROS_PER_SECOND / fps).toLong()
        }
        val fmtBuilder = Format.Builder()
            .setId(formatId)
            .setContainerMimeType(MimeTypes.VIDEO_MP2T)
            .setSampleMimeType(mimeType)
            .setCodecs(info?.codecTag ?: "avs")
            .setWidth(width)
            .setHeight(height)
            .setPixelWidthHeightRatio(par)
            .setInitializationData(listOf(csdBytes))
        if (fps > 1f) {
            fmtBuilder.setFrameRate(fps)
        }
        val fmt = fmtBuilder.build()
        output.format(fmt)
        hasOutputFormat = true
        Log.i(
            "TvH-Diag",
            "AVS TS track ready: mime=$mimeType codec=${fmt.codecs} ${width}x${height} fps=$fps interlaced=${info?.interlaced} csd=${csdBytes.size}B",
        )
    }

    private class CsdBuffer(initialCapacity: Int) {
        var isFilling = false
        var length = 0
        var data = ByteArray(initialCapacity)

        fun reset() {
            isFilling = false
            length = 0
        }

        fun onStartCode(startCodeValue: Int, bytesAlreadyPassed: Int): Boolean {
            if (isFilling) {
                length = (length - bytesAlreadyPassed).coerceAtLeast(0)
                if (startCodeValue == START_I_PICTURE || startCodeValue == START_PB_PICTURE) {
                    isFilling = false
                    return length >= 12
                }
            } else if (startCodeValue == START_SEQUENCE) {
                length = 0
                isFilling = true
            }
            if (isFilling) {
                onData(START_CODE, 0, START_CODE.size)
            }
            return false
        }

        fun onData(newData: ByteArray, offset: Int, limit: Int) {
            if (!isFilling) return
            val readLength = limit - offset
            if (readLength <= 0 || length >= MAX_CSD_BYTES) return
            val copyLen = minOf(readLength, MAX_CSD_BYTES - length)
            if (data.size < length + copyLen) {
                data = data.copyOf(maxOf(data.size * 2, length + copyLen))
            }
            System.arraycopy(newData, offset, data, length, copyLen)
            length += copyLen
        }

        companion object {
            private val START_CODE = byteArrayOf(0, 0, 1)
            private const val MAX_CSD_BYTES = 2048
        }
    }

    companion object {
        private const val START_SEQUENCE = 0xB0
        private const val START_I_PICTURE = 0xB3
        private const val START_PB_PICTURE = 0xB6
    }
}

/**
 * Elementary stream reader for Chinese DRA (GB/T 22726) audio inside MPEG-TS PES packets.
 * Synchronizes on 0x7FFF, parses the 6-byte DRA frame header to determine exact frame byte length,
 * sample rate, and channel count, and emits cleanly framed audio/dra samples with PTS.
 */
@UnstableApi
class DraAudioReader(
    private val language: String?,
    private val roleFlags: Int,
) : ElementaryStreamReader {

    private var formatId: String? = null
    private lateinit var output: TrackOutput

    private val headerScratchBytes = ByteArray(HEADER_SIZE)
    private val headerScratch = ParsableByteArray(headerScratchBytes)
    private val parsedHeader = DraDecoder.FrameHeader()

    private var state = STATE_FINDING_SYNC
    private var bytesRead = 0
    private var lastByteWas7F = false
    private var frameSize = 0
    private var sampleDurationUs = 0L
    private var timeUs = C.TIME_UNSET

    private var currentSampleRate = Format.NO_VALUE
    private var currentChannelCount = Format.NO_VALUE

    override fun seek() {
        state = STATE_FINDING_SYNC
        bytesRead = 0
        lastByteWas7F = false
        frameSize = 0
        timeUs = C.TIME_UNSET
    }

    override fun createTracks(
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) {
        idGenerator.generateNewId()
        formatId = idGenerator.formatId
        output = extractorOutput.track(idGenerator.trackId, C.TRACK_TYPE_AUDIO)
    }

    override fun packetStarted(pesTimeUs: Long, flags: Int) {
        if (pesTimeUs != C.TIME_UNSET) {
            timeUs = pesTimeUs
        }
    }

    override fun consume(data: ParsableByteArray) {
        while (data.bytesLeft() > 0) {
            when (state) {
                STATE_FINDING_SYNC -> {
                    if (skipToNextSync(data)) {
                        state = STATE_READING_HEADER
                        headerScratchBytes[0] = 0x7F
                        headerScratchBytes[1] = 0xFF.toByte()
                        bytesRead = 2
                    }
                }
                STATE_READING_HEADER -> {
                    if (continueRead(data, headerScratchBytes, HEADER_SIZE)) {
                        if (parseAndEmitHeader()) {
                            headerScratch.position = 0
                            output.sampleData(headerScratch, HEADER_SIZE)
                            state = STATE_READING_SAMPLE
                        } else {
                            // False 0x7FFF sync: rescan remaining bytes [1..5] in headerScratchBytes
                            resyncInsideHeaderScratch()
                        }
                    }
                }
                STATE_READING_SAMPLE -> {
                    val bytesToRead = minOf(data.bytesLeft(), frameSize - bytesRead)
                    output.sampleData(data, bytesToRead)
                    bytesRead += bytesToRead
                    if (bytesRead == frameSize) {
                        if (timeUs != C.TIME_UNSET) {
                            output.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, frameSize, 0, null)
                            timeUs += sampleDurationUs
                        }
                        state = STATE_FINDING_SYNC
                        bytesRead = 0
                    }
                }
            }
        }
    }

    override fun packetFinished(isEndOfInput: Boolean) {
        // DRA frames are complete fixed-length units determined by header.numWord * 4
    }

    private fun skipToNextSync(pesBuffer: ParsableByteArray): Boolean {
        while (pesBuffer.bytesLeft() > 0) {
            if (!lastByteWas7F) {
                lastByteWas7F = pesBuffer.readUnsignedByte() == 0x7F
                continue
            }
            val secondByte = pesBuffer.readUnsignedByte()
            if (secondByte == 0xFF) {
                lastByteWas7F = false
                return true
            }
            lastByteWas7F = secondByte == 0x7F
        }
        return false
    }

    private fun continueRead(source: ParsableByteArray, target: ByteArray, targetLength: Int): Boolean {
        val bytesToRead = minOf(source.bytesLeft(), targetLength - bytesRead)
        source.readBytes(target, bytesRead, bytesToRead)
        bytesRead += bytesToRead
        return bytesRead == targetLength
    }

    private fun parseAndEmitHeader(): Boolean {
        if (!DraDecoder.parseHeader(headerScratchBytes, 0, HEADER_SIZE, parsedHeader)) {
            return false
        }
        val fsz = parsedHeader.frameSizeBytes
        if (fsz < HEADER_SIZE || fsz > MAX_FRAME_SIZE) {
            return false
        }
        val sr = parsedHeader.sampleRate
        val ch = parsedHeader.channelCount
        if (sr <= 0 || ch !in 1..DraDecoder.MAX_CHANNELS) {
            return false
        }
        frameSize = fsz
        sampleDurationUs = (DraDecoder.SAMPLES_PER_FRAME.toLong() * C.MICROS_PER_SECOND) / sr
        if (sr != currentSampleRate || ch != currentChannelCount) {
            currentSampleRate = sr
            currentChannelCount = ch
            val fmt = Format.Builder()
                .setId(formatId)
                .setContainerMimeType(MimeTypes.VIDEO_MP2T)
                .setSampleMimeType(AvsTsSupport.MIME_AUDIO_DRA)
                .setCodecs("dra1")
                .setChannelCount(ch)
                .setSampleRate(sr)
                .setLanguage(language)
                .setRoleFlags(roleFlags)
                .build()
            output.format(fmt)
            Log.i(
                "TvH-Diag",
                "DRA TS track ready: mime=${AvsTsSupport.MIME_AUDIO_DRA} sr=$sr ch=$ch frameSize=${fsz}B lang=$language",
            )
        }
        return true
    }

    private fun resyncInsideHeaderScratch() {
        for (i in 1 until HEADER_SIZE - 1) {
            if ((headerScratchBytes[i].toInt() and 0xFF) == 0x7F
                && (headerScratchBytes[i + 1].toInt() and 0xFF) == 0xFF
            ) {
                val remaining = HEADER_SIZE - i
                System.arraycopy(headerScratchBytes, i, headerScratchBytes, 0, remaining)
                bytesRead = remaining
                state = STATE_READING_HEADER
                return
            }
        }
        lastByteWas7F = (headerScratchBytes[HEADER_SIZE - 1].toInt() and 0xFF) == 0x7F
        bytesRead = 0
        state = STATE_FINDING_SYNC
    }

    companion object {
        private const val STATE_FINDING_SYNC = 0
        private const val STATE_READING_HEADER = 1
        private const val STATE_READING_SAMPLE = 2
        private const val HEADER_SIZE = 6
        private const val MAX_FRAME_SIZE = 32768
    }
}

/**
 * ExtractorsFactory that delegates to [DefaultExtractorsFactory] while replacing [TsExtractor]
 * with an AVS/AVS+/AVS2/AVS3-capable [TsExtractor].
 */
@UnstableApi
class BroadcastExtractorsFactory(
    private val tsPayloadFlags: Int,
) : ExtractorsFactory {
    private val delegate = DefaultExtractorsFactory().setTsExtractorFlags(tsPayloadFlags)
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcodingEnabled: Boolean = true

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        this.subtitleParserFactory = subtitleParserFactory
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Deprecated("Deprecated in Media3")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        this.transcodingEnabled = textTrackTranscodingEnabled
        @Suppress("DEPRECATION")
        delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> =
        patchExtractors(delegate.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        patchExtractors(delegate.createExtractors(uri, responseHeaders))

    private fun patchExtractors(extractors: Array<Extractor>): Array<Extractor> {
        for (i in extractors.indices) {
            if (extractors[i] is TsExtractor) {
                val tsFlags = if (transcodingEnabled) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
                extractors[i] = TsExtractor(
                    TsExtractor.MODE_SINGLE_PMT,
                    tsFlags,
                    subtitleParserFactory,
                    TimestampAdjuster(0L),
                    AvsTsPayloadReaderFactory(tsPayloadFlags),
                    TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
                )
            }
        }
        return extractors
    }
}

/**
 * HLS extractor factory wrapper so HLS .m3u8 playlists carrying AVS/AVS+/AVS2 MPEG-TS segments
 * also use [AvsTsPayloadReaderFactory].
 */
@UnstableApi
class BroadcastHlsExtractorFactory(
    private val tsPayloadFlags: Int,
) : HlsExtractorFactory {
    private val delegate = DefaultHlsExtractorFactory(tsPayloadFlags, true)
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var parseSubtitlesDuringExtraction: Boolean = true

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): HlsExtractorFactory {
        this.subtitleParserFactory = subtitleParserFactory
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean): HlsExtractorFactory {
        this.parseSubtitlesDuringExtraction = parseSubtitlesDuringExtraction
        delegate.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun getOutputTextFormat(sourceTextFormat: Format): Format =
        delegate.getOutputTextFormat(sourceTextFormat)

    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val lastPath = uri.lastPathSegment.orEmpty().lowercase()
        val isLikelyTs = lastPath.endsWith(".ts")
            || lastPath.endsWith(".m2ts")
            || (!lastPath.endsWith(".aac") && !lastPath.endsWith(".mp4") && !lastPath.endsWith(".m4s") && !lastPath.endsWith(".vtt"))
        if (isLikelyTs) {
            val tsFlags = if (parseSubtitlesDuringExtraction) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA
            val payloadFlags = tsPayloadFlags or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS or
                (if (!muxedCaptionFormats.isNullOrEmpty()) DefaultTsPayloadReaderFactory.FLAG_OVERRIDE_CAPTION_DESCRIPTORS else 0)
            val tsExtractor = TsExtractor(
                TsExtractor.MODE_HLS,
                tsFlags,
                subtitleParserFactory,
                timestampAdjuster,
                AvsTsPayloadReaderFactory(payloadFlags, muxedCaptionFormats.orEmpty()),
                TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
            )
            val sniffed = runCatching {
                tsExtractor.sniff(sniffingExtractorInput)
            }.getOrDefault(false)
            sniffingExtractorInput.resetPeekPosition()
            if (sniffed) {
                return BundledHlsMediaChunkExtractor(
                    tsExtractor,
                    format,
                    timestampAdjuster,
                )
            }
        }
        return delegate.createExtractor(
            uri,
            format,
            muxedCaptionFormats,
            timestampAdjuster,
            responseHeaders,
            sniffingExtractorInput,
            playerId,
        )
    }
}
