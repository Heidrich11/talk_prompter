package com.will.talkprompter

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class TalkException(message: String) : Exception(message)

/**
 * Gemini API 호출 한 번으로 받아쓰기 + 번역 + 답변 후보를 받아온다.
 * 음성은 WAV 를 base64 로 인라인 전송하고, 응답은 JSON 스키마로 강제한다.
 */
object Gemini {

    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/"

    private val HANGUL_RULES = """
        한글 발음 표기 규칙: 일본어 발음을 한국인이 그대로 소리 내어 읽을 수 있게 한글로 적는다.
        ん은 앞 글자의 ㄴ받침, っ은 앞 글자의 ㅅ받침, 장음은 '-'로 적는다. 띄어쓰기는 일본어 어절 단위로 한다.
        예: ありがとうございます → 아리가토- 고자이마스 / 切符 → 킷푸 / 新宿駅 → 신쥬쿠에키
    """.trimIndent()

    private val SYSTEM = """
        너는 일본을 여행하는 한국인(이하 '나')을 돕는 대화 프롬프터다. 나는 일본어 초급~중급이다.
        결과는 스마트 글래스의 작은 화면에 표시되므로 모든 문장은 짧고 쉬워야 한다.
        답변 후보 규칙:
        - 정중한 です・ます체, 한 문장 또는 짧은 두 문장, 일본어 30자 이내
        - JLPT N4~N3 수준의 쉬운 어휘
        - 후보끼리 의도가 겹치지 않게 한다 (예: 이해·감사 / 추가 질문 / 확인·되묻기)
        - 대화 기록과 상황에 자연스럽게 이어지게 한다
        {HANGUL}
        번역(ko)은 자연스러운 한국어로, 짧게 쓴다.
        note 는 꼭 알아야 할 핵심 정보(숫자, 장소, 노선, 금액 등)나 문화 팁이 있을 때만 한국어 한 줄로 쓰고, 없으면 빈 문자열.
    """.trimIndent().replace("{HANGUL}", HANGUL_RULES)

