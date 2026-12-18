package com.will.talkprompter

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 마이크 녹음 + 간단한 음성 구간 감지(VAD).
 * - 처음 0.3초로 주변 소음 수준을 잡고, 그보다 충분히 큰 소리가 나면 '말 시작'
 * - 말이 시작된 뒤 silenceMs 동안 조용하면 자동 종료
 * - stop() 을 부르면 즉시 종료하고 지금까지 녹음한 것을 넘김
 * 녹음은 메모리에만 있고 파일로 저장하지 않는다.
 */
class Recorder(
    private val silenceMs: Long,
    private val maxMs: Long,
    private val noSpeechMs: Long
) {
    interface Listener {
        fun onLevel(level: Float, speaking: Boolean)          // 0..1
        fun onFinished(wav: ByteArray, hadSpeech: Boolean)
        fun onError(message: String)
    }

    companion object {
        const val RATE = 16000
        private const val FRAME = 480 // 30ms
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var cancelled = false
    private var thread: Thread? = null

    val isRunning get() = running

    @SuppressLint("MissingPermission")
    fun start(listener: Listener) {
        if (running) return
        running = true
        cancelled = false
        thread = Thread {
            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, FRAME * 2 * 8)
                )
            } catch (e: Exception) {
                running = false
                main.post { listener.onError("마이크를 열 수 없습니다: ${e.message}") }
                return@Thread
            }
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                running = false
                main.post { listener.onError("마이크를 열 수 없습니다. 마이크 권한을 확인하세요.") }
                return@Thread
            }

            val pcm = ByteArrayOutputStream()
            val frame = ShortArray(FRAME)
            val bytes = ByteBuffer.allocate(FRAME * 2).order(ByteOrder.LITTLE_ENDIAN)
            var elapsed = 0L
            var floor = 0.0
            var floorFrames = 0
            var speaking = false
            var hadSpeech = false
            var lastVoiceAt = 0L
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(frame, 0, FRAME)
                    if (n <= 0) continue
                    bytes.clear()
                    var sum = 0.0
                    for (i in 0 until n) {
                        bytes.putShort(frame[i])
                        sum += frame[i].toDouble() * frame[i].toDouble()
                    }
                    pcm.write(bytes.array(), 0, n * 2)
                    elapsed += n * 1000L / RATE
                    val rms = sqrt(sum / n)

                    if (elapsed <= 300) {
                        floor += rms; floorFrames++
                    } else {
                        val base = if (floorFrames > 0) floor / floorFrames else 200.0
                        val threshold = max(base * 2.5, 500.0)
                        if (rms > threshold) {
                            speaking = true; hadSpeech = true; lastVoiceAt = elapsed
                        } else if (speaking && elapsed - lastVoiceAt > 250) {
                            speaking = false
                        }
                        if (hadSpeech && elapsed - lastVoiceAt > silenceMs) break
                        if (!hadSpeech && elapsed > noSpeechMs) break
                    }
                    if (elapsed > maxMs) break
                    val level = (rms / 6000.0).coerceIn(0.0, 1.0).toFloat()
                    val sp = speaking
                    main.post { if (!cancelled) listener.onLevel(level, sp) }
                }
            } catch (e: Exception) {
                running = false
                runCatching { rec.stop() }
                rec.release()
                main.post { if (!cancelled) listener.onError("녹음 오류: ${e.message}") }
                return@Thread
            }
            running = false
            runCatching { rec.stop() }
            rec.release()
            if (cancelled) return@Thread
            val wav = toWav(pcm.toByteArray())
            val had = hadSpeech
            main.post { if (!cancelled) listener.onFinished(wav, had) }
        }.also { it.start() }
    }

    /** 지금까지 녹음한 것으로 끝냄 (onFinished 호출됨) */
    fun stop() { running = false }

    /** 결과 없이 취소 */
    fun cancel() { cancelled = true; running = false }

    private fun toWav(pcm: ByteArray): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + pcm.size); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1.toShort()); h.putShort(1.toShort())
        h.putInt(RATE); h.putInt(RATE * 2); h.putShort(2.toShort()); h.putShort(16.toShort())
        h.put("data".toByteArray()); h.putInt(pcm.size)
        return h.array() + pcm
    }
}
