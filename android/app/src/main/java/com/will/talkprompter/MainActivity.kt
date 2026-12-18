package com.will.talkprompter

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Rokid Glasses 용 일본어 대화 프롬프터.
 *
 * 흐름: 탭 → 상대 말 녹음 → Gemini (받아쓰기·번역·답변 후보) → 후보 선택 → 내가 말함 → 탭 → 다음 상대 말 …
 *
 * 조작 (오른쪽 터치패드)
 *  (길게 누르기는 Rokid 시스템이 'Hi Rokid' 비서로 가져가므로 쓰지 않는다)
 *  대기    : 스와이프=항목 고르기(상대 말 듣기 / 내가 먼저 말하기 / 상황), 탭=실행, 더블탭=메뉴
 *  듣는 중 : 탭=끝내고 보내기, 더블탭=취소
 *  결과    : 스와이프=다른 답변, 탭=이 답변으로 말하기, 더블탭=메뉴(★ 저장 포함)
 *  말하기  : 탭=상대 답 듣기, 뒤로 스와이프=답변 다시 고르기, 더블탭=메뉴(★ 저장 포함)
 *  즐겨찾기: 스와이프=넘기기, 탭=닫기, 더블탭=메뉴(삭제 포함)
 */
class MainActivity : Activity() {

    private enum class State { IDLE, LISTENING, THINKING, RESULT, SAY, FAVS, MESSAGE }

    private lateinit var baseDir: File
    private lateinit var cfg: Config
    private lateinit var favs: FavoriteStore
    private lateinit var recorder: Recorder
    private val handler = Handler(Looper.getMainLooper())

    private var state = State.IDLE
    private var mode = Mode.PARTNER
    private var situation = Situation.GENERAL
    private val history = mutableListOf<Turn>()
    private var result: TalkResult? = null
    private var resultMode = Mode.PARTNER
    private var sel = 0
    private var chosen: Reply? = null
    private var favIdx = 0
    private var message = ""
    private var afterMessage = State.IDLE
    private var level = 0f
    private var speaking = false
    private var requestGen = 0
    private var lastKey = "-"
    private var lastMic = ""
    private var toast = ""

    private var menuOpen = false
    private var menuSel = 0
    private var idleSel = 0

    // ---------- 화면 요소 ----------
    private lateinit var status: TextView
    private lateinit var top1: TextView
    private lateinit var top2: TextView
    private lateinit var note: TextView
    private lateinit var label: TextView
    private lateinit var big: TextView
    private lateinit var mid: TextView
    private lateinit var small: TextView
    private lateinit var hint: TextView
    private lateinit var debug: TextView
    private lateinit var gestures: GestureDetector

    private val green = Color.rgb(0, 255, 102)
    private val dim = Color.rgb(0, 150, 60)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        baseDir = getExternalFilesDir(null) ?: filesDir
        cfg = Config.load(File(baseDir, "config.json"))
        favs = FavoriteStore(File(baseDir, "favorites.json"))
        recorder = Recorder(cfg.silenceMs, cfg.maxRecordMs, cfg.noSpeechTimeoutMs, cfg.micThreshold.toDouble())
        situation = runCatching {
            Situation.valueOf(prefs().getString("situation", Situation.GENERAL.name)!!)
        }.getOrDefault(Situation.GENERAL)

