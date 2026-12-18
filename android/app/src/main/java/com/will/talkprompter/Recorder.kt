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
 * - stop() 을 부르면 즉시 종료하고 지금까지 녹음한 것을 넘김 (manual = true)
 * - 첫 입력 소스가 완전한 무음(0)만 주면 다른 소스로 바꿔 다시 연다
 *   (다른 앱 — 예: 음성 비서 — 이 마이크를 잡고 있으면 무음만 들어오는 경우가 있음)
 * 녹음은 메모리에만 있고 파일로 저장하지 않는다.
 */
class Recorder(
    private val silenceMs: Long,
    private val maxMs: Long,
    private val noSpeechMs: Long,
    private val minThreshold: Double
) {
    data class Info(
        val hadSpeech: Boolean,
        val manual: Boolean,
        val peak: Int,          // 최대 음량 (RMS)
        val threshold: Int,     // 말소리로 본 기준
        val source: String,     // 실제로 쓴 입력 소스
        val silent: Boolean     // 처음부터 끝까지 완전한 0 (마이크를 못 받음)
    ) {
        fun describe() = "최대 음량 $peak / 기준 $threshold · 입력 $source" + if (silent) " · 완전 무음" else ""
    }

    interface Listener {
        fun onLevel(level: Float, speaking: Boolean)          // 0..1
        fun onFinished(wav: ByteArray, info: Info)
        fun onError(message: String)
    }

    companion object {
        const val RATE = 16000
        private const val FRAME = 480 // 30ms
        private val SOURCES = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION to "VOICE_RECOGNITION",
            MediaRecorder.AudioSource.MIC to "MIC",
            MediaRecorder.AudioSource.VOICE_COMMUNICATION to "VOICE_COMMUNICATION",
            MediaRecorder.AudioSource.DEFAULT to "DEFAULT"
        )
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var cancelled = false
    @Volatile private var manual = false
    private var thread: Thread? = null

    /** 지난번에 소리가 들어온 소스부터 쓴다 */
    @Volatile private var preferred = 0

    val isRunning get() = running

    @SuppressLint("MissingPermission")
    private fun open(index: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return try {
            val r = AudioRecord(
                SOURCES[index].first, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf, FRAME * 2 * 8)
            )
            if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
        } catch (e: Exception) {
            null
        }
    }

    fun start(listener: Listener) {
        if (running) return
        running = true
        cancelled = false
        manual = false
        thread = Thread {
            var idx = preferred
            var rec: AudioRecord? = open(idx)
            var tries = 0
            while (rec == null && tries < SOURCES.size - 1) {
                idx = (idx + 1) % SOURCES.size; tries++
                rec = open(idx)
            }
            if (rec == null) {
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
            var firstVoiceAt = -1L
            var peak = 0.0
            var anyNonZero = false
            var threshold = minThreshold
            var switched = 0
            var cur: AudioRecord = rec
            try {
                cur.startRecording()
                while (running) {
                    val n = cur.read(frame, 0, FRAME)
                    if (n <= 0) continue
                    bytes.clear()
                    var sum = 0.0
                    for (i in 0 until n) {
                        val s = frame[i]
                        if (s.toInt() != 0) anyNonZero = true
                        bytes.putShort(s)
                        sum += s.toDouble() * s.toDouble()
                    }
                    pcm.write(bytes.array(), 0, n * 2)
                    elapsed += n * 1000L / RATE
                    val rms = sqrt(sum / n)
                    if (rms > peak) peak = rms

                    // 0.6초 동안 완전 무음이면 다른 입력 소스로 바꿔 본다
                    if (!anyNonZero && elapsed >= 600 && switched < SOURCES.size - 1) {
                        runCatching { cur.stop() }
                        cur.release()
                        var next: AudioRecord? = null
                        while (next == null && switched < SOURCES.size - 1) {
                            idx = (idx + 1) % SOURCES.size; switched++
                            next = open(idx)
                        }
                        if (next == null) {
                            running = false
                            main.post { if (!cancelled) listener.onError("마이크에서 소리가 들어오지 않습니다 (모든 입력 소스가 무음).") }
                            return@Thread
                        }
                        cur = next
                        cur.startRecording()
                        pcm.reset(); elapsed = 0; floor = 0.0; floorFrames = 0; peak = 0.0; firstVoiceAt = -1L
                        continue
                    }

                    if (elapsed <= 300) {
                        floor += rms; floorFrames++
                    } else {
                        val base = if (floorFrames > 0) floor / floorFrames else 100.0
                        threshold = max(base * 2.0, minThreshold)
                        if (rms > threshold) {
                            if (!hadSpeech) firstVoiceAt = elapsed
                            speaking = true; hadSpeech = true; lastVoiceAt = elapsed
                        } else if (speaking && elapsed - lastVoiceAt > 250) {
                            speaking = false
                        }
                        if (hadSpeech && elapsed - lastVoiceAt > silenceMs) break
                        if (!hadSpeech && elapsed > noSpeechMs) break
                    }
                    if (elapsed > maxMs) break
                    val level = (rms / 4000.0).coerceIn(0.0, 1.0).toFloat()
                    val sp = speaking
                    main.post { if (!cancelled) listener.onLevel(level, sp) }
                }
            } catch (e: Exception) {
                running = false
                runCatching { cur.stop() }
                cur.release()
                main.post { if (!cancelled) listener.onError("녹음 오류: ${e.message}") }
                return@Thread
            }
            running = false
            runCatching { cur.stop() }
            cur.release()
            if (anyNonZero) preferred = idx
            if (cancelled) return@Thread
            // 말소리 앞뒤의 조용한 구간을 잘라 업로드 크기를 줄인다
            var raw = pcm.toByteArray()
            if (hadSpeech && firstVoiceAt >= 0) {
                val bytesPerMs = RATE * 2 / 1000
                val from = ((firstVoiceAt - 400).coerceAtLeast(0L) * bytesPerMs).toInt().coerceIn(0, raw.size) and 1.inv()
                val to = ((lastVoiceAt + 500) * bytesPerMs).toInt().coerceIn(from, raw.size) and 1.inv()
                if (to - from > bytesPerMs * 300) raw = raw.copyOfRange(from, to)
            }
            val wav = toWav(raw)
            val info = Info(hadSpeech, manual, peak.toInt(), threshold.toInt(), SOURCES[idx].second, !anyNonZero)
            main.post { if (!cancelled) listener.onFinished(wav, info) }
        }.also { it.start() }
    }

    /** 지금까지 녹음한 것으로 끝냄 (onFinished 호출됨) */
    fun stop() { manual = true; running = false }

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
