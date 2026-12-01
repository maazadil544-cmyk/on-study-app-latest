package com.example.data.util

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Reliable PCM16 mono WAV recorder built on AudioRecord.
 *
 * Key safeguards against OEM "beep + silence" bugs:
 * 1. Uses AudioSource.MIC (primary bottom mic) first instead of VOICE_RECOGNITION, avoiding
 *    OEM DSP beamformer/VAD gating and startup chimes.
 * 2. Avoids hardware NoiseSuppressor / AutomaticGainControl AudioEffects that oscillate or mute
 *    speech on MediaTek/Qualcomm HALs; uses clean pure-Kotlin DC-blocking & smart gain instead.
 * 3. Captures at hardware-native 44100/48000 Hz with exact anti-aliased decimation to 22050/16000 Hz,
 *    using ShortArray reads for guaranteed 16-bit sample alignment.
 * 4. Drops the first 300ms hardware ADC settle / UI tap transient and verifies sustained voice energy.
 */
class VoiceAudioRecorder {

    companion object {
        private const val TAG = "VoiceAudioRecorder"
        private const val BITS_PER_SAMPLE = 16
        private const val CHANNELS = 1
        private const val WAV_HEADER_SIZE = 44
        private const val INITIAL_SETTLE_SKIP_MS = 300
        private const val SILENT_PEAK_THRESHOLD = 180
        private const val MIN_ACTIVE_SPEECH_CHUNKS = 4
        private const val TARGET_NORMALIZED_PEAK = 18000.0
        private const val MAX_SOFTWARE_GAIN = 8.0
    }

    data class RecordingResult(
        val file: File,
        val durationSeconds: Int,
        val hadAudibleSpeech: Boolean
    )

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude

    @Volatile
    private var isRecordingActive = false

    private var audioRecord: AudioRecord? = null
    private var writerJob: Job? = null
    private var outputFile: File? = null
    private var captureSampleRate: Int = 44100
    private var outputSampleRate: Int = 22050
    private var decimationFactor: Int = 2
    private var startTimeMs: Long = 0L

    @Volatile
    private var maxObservedPeak: Int = 0

    @Volatile
    private var activeSpeechChunks: Int = 0

    @Volatile
    private var totalPcmBytesWritten: Long = 0L

    @SuppressLint("MissingPermission")
    fun start(targetFile: File, scope: CoroutineScope): Boolean {
        if (isRecordingActive) return false

        val created = createAudioRecordWithFallback() ?: return false
        val (record, actualCaptureRate, bufferBytes) = created

        val factor = when (actualCaptureRate) {
            48000 -> 3 // exact 16000 Hz
            44100 -> 2 // exact 22050 Hz
            else -> 1
        }
        captureSampleRate = actualCaptureRate
        decimationFactor = factor
        outputSampleRate = actualCaptureRate / factor

        outputFile = targetFile
        maxObservedPeak = 0
        activeSpeechChunks = 0
        totalPcmBytesWritten = 0L
        _amplitude.value = 0f

        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { record.release() }
                return false
            }

            audioRecord = record
            isRecordingActive = true
            startTimeMs = System.currentTimeMillis()