    private fun schema(): JSONObject {
        fun str() = JSONObject().put("type", "STRING")
        val reply = JSONObject().put("type", "OBJECT")
            .put("properties", JSONObject().put("ja", str()).put("hangul", str()).put("ko", str()))
            .put("required", JSONArray().put("ja").put("hangul").put("ko"))
        return JSONObject().put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("clear", JSONObject().put("type", "BOOLEAN"))
                .put("heard_ja", str())
                .put("heard_ko", str())
                .put("note", str())
                .put("replies", JSONObject().put("type", "ARRAY").put("items", reply)))
            .put("required", JSONArray().put("clear").put("heard_ja").put("heard_ko").put("note").put("replies"))
    }

    private fun historyText(history: List<Turn>): String =
        if (history.isEmpty()) "(아직 없음)"
        else history.takeLast(12).joinToString("\n") { "${it.role}: ${it.text}" }

    private fun instruction(mode: Mode, situation: Situation, history: List<Turn>, count: Int): String {
        val common = "상황: ${situation.hint}\n지금까지의 대화:\n${historyText(history)}"
        val task = when (mode) {
            Mode.PARTNER -> """
                첨부한 음성은 대화 상대(일본인 직원, 현지인 등)가 나에게 한 말이다.
                1. heard_ja: 상대의 말을 일본어로 정확히 받아쓴다. 한자는 일반적인 표기를 쓴다.
                2. heard_ko: heard_ja 를 자연스러운 한국어로 번역한다.
                3. replies: 내가 이어서 할 만한 답변 후보 {N}개 (ja, hangul, ko).
                4. note: 상대 말 중 꼭 기억할 핵심 정보가 있으면 한 줄로.
                음성이 일본어가 아니거나 잡음뿐이라 알아들을 수 없으면 clear=false 로 하고,
                replies 에는 다시 말해 달라고 부탁하는 표현을 넣는다 (예: すみません、もう一度お願いします).
            """.trimIndent()
            Mode.SELF -> """
                첨부한 음성은 내가 한국어로 '일본어로 이렇게 말하고 싶다'고 말한 것이다.
                1. heard_ko: 내가 한 한국어 말을 그대로 받아쓴다.
                2. heard_ja: 그 의도를 가장 자연스럽고 정중한 일본어 한 문장으로.
                3. replies: 같은 의도를 일본어로 말하는 방법 {N}개 (ja, hangul, ko). 가장 쉽고 짧은 것을 첫 번째로.
                   ko 에는 그 일본어 문장의 한국어 뜻을 쓴다.
                4. note: 말할 때 주의할 점(예: 존댓말, 손짓, 문화 팁)이 있으면 한 줄로, 없으면 빈 문자열.
                음성을 알아들을 수 없으면 clear=false 로 하고 replies 는 빈 배열로 둔다.
            """.trimIndent()
        }
        return common + "\n\n" + task.replace("{N}", count.toString())
    }

    private fun thinkingConfig(cfg: Config): JSONObject? {
        val m = cfg.model.lowercase()
        return when {
            cfg.thinking == "off" -> null
            m.contains("gemini-2.5") -> JSONObject().put("thinkingBudget", if (m.contains("pro")) 128 else 0)
            m.contains("gemini-2") || m.contains("gemini-1") -> null
            else -> JSONObject().put("thinkingLevel", if (cfg.thinking == "minimal") "minimal" else "low")
        }
    }

    /** 네트워크 호출 — 메인 스레드에서 부르지 말 것 */
    fun ask(cfg: Config, mode: Mode, situation: Situation, history: List<Turn>, wav: ByteArray): TalkResult {
        if (cfg.apiKey.isBlank()) throw TalkException("API 키가 없습니다. config.json 의 apiKey 를 설정하세요.")
        val tc = thinkingConfig(cfg)
        return try {
            askOnce(cfg, mode, situation, history, wav, tc)
        } catch (e: TalkException) {
            // 모델이 thinking 설정을 모르면 설정 없이 한 번 더
            if (tc != null && e.message?.contains("400") == true && e.message?.contains("hink", ignoreCase = true) == true)
                askOnce(cfg, mode, situation, history, wav, null)
            else throw e
        }
    }

    private fun askOnce(
        cfg: Config, mode: Mode, situation: Situation, history: List<Turn>, wav: ByteArray, tc: JSONObject?
    ): TalkResult {

        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM))))
            .put("contents", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("parts", JSONArray()
                    .put(JSONObject().put("text", instruction(mode, situation, history, cfg.replyCount)))
                    .put(JSONObject().put("inlineData", JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", Base64.encodeToString(wav, Base64.NO_WRAP)))))))
            .put("generationConfig", JSONObject()
                .put("temperature", 0.4)
                .put("responseMimeType", "application/json")
                .put("responseSchema", schema())
                .also { g -> if (tc != null) g.put("thinkingConfig", tc) })

        val url = URL(ENDPOINT + URLEncoder.encode(cfg.model, "UTF-8") + ":generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10000
            readTimeout = cfg.requestTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", cfg.apiKey)
        }
        val t0 = System.currentTimeMillis()
        var tUp = -1L
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        try {
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }
            tUp = System.currentTimeMillis() - t0
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(text).getJSONObject("error").optString("message") }.getOrNull()
                throw TalkException(
                    when (code) {
                        400 -> "요청 오류(400): ${msg?.take(160) ?: ""}"
                        401, 403 -> "API 키를 확인하세요 ($code)"
                        404 -> "모델 '${cfg.model}' 을 찾을 수 없습니다. config.json 의 model 을 확인하세요."
                        429 -> "무료 사용 한도에 걸렸습니다. 잠시 후 다시 시도하세요."
                        else -> "서버 오류($code): ${msg?.take(120) ?: ""}"
                    }
                )
            }
            return parse(text)
        } catch (e: TalkException) {
            throw e
        } catch (e: SocketTimeoutException) {
            val kb = payload.size / 1024
            throw TalkException(
                if (tUp < 0) "업로드가 끝나지 않았습니다 (${kb}KB). 핫스팟 신호를 확인하세요."
                else "응답이 ${cfg.requestTimeoutMs / 1000}초 안에 오지 않았습니다.\n업로드 ${kb}KB ${"%.1f".format(tUp / 1000.0)}초 · 모델 ${cfg.model}"
            )
        } catch (e: UnknownHostException) {
            throw TalkException("인터넷에 연결되어 있지 않습니다 (Wi-Fi/핫스팟 확인)")
        } catch (e: IOException) {
            throw TalkException("네트워크 오류: ${e.javaClass.simpleName} ${e.message ?: ""}".take(140))
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(raw: String): TalkResult {
        val root = JSONObject(raw)
        val cands = root.optJSONArray("candidates")
        if (cands == null || cands.length() == 0) {
            val reason = root.optJSONObject("promptFeedback")?.optString("blockReason") ?: ""
            throw TalkException("응답이 비어 있습니다 $reason".trim())
        }
        val parts = cands.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
            ?: throw TalkException("응답 형식 오류")
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought", false)) continue
            sb.append(p.optString("text"))
        }
        val json = sb.toString().trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val o = runCatching { JSONObject(json) }.getOrElse { throw TalkException("응답을 해석하지 못했습니다") }
        val arr = o.optJSONArray("replies") ?: JSONArray()
        val replies = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { Reply.from(it) }?.takeIf { it.ja.isNotEmpty() }
        }
        return TalkResult(
            clear = o.optBoolean("clear", true),
            heardJa = o.optString("heard_ja").trim(),
            heardKo = o.optString("heard_ko").trim(),
            note = o.optString("note").trim(),
            replies = replies
        )
    }
}