        buildUi()
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean { lastKey = "tap"; onTap(); return true }
            override fun onDoubleTap(e: MotionEvent): Boolean { lastKey = "double tap"; onDouble(); return true }
            override fun onLongPress(e: MotionEvent) { lastKey = "long"; onLong() }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val horizontal = abs(vx) >= abs(vy)
                val forward = if (horizontal) vx < 0 else vy < 0
                lastKey = "fling ${if (horizontal) "x" else "y"}=${(if (horizontal) vx else vy).toInt()}"
                if (forward xor cfg.swipeInvert) onNext() else onPrev()
                return true
            }
        })

        if (!hasMic()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
        render()
    }

    private fun prefs() = getSharedPreferences("talk", MODE_PRIVATE)
    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // ---------- 화면 ----------

    private fun px(fraction: Float): Float = resources.displayMetrics.widthPixels.toFloat() * fraction * cfg.textScale

    private fun tv(sizeFrac: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(sizeFrac))
        setLineSpacing(0f, 1.06f)
        gravity = Gravity.START
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)   // 검정 = 투명 (waveguide)
            val pad = px(0.035f).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        status = tv(0.034f, dim)
        top1 = tv(0.052f, green, bold = true).apply { textLocale = Locale.JAPAN }
        top2 = tv(0.042f, dim)
        note = tv(0.036f, green)
        label = tv(0.034f, dim)
        big = tv(0.064f, green, bold = true).apply { textLocale = Locale.JAPAN }
        mid = tv(0.046f, green)
        small = tv(0.040f, dim)
        hint = tv(0.031f, dim)
        debug = tv(0.028f, dim)
        val gap = { h: Float -> View(this).apply { layoutParams = LinearLayout.LayoutParams(1, px(h).toInt()) } }
        root.addView(status)
        root.addView(gap(0.012f))
        root.addView(top1)
        root.addView(top2)
        root.addView(note)
        root.addView(gap(0.018f))
        root.addView(label)
        root.addView(big)
        root.addView(gap(0.006f))
        root.addView(mid)
        root.addView(small)
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(hint)
        root.addView(debug)
        setContentView(root)
    }

    private fun set(v: TextView, text: String) {
        v.text = text
        v.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun clearAll() {
        listOf(top1, top2, note, label, big, mid, small, hint).forEach { set(it, "") }
        big.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(0.064f))
        top1.textLocale = Locale.JAPAN
    }

    private fun turns() = history.count { it.role == "나" }

    private fun render() {
        clearAll()
        val talk = if (history.isEmpty()) "" else "  ·  대화 ${turns()}턴"
        status.text = "[${situation.label}]$talk" + if (toast.isNotEmpty()) "  ·  $toast" else ""
        debug.text = "입력: $lastKey" + if (lastMic.isNotEmpty()) "  ·  마이크: $lastMic" else ""
        debug.visibility = if (cfg.showKeyDebug) View.VISIBLE else View.GONE

        if (menuOpen) { renderMenu(); return }

        when (state) {
            State.IDLE -> {
                if (cfg.apiKey.isBlank()) {
                    set(big, "API 키가 없습니다")
                    set(mid, "PC에서 tools/set_key.sh 로 키를 넣어 주세요")
                    set(hint, "config.json 의 apiKey")
                    return
                }
                if (!hasMic()) {
                    set(big, "마이크 권한이 필요합니다")
                    set(mid, "adb shell pm grant com.will.talkprompter android.permission.RECORD_AUDIO")
                    return
                }
                history.lastOrNull()?.let { set(top2, "마지막 — ${it.role}: ${it.text}") }
                val items = idleItems()
                idleSel = idleSel.coerceIn(0, items.lastIndex)
                set(label, "무엇을 할까요?")
                set(big, items[idleSel])
                set(mid, items.mapIndexed { i, t -> if (i == idleSel) "●" else "○" }.joinToString(" "))
                set(small, when (idleSel) {
                    0 -> "상대(직원 등)의 일본어를 듣고 답변을 보여줍니다"
                    1 -> "한국어로 말하면 일본어 표현을 알려줍니다"
                    else -> "탭할 때마다 상황이 바뀝니다"
                })
                set(hint, "스와이프: 고르기  ·  탭: 실행  ·  더블탭: 메뉴")
            }
            State.LISTENING -> {
                val bars = (level * 10).toInt().coerceIn(0, 10)
                set(label, if (mode == Mode.PARTNER) "상대 말을 듣는 중" else "한국어로 하고 싶은 말을 하세요")
                set(big, (if (speaking) "● " else "○ ") + "▮".repeat(bars) + "▯".repeat(10 - bars))
                set(mid, if (mode == Mode.PARTNER) "말이 끝나면 자동으로 보냅니다" else "예: 신주쿠역 가는 법 물어봐 줘")
                set(hint, "탭: 지금 보내기  ·  더블탭: 취소")
            }
            State.THINKING -> {
                val sec = (SystemClock.uptimeMillis() - thinkingSince) / 1000
                set(label, "${sec}초")
                set(big, "생각 중…")
                set(mid, if (mode == Mode.PARTNER) "받아쓰기 · 번역 · 답변 만드는 중" else "일본어 표현 만드는 중")
                set(hint, "더블탭: 취소")
            }
            State.RESULT -> renderResult()
            State.SAY -> renderSay()
            State.FAVS -> renderFavs()
            State.MESSAGE -> {
                set(big, message)
                set(hint, "탭: 계속")
            }
        }
    }

    private fun renderHeard(r: TalkResult, m: Mode) {
        if (m == Mode.PARTNER) {
            set(top1, r.heardJa.ifEmpty { "(알아듣지 못함)" })
            set(top2, r.heardKo)
        } else {
            top1.textLocale = Locale.KOREA
            set(top1, "나: " + r.heardKo.ifEmpty { "(알아듣지 못함)" })
            set(top2, if (r.replies.isEmpty()) r.heardJa else "")
        }
        if (r.note.isNotEmpty()) set(note, "※ " + r.note)
    }

    private fun renderResult() {
        val r = result ?: run { state = State.IDLE; render(); return }
        renderHeard(r, resultMode)
        if (r.replies.isEmpty()) {
            set(big, "답변 후보가 없습니다")
            set(hint, "탭: 다시 듣기  ·  더블탭: 메뉴")
            return
        }
        val rep = r.replies[sel.coerceIn(0, r.replies.lastIndex)]
        val star = if (favs.contains(rep)) "  ★" else ""
        val what = if (resultMode == Mode.PARTNER) "답변" else "표현"
        set(label, "$what ${sel + 1}/${r.replies.size}$star")
        set(big, rep.ja)
        set(mid, rep.hangul)
        set(small, rep.ko)
        set(hint, "탭: 이걸로 말하기  ·  스와이프: 다른 $what  ·  더블탭: 메뉴/★")
    }

    private fun renderSay() {
        val rep = chosen ?: run { state = State.IDLE; render(); return }
        history.lastOrNull { it.role == "상대" }?.let { set(top2, "상대: ${it.text}") }
        val star = if (favs.contains(rep)) "  ★" else ""
        set(label, "말해 보세요$star")
        set(big, rep.ja)
        big.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(0.078f))
        set(mid, rep.hangul)
        set(small, rep.ko)
        set(hint, "탭: 상대 답 듣기  ·  뒤로 스와이프: 다시 고르기  ·  더블탭: 메뉴/★")
    }

    private fun renderFavs() {
        if (favs.items.isEmpty()) { state = State.IDLE; render(); return }
        favIdx = favIdx.coerceIn(0, favs.items.lastIndex)
        val f = favs.items[favIdx]
        set(label, "즐겨찾기 ${favIdx + 1}/${favs.items.size}  ·  ${f.situation}")
        set(big, f.reply.ja)
        set(mid, f.reply.hangul)
        set(small, f.reply.ko)
        set(hint, "스와이프: 넘기기  ·  탭: 닫기  ·  더블탭: 메뉴(삭제)")
    }

    private fun idleItems(): List<String> = listOf(
        "상대 말 듣기",
        "내가 먼저 말하기 (한국어)",
        "상황: ${situation.label}"
    )

    /** 지금 화면에서 ★ 대상이 되는 답변 */
    private fun currentReply(): Reply? = when (state) {
        State.RESULT -> result?.replies?.getOrNull(sel)
        State.SAY -> chosen
        else -> null
    }

    private fun menuEntries(): List<Pair<String, () -> Unit>> {
        val list = mutableListOf<Pair<String, () -> Unit>>()
        currentReply()?.let { r ->
            list.add((if (favs.contains(r)) "☆ 이 답변 즐겨찾기 해제" else "★ 이 답변 즐겨찾기 저장") to {
                menuOpen = false; toggleFav(r)
            })
        }
        if (state == State.FAVS && favs.items.isNotEmpty()) {
            list.add("이 즐겨찾기 삭제" to {
                menuOpen = false
                favs.removeAt(favIdx)
                if (favs.items.isEmpty()) { state = backState(); flash("즐겨찾기 비었음") } else flash("삭제됨")
            })
        }
        list.add("상대 말 듣기" to { menuOpen = false; startListening(Mode.PARTNER) })
        list.add("내가 먼저 말하기 (한국어)" to { menuOpen = false; startListening(Mode.SELF) })
        list.add("상황: ${situation.label}  ▸" to { setSituation(situation.next()); render() })
        list.add("즐겨찾기 (${favs.items.size})" to {
            menuOpen = false
            if (favs.items.isEmpty()) showMessage("즐겨찾기가 없습니다.\n답변 화면에서 더블탭 → ★ 저장", backState())
            else { favIdx = 0; state = State.FAVS; render() }
        })
        list.add("대화 새로 시작" to {
            menuOpen = false
            history.clear(); result = null; chosen = null
            state = State.IDLE
            flash("새 대화")
        })
        list.add("메뉴 닫기" to { menuOpen = false; render() })
        list.add("앱 종료" to { finish() })
        return list
    }

    private fun renderMenu() {
        val items = menuEntries().map { it.first }
        menuSel = menuSel.coerceIn(0, items.lastIndex)
        top1.textLocale = Locale.KOREA
        set(label, "메뉴")
        // 작은 화면이라 선택 항목 주변 5줄만 보여줌
        val from = (menuSel - 2).coerceIn(0, (items.size - 5).coerceAtLeast(0))
        set(top1, items.withIndex().drop(from).take(5)
            .joinToString("\n") { (i, t) -> (if (i == menuSel) "▶ " else "   ") + t })
        set(hint, "스와이프: 이동  ·  탭: 선택  ·  더블탭: 닫기")
    }

    private fun flash(text: String) {
        toast = text
        render()
        handler.removeCallbacks(clearToast)
        handler.postDelayed(clearToast, 1800)
    }

    private val clearToast = Runnable { toast = ""; render() }

    private fun showMessage(text: String, then: State = State.IDLE) {
        message = text
        afterMessage = then
        state = State.MESSAGE
        render()
    }

    // ---------- 동작 ----------

    private fun startListening(m: Mode) {
        if (cfg.apiKey.isBlank()) { state = State.IDLE; render(); return }
        if (!hasMic()) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            state = State.IDLE; render(); return
        }
        mode = m
        level = 0f
        speaking = false
        state = State.LISTENING
        render()
        recorder.start(object : Recorder.Listener {
            override fun onLevel(level: Float, speaking: Boolean) {
                if (state != State.LISTENING) return
                this@MainActivity.level = level
                this@MainActivity.speaking = speaking
                render()
            }

            override fun onFinished(wav: ByteArray, info: Recorder.Info) {
                if (state != State.LISTENING) return
                lastMic = info.describe()
                when {
                    info.silent -> showMessage(
                        "마이크에 소리가 전혀 들어오지 않습니다.\n" +
                            "다른 앱(Hi Rokid 비서 등)이 마이크를 쓰는 중일 수 있어요.\n${info.describe()}", backState())
                    info.hadSpeech || (info.manual && info.peak > 60) -> send(wav)
                    else -> showMessage(
                        "말소리를 듣지 못했어요.\n${info.describe()}\n" +
                            "음량이 기준보다 작으면 config 의 micThreshold 를 낮추세요.", backState())
                }
            }

            override fun onError(message: String) {
                showMessage(message, backState())
            }
        })
    }

    /** 듣기를 취소/실패했을 때 돌아갈 화면 */
    private fun backState(): State = when {
        chosen != null && history.lastOrNull()?.role == "나" -> State.SAY
        result != null -> State.RESULT
        else -> State.IDLE
    }

    private var thinkingSince = 0L
    private val tick = object : Runnable {
        override fun run() {
            if (state == State.THINKING && !menuOpen) { render(); handler.postDelayed(this, 1000) }
        }
    }

    private fun send(wav: ByteArray) {
        state = State.THINKING
        thinkingSince = SystemClock.uptimeMillis()
        render()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        val gen = ++requestGen
        val m = mode
        val sit = situation
        val hist = history.toList()
        val c = cfg
        Thread {
            try {
                val r = Gemini.ask(c, m, sit, hist, wav)
                handler.post { if (gen == requestGen) onResult(r, m) }
            } catch (e: TalkException) {
                handler.post { if (gen == requestGen) showMessage(e.message ?: "오류", backState()) }
            } catch (e: Exception) {
                handler.post { if (gen == requestGen) showMessage("오류: ${e.javaClass.simpleName} ${e.message ?: ""}".take(140), backState()) }
            }
        }.start()
    }

    private fun onResult(r: TalkResult, m: Mode) {
        if (!r.clear && r.replies.isEmpty()) {
            showMessage("잘 알아듣지 못했어요.\n탭한 뒤 다시 시도해 주세요.", backState())
            return
        }
        if (m == Mode.PARTNER && r.clear && r.heardJa.isNotEmpty()) addTurn(Turn("상대", r.heardJa))
        result = r
        resultMode = m
        sel = 0
        chosen = null
        state = State.RESULT
        render()
    }

    private fun addTurn(t: Turn) {
        history.add(t)
        while (history.size > 24) history.removeAt(0)
    }

    private fun choose() {
        val r = result ?: return
        if (r.replies.isEmpty()) return
        val rep = r.replies[sel.coerceIn(0, r.replies.lastIndex)]
        chosen = rep
        addTurn(Turn("나", rep.ja))
        state = State.SAY
        render()
    }

    private fun unchoose() {
        val c = chosen
        if (c != null && history.lastOrNull()?.let { it.role == "나" && it.text == c.ja } == true) {
            history.removeAt(history.lastIndex)
        }
        chosen = null
        state = State.RESULT
        render()
    }

    private fun toggleFav(r: Reply) {
        flash(if (favs.toggle(r, situation)) "★ 저장" else "☆ 삭제")
    }

    private fun setSituation(s: Situation) {
        situation = s
        prefs().edit().putString("situation", s.name).apply()
    }

    private fun cancelWork() {
        if (recorder.isRunning) recorder.cancel()
        requestGen++
    }

    // ---------- 입력 해석 ----------

    private fun onTap() {
        if (menuOpen) { menuSelect(); return }
        when (state) {
            State.IDLE -> when (idleSel) {
                0 -> startListening(Mode.PARTNER)
                1 -> startListening(Mode.SELF)
                else -> { setSituation(situation.next()); render() }
            }
            State.LISTENING -> recorder.stop()
            State.THINKING -> {}
            State.RESULT -> if (result?.replies.isNullOrEmpty()) startListening(resultMode) else choose()
            State.SAY -> startListening(Mode.PARTNER)
            State.FAVS -> { state = backState(); render() }
            State.MESSAGE -> { state = afterMessage; render() }
        }
    }

    private fun onNext() = move(1)
    private fun onPrev() = move(-1)

    private fun move(d: Int) {
        if (menuOpen) {
            val n = menuEntries().size
            menuSel = (menuSel + d + n) % n
            render(); return
        }
        when (state) {
            State.IDLE -> {
                val n = idleItems().size
                idleSel = (idleSel + d + n) % n
                render()
            }
            State.RESULT -> {
                val n = result?.replies?.size ?: 0
                if (n > 0) { sel = (sel + d + n) % n; render() }
            }
            State.SAY -> if (d < 0) unchoose()
            State.FAVS -> {
                val n = favs.items.size
                if (n > 0) { favIdx = (favIdx + d + n) % n; render() }
            }
            else -> {}
        }
    }

    /** Rokid 에서는 보통 시스템이 가져가지만, 들어오면 더블탭과 같게 처리 */
    private fun onLong() {
        when (state) {
            State.LISTENING -> recorder.stop()
            State.THINKING -> {}
            else -> onDouble()
        }
    }

    private fun onDouble() {
        when (state) {
            State.LISTENING, State.THINKING -> { cancelWork(); state = backState(); flash("취소됨") }
            else -> { menuOpen = !menuOpen; menuSel = 0; render() }
        }
    }

    private fun menuSelect() {
        val e = menuEntries()
        e.getOrNull(menuSel.coerceIn(0, e.lastIndex))?.second?.invoke()
    }

    // ---------- 하드웨어 입력 (JLPT Glass 와 동일한 매핑) ----------

    private var centerDownAt = 0L
    private var lastCenterUp = 0L
    private var pendingTap: Runnable? = null

    private fun isCenter(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_SPACE ||
        keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || keyCode == KeyEvent.KEYCODE_HEADSETHOOK

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        lastKey = "key ${KeyEvent.keyCodeToString(keyCode)}($keyCode)"
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_NAVIGATE_NEXT,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (event.repeatCount == 0) { if (cfg.swipeInvert) onPrev() else onNext() }
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_NAVIGATE_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (event.repeatCount == 0) { if (cfg.swipeInvert) onNext() else onPrev() }
                return true
            }
            KeyEvent.KEYCODE_MENU -> { onDouble(); return true }
        }
        if (isCenter(keyCode)) {
            if (event.repeatCount == 0) centerDownAt = SystemClock.uptimeMillis()
            return true
        }
        render()
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isCenter(keyCode)) {
            val now = SystemClock.uptimeMillis()
            when {
                now - centerDownAt > 700 -> onLong()
                now - lastCenterUp < 350 -> {           // 두 번 눌림
                    pendingTap?.let { handler.removeCallbacks(it) }; pendingTap = null
                    lastCenterUp = 0L
                    onDouble()
                    return true
                }
                else -> {                               // 한 번 눌림 → 잠시 기다렸다가 탭 처리
                    val r = Runnable { pendingTap = null; onTap() }
                    pendingTap = r
                    handler.postDelayed(r, 350)
                }
            }
            lastCenterUp = now
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            menuOpen -> { menuOpen = false; render() }
            state == State.LISTENING || state == State.THINKING -> { cancelWork(); state = backState(); render() }
            state == State.SAY -> unchoose()
            state == State.FAVS || state == State.MESSAGE -> { state = backState(); render() }
            else -> super.onBackPressed()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        gestures.onTouchEvent(ev)
        return true
    }

    private var lastScrollAt = 0L

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_SCROLL) {
            val v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val h = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
            val d = if (abs(h) > abs(v)) h else v
            lastKey = "scroll h=$h v=$v"
            if (SystemClock.uptimeMillis() - lastScrollAt > 400 && d != 0f) {
                lastScrollAt = SystemClock.uptimeMillis()
                if ((d < 0) xor cfg.swipeInvert) onNext() else onPrev()
            } else render()
            return true
        }
        gestures.onTouchEvent(ev)
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun onPause() {
        super.onPause()
        if (state == State.LISTENING) { cancelWork(); state = backState() }
    }

    override fun onDestroy() {
        cancelWork()
        super.onDestroy()
    }
}
