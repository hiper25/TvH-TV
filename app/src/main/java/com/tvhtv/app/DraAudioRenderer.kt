package com.tvhtv.app

import android.content.Context
import android.os.Handler
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer

@UnstableApi
class DraDecoderException : DecoderException {
    constructor(message: String) : super(message)
    constructor(message: String, cause: Throwable) : super(message, cause)
}

/**
 * Pure Java/Kotlin Media3 audio renderer for Chinese DRA (GB/T 22726 / SJ/T 11368) audio streams.
 * Decodes DRA frames directly to signed 16-bit interleaved PCM (1.0 / 2.0 / 5.1 SMPTE) via [DraDecoder]
 * without any NDK/native library dependency.
 */
@UnstableApi
class DraAudioRenderer(
    context: Context,
    eventHandler: Handler?,
    eventListener: AudioRendererEventListener?,
    audioSink: AudioSink,
) : DecoderAudioRenderer<DraMedia3Decoder>(eventHandler, eventListener, audioSink) {

    private val appContext = context.applicationContext

    override fun getName(): String = "DraAudioRenderer"

    override fun supportsFormatInternal(format: Format): Int {
        if (!AvsTsSupport.isDraMime(format.sampleMimeType)) {
            return C.FORMAT_UNSUPPORTED_TYPE
        }
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) {
            return C.FORMAT_UNSUPPORTED_DRM
        }
        val ch = format.channelCount.takeIf { it in 1..DraDecoder.MAX_CHANNELS } ?: 2
        val sr = format.sampleRate.takeIf { it > 0 } ?: 48_000
        val pcmFormat = Util.getPcmFormat(C.ENCODING_PCM_16BIT, ch, sr)
        if (!sinkSupportsFormat(pcmFormat)) {
            return C.FORMAT_UNSUPPORTED_SUBTYPE
        }
        return C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): DraMedia3Decoder {
        val tables = try {
            DraTables.getCached() ?: appContext.assets.open(DRA_TABLES_ASSET).use { stream ->
                DraTables.getOrLoad(stream)
            }
        } catch (t: Throwable) {
            throw DraDecoderException("Failed to load DRA lookup tables", t)
        }
        Log.i(
            "TvH-Diag",
            "DraAudioRenderer created pure-Java DRA->PCM decoder: mime=${format.sampleMimeType} sr=${format.sampleRate} ch=${format.channelCount}",
        )
        return DraMedia3Decoder(tables, format)
    }

    override fun getOutputFormat(decoder: DraMedia3Decoder): Format =
        Util.getPcmFormat(C.ENCODING_PCM_16BIT, decoder.channelCount, decoder.sampleRate)

    companion object {
        private const val DRA_TABLES_ASSET = "dra_tables.bin"
    }
}

@UnstableApi
class DraMedia3Decoder(
    tables: DraTables,
    initialFormat: Format,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DraDecoderException>(
    @Suppress("UNCHECKED_CAST")
    (arrayOfNulls<DecoderInputBuffer>(NUM_INPUT_BUFFERS) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST")
    (arrayOfNulls<SimpleDecoderOutputBuffer>(NUM_OUTPUT_BUFFERS) as Array<SimpleDecoderOutputBuffer>),
) {
    private val draDecoder = DraDecoder(tables)
    private var inScratch = ByteArray(INITIAL_INPUT_BUFFER_SIZE)
    private val pcmScratch = ByteArray(DraDecoder.SAMPLES_PER_FRAME * DraDecoder.MAX_CHANNELS * 2)

    @Volatile
    var sampleRate: Int = initialFormat.sampleRate.takeIf { it > 0 } ?: 48_000
        private set

    @Volatile
    var channelCount: Int = initialFormat.channelCount.takeIf { it in 1..DraDecoder.MAX_CHANNELS } ?: 2
        private set

    init {
        setInitialInputBufferSize(INITIAL_INPUT_BUFFER_SIZE)
    }

    override fun getName(): String = "PureJavaDraDecoder"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer { buffer -> releaseOutputBuffer(buffer) }

    override fun createUnexpectedDecodeException(error: Throwable): DraDecoderException =
        DraDecoderException("Unexpected DRA decode error", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): DraDecoderException? {
        if (reset) {
            draDecoder.reset()
        }
        val inputData = inputBuffer.data
        if (inputData == null || !inputData.hasRemaining()) {
            outputBuffer.shouldBeSkipped = true
            return null
        }

        val length = inputData.remaining()
        if (inScratch.size < length) {
            inScratch = ByteArray(maxOf(inScratch.size * 2, length))
        }
        inputData.get(inScratch, 0, length)

        val pcmBytes = draDecoder.decodeFrame(
            inScratch,
            0,
            length,
            pcmScratch,
            0,
            /* smpte51Order = */ true,
        )
        if (pcmBytes <= 0) {
            // Skip corrupted broadcast packet gracefully without breaking live playback
            outputBuffer.shouldBeSkipped = true
            return null
        }

        val decodedSr = draDecoder.sampleRate
        val decodedCh = draDecoder.channelCount
        if (decodedSr > 0) sampleRate = decodedSr
        if (decodedCh in 1..DraDecoder.MAX_CHANNELS) channelCount = decodedCh

        val outBuf = outputBuffer.init(inputBuffer.timeUs, pcmBytes)
        outBuf.put(pcmScratch, 0, pcmBytes)
        outBuf.position(0)
        outBuf.limit(pcmBytes)
        return null
    }

    companion object {
        private const val NUM_INPUT_BUFFERS = 16
        private const val NUM_OUTPUT_BUFFERS = 16
        private const val INITIAL_INPUT_BUFFER_SIZE = 4096
    }
}