            writerJob = scope.launch(Dispatchers.IO) {
                writePcmStreamToWav(
                    record = record,
                    file = targetFile,
                    captureRate = actualCaptureRate,
                    outRate = outputSampleRate,
                    decimation = factor,
                    bufferBytes = bufferBytes
                )
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AudioRecord: ${e.message}", e)
            releaseInternal()
            runCatching { targetFile.delete() }
            return false
        }
    }

    suspend fun stopAndFinalize(): RecordingResult? {
        if (!isRecordingActive) return null
        isRecordingActive = false

        runCatching { audioRecord?.stop() }
        writerJob?.join()
        writerJob = null

        val file = outputFile
        val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(1)
        val outRate = outputSampleRate

        releaseInternal()
        outputFile = null
        _amplitude.value = 0f

        if (file == null || !file.exists() || totalPcmBytesWritten <= 0L) {
            runCatching { file?.delete() }
            return null
        }

        val postResult = withContext(Dispatchers.IO) {
            val pcmBytes = totalPcmBytesWritten
            val stats = normalizeAndFadeWavFile(file, outRate, pcmBytes)
            patchWavHeaderSizes(file, outRate, pcmBytes)
            stats
        }

        val effectivePeak = maxOf(maxObservedPeak, postResult.peakBeforeGain)
        val effectiveChunks = maxOf(activeSpeechChunks, postResult.activeChunks)
        val hadSpeech = effectivePeak >= SILENT_PEAK_THRESHOLD && effectiveChunks >= MIN_ACTIVE_SPEECH_CHUNKS

        val audioDurationSec = (totalPcmBytesWritten / (outRate * CHANNELS * (BITS_PER_SAMPLE / 8)).toFloat())
            .toInt()
            .coerceAtLeast(1)
            .coerceAtMost(elapsedSec.coerceAtLeast(1))

        return RecordingResult(
            file = file,
            durationSeconds = audioDurationSec,
            hadAudibleSpeech = hadSpeech
        )
    }

    fun cancel() {
        isRecordingActive = false
        runCatching { audioRecord?.stop() }
        writerJob?.cancel()
        writerJob = null
        releaseInternal()
        runCatching { outputFile?.delete() }
        outputFile = null
        _amplitude.value = 0f
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(): Triple<AudioRecord, Int, Int>? {
        val sampleRates = intArrayOf(44100, 48000, 16000)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        )

        for (rate in sampleRates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val bufferBytes = (minBuf * 2).coerceAtLeast(8192)

            for (source in sources) {
                try {
                    val rec = AudioRecord(
                        source,
                        rate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferBytes
                    )
                    if (rec.state == AudioRecord.STATE_INITIALIZED) {
                        val actualRate = rec.sampleRate.takeIf { it > 0 } ?: rate
                        Log.i(TAG, "AudioRecord initialized: source=$source, rate=$actualRate, buf=$bufferBytes")
                        return Triple(rec, actualRate, bufferBytes)
                    } else {
                        rec.release()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord init failed (rate=$rate, source=$source): ${e.message}")
                }
            }
        }
        return null
    }

    private suspend fun writePcmStreamToWav(
        record: AudioRecord,
        file: File,
        captureRate: Int,
        outRate: Int,
        decimation: Int,
        bufferBytes: Int
    ) {
        // Choose a read size aligned to decimation factor so downsampling has no drift
        val baseShorts = (bufferBytes / 2).coerceIn(1024, 3072)
        val alignedShorts = (baseShorts / decimation).coerceAtLeast(256) * decimation
        val readBuffer = ShortArray(alignedShorts)
        val outByteBuffer = ByteArray((alignedShorts / decimation + 4) * 2)

        val skipSamplesTarget = (captureRate * INITIAL_SETTLE_SKIP_MS) / 1000
        var samplesSkipped = 0

        // 1-pole DC-blocking high-pass filter state (~25Hz cutoff at output sample rate)
        var prevInput = 0.0
        var prevOutput = 0.0
        val dcAlpha = 0.993

        // 20ms chunk speech detector state
        val chunkTargetSamples = (outRate / 50).coerceAtLeast(160)
        var chunkSumSq = 0.0
        var chunkPeak = 0
        var chunkCount = 0

        // Carry-over accumulator if a readCount isn't an exact multiple of decimation
        var decAccum = 0L
        var decCount = 0

        try {
            BufferedOutputStream(FileOutputStream(file), 8192).use { bos ->
                bos.write(buildWavHeader(outRate, 0L))

                while (isRecordingActive && currentCoroutineContext().isActive) {
                    val readCount = record.read(readBuffer, 0, readBuffer.size)
                    if (readCount <= 0) continue

                    var startIdx = 0
                    if (samplesSkipped < skipSamplesTarget) {
                        val remainingSkip = skipSamplesTarget - samplesSkipped
                        if (readCount <= remainingSkip) {
                            samplesSkipped += readCount
                            continue
                        } else {
                            samplesSkipped += remainingSkip
                            startIdx = remainingSkip
                        }
                    }

                    var outBytesIdx = 0
                    for (i in startIdx until readCount) {
                        decAccum += readBuffer[i].toLong()
                        decCount++
                        if (decCount == decimation) {
                            val rawSample = (decAccum / decimation).toDouble()
                            decAccum = 0L
                            decCount = 0

                            // DC-offset blocking filter eliminates startup thump & DC bias
                            val filtered = rawSample - prevInput + dcAlpha * prevOutput
                            prevInput = rawSample
                            prevOutput = filtered

                            val clamped = filtered.roundToInt().coerceIn(-32767, 32767)
                            outByteBuffer[outBytesIdx++] = (clamped and 0xFF).toByte()
                            outByteBuffer[outBytesIdx++] = ((clamped shr 8) and 0xFF).toByte()

                            val absVal = abs(clamped)
                            if (absVal > maxObservedPeak) maxObservedPeak = absVal
                            if (absVal > chunkPeak) chunkPeak = absVal
                            chunkSumSq += clamped.toDouble() * clamped.toDouble()
                            chunkCount++

                            if (chunkCount >= chunkTargetSamples) {
                                val rms = sqrt(chunkSumSq / chunkCount)
                                // Perceptual scaling so normal conversational voice clearly moves bars
                                _amplitude.value = sqrt((rms / 3200.0).coerceIn(0.0, 1.0)).toFloat()
                                if (chunkPeak >= SILENT_PEAK_THRESHOLD || rms >= 75.0) {
                                    activeSpeechChunks++
                                }
                                chunkSumSq = 0.0
                                chunkPeak = 0
                                chunkCount = 0
                            }
                        }
                    }

                    if (outBytesIdx > 0) {
                        bos.write(outByteBuffer, 0, outBytesIdx)
                        totalPcmBytesWritten += outBytesIdx
                    }
                }
                bos.flush()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error writing PCM audio stream: ${e.message}", e)
        }
    }

    private data class PostProcessStats(
        val peakBeforeGain: Int,
        val activeChunks: Int
    )

    private fun normalizeAndFadeWavFile(
        file: File,
        sampleRate: Int,
        pcmBytes: Long
    ): PostProcessStats {
        if (pcmBytes < 4L || pcmBytes > 6L * 1024L * 1024L) {
            return PostProcessStats(maxObservedPeak, activeSpeechChunks)
        }
        return try {
            val totalSamples = (pcmBytes / 2L).toInt()
            val rawBytes = ByteArray(totalSamples * 2)
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(WAV_HEADER_SIZE.toLong())
                raf.readFully(rawBytes)

                val samples = DoubleArray(totalSamples)
                var sum = 0.0
                for (i in 0 until totalSamples) {
                    val lo = rawBytes[i * 2].toInt() and 0xFF
                    val hi = rawBytes[i * 2 + 1].toInt()
                    val s = ((hi shl 8) or lo).toDouble()
                    samples[i] = s
                    sum += s
                }

                val mean = sum / totalSamples
                val fadeSamples = ((sampleRate * 20) / 1000).coerceAtMost(totalSamples / 4)

                var peak = 0
                var activeChunks = 0
                var activeSumSq = 0.0
                var activeSamplesCount = 0L
                val chunkSize = (sampleRate / 50).coerceAtLeast(160)
                var cPeak = 0
                var cSumSq = 0.0
                var cCount = 0

                for (i in 0 until totalSamples) {
                    var v = samples[i] - mean
                    if (fadeSamples > 0) {
                        if (i < fadeSamples) {
                            v *= i.toDouble() / fadeSamples
                        } else if (i >= totalSamples - fadeSamples) {
                            v *= (totalSamples - 1 - i).toDouble() / fadeSamples
                        }
                    }
                    samples[i] = v

                    val absV = abs(v).roundToInt()
                    if (absV > peak) peak = absV
                    if (absV > cPeak) cPeak = absV
                    cSumSq += v * v
                    cCount++
                    if (cCount >= chunkSize) {
                        val rms = sqrt(cSumSq / cCount)
                        if (cPeak >= SILENT_PEAK_THRESHOLD || rms >= 75.0) {
                            activeChunks++
                            activeSumSq += cSumSq
                            activeSamplesCount += cCount
                        }
                        cPeak = 0
                        cSumSq = 0.0
                        cCount = 0
                    }
                }

                val activeRms = if (activeSamplesCount > 0L) {
                    sqrt(activeSumSq / activeSamplesCount)
                } else {
                    0.0
                }

                // Boost quiet microphone capture based on active speech RMS so Gemini hears soft Urdu/English clearly
                val gain = when {
                    peak < SILENT_PEAK_THRESHOLD || activeRms < 35.0 -> 1.0
                    activeRms < 4200.0 -> (4200.0 / activeRms).coerceIn(1.0, MAX_SOFTWARE_GAIN)
                    else -> 1.0
                }

                if (gain > 1.05 || fadeSamples > 0 || abs(mean) > 8.0) {
                    for (i in 0 until totalSamples) {
                        val boosted = samples[i] * gain
                        val limited = when {
                            boosted > 28000.0 -> 28000.0 + (boosted - 28000.0) * 0.25
                            boosted < -28000.0 -> -28000.0 + (boosted + 28000.0) * 0.25
                            else -> boosted
                        }
                        val normalized = limited.roundToInt().coerceIn(-32767, 32767)
                        rawBytes[i * 2] = (normalized and 0xFF).toByte()
                        rawBytes[i * 2 + 1] = ((normalized shr 8) and 0xFF).toByte()
                    }
                    raf.seek(WAV_HEADER_SIZE.toLong())
                    raf.write(rawBytes)
                }

                PostProcessStats(peakBeforeGain = peak, activeChunks = activeChunks)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Post-process normalization skipped: ${e.message}")
            PostProcessStats(maxObservedPeak, activeSpeechChunks)
        }
    }

    private fun patchWavHeaderSizes(file: File, sampleRate: Int, pcmDataSize: Long) {
        try {
            val header = buildWavHeader(sampleRate, pcmDataSize)
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0L)
                raf.write(header)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed patching WAV header: ${e.message}", e)
        }
    }

    private fun buildWavHeader(sampleRate: Int, pcmDataSize: Long): ByteArray {
        val totalDataLen = pcmDataSize + (WAV_HEADER_SIZE - 8)
        val byteRate = sampleRate.toLong() * CHANNELS * BITS_PER_SAMPLE / 8L
        val blockAlign = (CHANNELS * BITS_PER_SAMPLE / 8).toShort()

        val header = ByteArray(WAV_HEADER_SIZE)
        header[0] = 'R'.code.toByte()
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        writeIntLE(header, 4, totalDataLen.toInt())
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte()
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        writeIntLE(header, 16, 16)
        writeShortLE(header, 20, 1)
        writeShortLE(header, 22, CHANNELS.toShort())
        writeIntLE(header, 24, sampleRate)
        writeIntLE(header, 28, byteRate.toInt())
        writeShortLE(header, 32, blockAlign)
        writeShortLE(header, 34, BITS_PER_SAMPLE.toShort())
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        writeIntLE(header, 40, pcmDataSize.toInt())
        return header
    }

    private fun writeIntLE(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(out: ByteArray, offset: Int, value: Short) {
        val v = value.toInt()
        out[offset] = (v and 0xFF).toByte()
        out[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun releaseInternal() {
        runCatching { audioRecord?.release() }
        audioRecord = null
    }
}
