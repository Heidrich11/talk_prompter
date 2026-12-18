package com.will.talkprompter

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 누가 말한 내용을 듣는지 */
enum class Mode { PARTNER, SELF }

/** 상황 프리셋 — hint 는 Gemini 에 넘기는 설명 */
enum class Situation(val label: String, val hint: String) {
    GENERAL("일반", "일본 여행 중 일반적인 대화"),
    STATION("역·교통", "역, 지하철, 버스, 택시 등 교통 이용. 승강장, 노선, 환승, 표, IC카드 관련 대화"),
    FOOD("식당·카페", "식당이나 카페. 자리 안내, 주문, 추천 메뉴, 알레르기, 계산 관련 대화"),
    HOTEL("호텔", "호텔 체크인/체크아웃, 짐 보관, 시설, 요청사항 관련 대화"),
    SHOP("쇼핑", "가게나 백화점. 사이즈, 재고, 가격, 면세, 결제 수단, 포장 관련 대화"),
    SIGHT("관광지", "관광지, 신사, 절, 박물관. 입장료, 운영 시간, 사진, 길 안내 관련 대화");

    fun next(): Situation = values()[(ordinal + 1) % values().size]
}

data class Reply(val ja: String, val hangul: String, val ko: String) {
    fun toJson(): JSONObject = JSONObject().put("ja", ja).put("hangul", hangul).put("ko", ko)

    companion object {
        fun from(o: JSONObject) = Reply(
            o.optString("ja").trim(), o.optString("hangul").trim(), o.optString("ko").trim()
        )
    }
}

/** 대화 기록 한 줄. role = "상대" 또는 "나" */
data class Turn(val role: String, val text: String)

data class TalkResult(
    val clear: Boolean,
    val heardJa: String,
    val heardKo: String,
    val note: String,
    val replies: List<Reply>
)

data class Favorite(val reply: Reply, val situation: String)

/** 안경의 /sdcard/Android/data/com.will.talkprompter/files/config.json */
data class Config(
    val apiKey: String = "",
    val model: String = "gemini-3.6-flash",
    val replyCount: Int = 3,
    val silenceMs: Long = 1200,        // 말이 끝났다고 보는 침묵 길이
    val maxRecordMs: Long = 20000,     // 최대 녹음 길이
    val noSpeechTimeoutMs: Long = 8000, // 이 시간 동안 말소리가 없으면 취소
    val micThreshold: Int = 250,       // 이 음량(RMS)보다 커야 말소리로 봄. 마이크가 작으면 낮추기
    val textScale: Float = 1.0f,
    val swipeInvert: Boolean = false,
    val showKeyDebug: Boolean = true,
    val requestTimeoutMs: Int = 60000,
    val thinking: String = "low"       // Gemini 생각 단계: "off"(설정 안 보냄) / "minimal" / "low"
) {
    fun toJson(): String = JSONObject().apply {
        put("apiKey", apiKey); put("model", model); put("replyCount", replyCount)
        put("silenceMs", silenceMs); put("maxRecordMs", maxRecordMs)
        put("noSpeechTimeoutMs", noSpeechTimeoutMs); put("micThreshold", micThreshold)
        put("textScale", textScale.toDouble())
        put("swipeInvert", swipeInvert); put("showKeyDebug", showKeyDebug)
        put("requestTimeoutMs", requestTimeoutMs); put("thinking", thinking)
    }.toString(2)

    companion object {
        fun load(file: File): Config {
            val d = Config()
            if (!file.exists()) {
                runCatching { file.parentFile?.mkdirs(); file.writeText(d.toJson()) }
                return d
            }
            return runCatching {
                val o = JSONObject(file.readText())
                Config(
                    apiKey = o.optString("apiKey", d.apiKey).trim(),
                    model = o.optString("model", d.model).trim().ifEmpty { d.model },
                    replyCount = o.optInt("replyCount", d.replyCount).coerceIn(2, 3),
                    silenceMs = o.optLong("silenceMs", d.silenceMs).coerceIn(500, 5000),
                    maxRecordMs = o.optLong("maxRecordMs", d.maxRecordMs).coerceIn(3000, 60000),
                    noSpeechTimeoutMs = o.optLong("noSpeechTimeoutMs", d.noSpeechTimeoutMs).coerceIn(2000, 30000),
                    micThreshold = o.optInt("micThreshold", d.micThreshold).coerceIn(30, 5000),
                    textScale = o.optDouble("textScale", d.textScale.toDouble()).toFloat().coerceIn(0.6f, 2f),
                    swipeInvert = o.optBoolean("swipeInvert", d.swipeInvert),
                    showKeyDebug = o.optBoolean("showKeyDebug", d.showKeyDebug),
                    requestTimeoutMs = o.optInt("requestTimeoutMs", d.requestTimeoutMs).coerceIn(5000, 180000),
                    thinking = o.optString("thinking", d.thinking).trim().lowercase()
                )
            }.getOrDefault(d)
        }
    }
}

/** 즐겨찾기 — files/favorites.json */
class FavoriteStore(private val file: File) {
    val items = mutableListOf<Favorite>()

    init {
        runCatching {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    items.add(Favorite(Reply.from(o), o.optString("situation")))
                }
            }
        }
    }

    fun contains(r: Reply) = items.any { it.reply.ja == r.ja }

    /** 있으면 지우고 없으면 추가. 추가되면 true */
    fun toggle(r: Reply, situation: Situation): Boolean {
        val idx = items.indexOfFirst { it.reply.ja == r.ja }
        val added = if (idx >= 0) { items.removeAt(idx); false } else { items.add(0, Favorite(r, situation.label)); true }
        save()
        return added
    }

    fun removeAt(i: Int) {
        if (i in items.indices) { items.removeAt(i); save() }
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach { arr.put(it.reply.toJson().put("situation", it.situation)) }
        runCatching { file.writeText(arr.toString(2)) }
    }
}
