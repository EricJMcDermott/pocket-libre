package org.pocketlibre.android.asr

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.pocketlibre.core.transcript.MonoResampler
import org.pocketlibre.core.transcript.PcmFile
import org.pocketlibre.core.transcript.PeakMeter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

fun interface AudioDecoder {
    /** Decodes [source] as it goes, writing 16 kHz mono to [pcm] if given. Returns the waveform peaks. */
    suspend fun decode(source: File, pcm: File?, onProgress: suspend (Float) -> Unit): ByteArray
}

class MediaDecoder : AudioDecoder {
    override suspend fun decode(source: File, pcm: File?, onProgress: suspend (Float) -> Unit): ByteArray {
        val part = pcm?.let { File(it.path + ".part") }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var out: OutputStream? = null
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: throw IOException("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            out = part?.outputStream()?.buffered(1 shl 16)
            val sink = PcmSink(out)
            val info = MediaCodec.BufferInfo()
            var fed = false
            var finished = false
            var reported = 0L
            var idle = 0
            while (!finished) {
                currentCoroutineContext().ensureActive()
                if (!fed) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o >= 0) {
                    idle = 0
                    if (info.size > 0) sink.accept(codec.getOutputBuffer(o)!!, info, codec.getOutputFormat(o))
                    codec.releaseOutputBuffer(o, false)
                    finished = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (durationUs > 0 && info.presentationTimeUs - reported > 5_000_000) {
                        reported = info.presentationTimeUs
                        onProgress((reported.toFloat() / durationUs).coerceIn(0f, 1f))
                    }
                } else if (++idle > 2_000) {
                    throw IOException("the decoder stopped answering")
                }
            }
            val peaks = sink.finish()
            out?.close()
            out = null
            if (part != null && !part.renameTo(pcm)) throw IOException("could not store decoded audio")
            return peaks
        } catch (e: MediaCodec.CodecException) {
            throw IOException("the audio could not be decoded", e)
        } catch (e: IllegalStateException) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw IOException("the audio could not be decoded", e)
        } finally {
            runCatching { out?.close() }
            part?.delete()
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    private class PcmSink(private val out: OutputStream?) {
        private val peaks = PeakMeter()
        private var resampler: MonoResampler? = null
        private var rate = 0
        private var channels = 0

        fun accept(buffer: ByteBuffer, info: MediaCodec.BufferInfo, format: MediaFormat) {
            val r = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val c = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (resampler == null || r != rate || c != channels) {
                resampler?.finish()
                rate = r
                channels = c
                resampler = MonoResampler(r, c, ::write)
            }
            buffer.position(info.offset).limit(info.offset + info.size)
            buffer.order(ByteOrder.nativeOrder())
            val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            resampler!!.accept(shorts(buffer, encoding))
        }

        private fun shorts(buffer: ByteBuffer, encoding: Int): ShortBuffer = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> buffer.asShortBuffer()
            AudioFormat.ENCODING_PCM_FLOAT -> buffer.asFloatBuffer().let { f ->
                ShortBuffer.wrap(ShortArray(f.remaining()) { (f.get() * 32767f).toInt().coerceIn(-32768, 32767).toShort() })
            }
            AudioFormat.ENCODING_PCM_8BIT -> ShortBuffer.wrap(ShortArray(buffer.remaining()) { (((buffer.get().toInt() and 0xFF) - 128) shl 8).toShort() })
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> ShortBuffer.wrap(
                ShortArray(buffer.remaining() / 3) { buffer.get(); ((buffer.get().toInt() and 0xFF) or (buffer.get().toInt() shl 8)).toShort() },
            )
            AudioFormat.ENCODING_PCM_32BIT -> buffer.asIntBuffer().let { b -> ShortBuffer.wrap(ShortArray(b.remaining()) { (b.get() shr 16).toShort() }) }
            else -> throw IOException("unsupported sample format $encoding")
        }

        private fun write(samples: ShortArray, n: Int) {
            peaks.accept(samples, n)
            if (out == null) return
            val bytes = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) bytes.putShort(samples[i])
            out.write(bytes.array())
        }

        fun finish(): ByteArray {
            resampler?.finish()
            return peaks.finish()
        }
    }
}

/** Reads plain 16 kHz mono WAV without the platform codecs; used where those don't exist, in unit tests. */
internal class WavDecoder : AudioDecoder {
    override suspend fun decode(source: File, pcm: File?, onProgress: suspend (Float) -> Unit): ByteArray {
        val bytes = source.readBytes()
        val data = bytes.copyOfRange(44, bytes.size - (bytes.size - 44) % 2)
        pcm?.writeBytes(data)
        val shorts = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val meter = PeakMeter()
        val samples = ShortArray(shorts.remaining()).also { shorts.get(it) }
        check(samples.size >= PcmFile.SAMPLE_RATE / 100)
        meter.accept(samples, samples.size)
        return meter.finish()
    }
}
