package com.davidleeds.spectrumvideo

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val o = Options()
    private lateinit var preview: PreviewView
    private lateinit var player: PreviewPlayer
    private lateinit var previewBtn: Button
    private lateinit var controls: LinearLayout
    private lateinit var audioLabel: TextView
    private lateinit var imageLabel: TextView
    private lateinit var lyricLabel: TextView
    private lateinit var posSeek: SeekBar
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var renderBtn: Button
    private lateinit var cancelBtn: Button
    private lateinit var t0Edit: EditText
    private lateinit var t1Edit: EditText
    private lateinit var barsSeek: SeekBar
    private lateinit var cbBars: CheckBox
    private lateinit var sizeSpinner: Spinner
    private lateinit var cbVu: CheckBox
    private lateinit var cbSpk: CheckBox

    private var audioUri: Uri? = null
    private var imageUri: Uri? = null
    private var lyrUri: Uri? = null
    private var lyrMode = 0
    private var nudgeTarget = 0
    private var nudgeStep = 8f
    @Volatile private var cancelFlag = false
    @Volatile private var running = false

    private val REQ_AUDIO = 1
    private val REQ_IMAGE = 2
    private val REQ_LYRIC = 3

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashReporter()
        try {
            initUi()
        } catch (t: Throwable) {
            showCrash(android.util.Log.getStackTraceString(t))
            return
        }
        showSavedCrash()
    }

    private fun installCrashReporter() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { th, e ->
            try {
                getSharedPreferences("svm", MODE_PRIVATE).edit().putString("crash", android.util.Log.getStackTraceString(e)).commit()
            } catch (x: Throwable) { }
            prev?.uncaughtException(th, e)
        }
    }

    private fun showSavedCrash() {
        val sp = getSharedPreferences("svm", MODE_PRIVATE)
        val c = sp.getString("crash", null) ?: return
        sp.edit().remove("crash").apply()
        showCrash(c)
    }

    private fun showCrash(text: String) {
        val tv = TextView(this)
        tv.text = text.take(3500)
        tv.textSize = 11f
        tv.setTextIsSelectable(true)
        tv.setPadding(dp(12), dp(8), dp(12), dp(8))
        val sv = ScrollView(this)
        sv.addView(tv)
        android.app.AlertDialog.Builder(this)
            .setTitle("Error report - please screenshot / 오류 내용을 캡처해 주세요")
            .setView(sv)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun initUi() {
        Lang.init(this)
        o.lyricPos = Cfg.defaultLyricPos(o.lyricStyle, o.sizeKey)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.WHITE)

        preview = PreviewView(this, o)
        preview.onMessage = { msg ->
            if (cbBars.isChecked != o.showBars) cbBars.isChecked = o.showBars
            if (cbVu.isChecked != o.vu) cbVu.isChecked = o.vu
            if (cbSpk.isChecked != o.spk) cbSpk.isChecked = o.spk
            if (msg != null) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
        player = PreviewPlayer(this, preview)
        val screenH = resources.displayMetrics.heightPixels
        root.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenH * 0.46f).toInt()))

        val scroll = ScrollView(this)
        controls = LinearLayout(this)
        controls.orientation = LinearLayout.VERTICAL
        controls.setPadding(dp(14), dp(8), dp(14), dp(8))
        scroll.addView(controls, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        buildLangRow()
        buildControls()

        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.VERTICAL
        bottom.setPadding(dp(14), dp(6), dp(14), dp(8))
        bottom.setBackgroundColor(Color.rgb(238, 238, 240))
        status = TextView(this)
        status.text = T("음악과 이미지를 선택하세요", "Choose music and an image")
        bottom.addView(status)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 1000
        bottom.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        renderBtn = Button(this)
        renderBtn.text = T("MP4 만들기", "Create MP4")
        renderBtn.setOnClickListener { startRender() }
        previewBtn = Button(this)
        previewBtn.text = T("▶ 미리보기", "▶ Preview")
        previewBtn.setOnClickListener { togglePreview() }
        cancelBtn = Button(this)
        cancelBtn.text = T("취소", "Cancel")
        cancelBtn.isEnabled = false
        cancelBtn.setOnClickListener { cancelFlag = true }
        row.addView(renderBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        row.addView(previewBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        row.addView(cancelBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(row)
        root.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Android 15+/target 35+ draws edge-to-edge: keep content clear of system bars
        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            ins
        }
        setContentView(root)
    }

    // ------------------------------------------------------------------ UI builders

    private fun buildLangRow() {
        val tv = TextView(this)
        tv.text = "Language / 언어"
        tv.setPadding(0, dp(4), 0, 0)
        controls.addView(tv)
        val sp = Spinner(this)
        val codes = listOf("auto", "ko", "en")
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("자동 / Auto", "한국어", "English"))
        sp.setSelection(codes.indexOf(Lang.pref).coerceAtLeast(0), false)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (codes[pos] != Lang.pref) {
                    Lang.save(this@MainActivity, codes[pos])
                    recreate()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        controls.addView(sp)
    }

    private fun heading(text: String) {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 16f
        tv.setTextColor(Color.rgb(20, 90, 200))
        tv.setPadding(0, dp(14), 0, dp(2))
        controls.addView(tv)
    }

    private fun label(text: String): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setPadding(0, dp(6), 0, 0)
        controls.addView(tv)
        return tv
    }

    private fun spinner(text: String, items: List<String>, init: Int, onSel: (Int) -> Unit): Spinner {
        label(text)
        val sp = Spinner(this)
        val ad = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        sp.adapter = ad
        sp.setSelection(init)
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onSel(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        controls.addView(sp)
        return sp
    }

    private fun seek(text: String, min: Int, max: Int, init: Int, fmt: (Int) -> String, onChange: (Int) -> Unit): SeekBar {
        val tv = label(text + ": " + fmt(init))
        val sb = SeekBar(this)
        sb.max = max - min
        sb.progress = init - min
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val v = progress + min
                tv.text = text + ": " + fmt(v)
                onChange(v)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                preview.refresh()
            }
        })
        controls.addView(sb)
        return sb
    }

    private fun check(text: String, init: Boolean, onChange: (Boolean) -> Unit): CheckBox {
        val cb = CheckBox(this)
        cb.text = text
        cb.isChecked = init
        cb.setOnCheckedChangeListener { _, b ->
            onChange(b)
            preview.refresh()
        }
        controls.addView(cb)
        return cb
    }

    private fun button(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setOnClickListener { onClick() }
        controls.addView(b)
        return b
    }

    private fun numberEdit(hint: String): EditText {
        val e = EditText(this)
        e.hint = hint
        e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        e.setSingleLine(true)
        return e
    }

    private fun buildControls() {
        heading(T("1. 파일", "1. Files"))
        button(T("음악 선택", "Choose music")) { pick("audio/*", REQ_AUDIO) }
        audioLabel = label(T("선택 안 됨", "Nothing selected"))
        button(T("배경 이미지 선택", "Choose background image")) { pick("image/*", REQ_IMAGE) }
        imageLabel = label(T("선택 안 됨", "Nothing selected"))

        heading(T("2. 화면과 막대", "2. Screen & bars"))
        sizeSpinner = spinner(T("영상 크기", "Video size"), Cfg.sizeNames, 0) { i ->
            val key = Cfg.sizeKeys[i]
            if (key != o.sizeKey) {
                o.sizeKey = key
                val m = (if (o.showBars) 1 else 0) or (if (o.vu) 2 else 0) or (if (o.spk) 4 else 0)
                o.resetFx()
                posSeek.progress = (Cfg.defaultLyricPos(o.lyricStyle, key) * 100).toInt()
                preview.refresh()
                if (m != 0 && preview.rawImage() != null) preview.autoFind(m)
            }
        }
        spinner(T("막대 색", "Bar colors"), Cfg.paletteNames, 0) { i ->
            if (i != o.palette) {
                o.palette = i
                if (i == Cfg.MC && o.bars < 20) barsSeek.progress = 24 - 4
                preview.refresh()
            }
        }
        barsSeek = seek(T("막대 개수", "Number of bars"), 4, 32, o.bars, { it.toString() }) { v -> o.bars = v }
        cbBars = check(T("막대 스펙트럼 표시 (켜면 자동으로 찾아 놓습니다)", "Show spectrum bars (turning on finds them automatically)"), o.showBars) {
            o.showBars = it
            if (it && o.quad == null && preview.rawImage() != null) preview.autoFind(1)
        }
        seek(T("이미지 위치", "Image position"), 0, 100, 50, { "$it%" }) { v -> o.offset = v / 100f }
        check(T("원래 있던 막대를 어둡게 가리기", "Darken the original bars in the photo"), o.erase) { o.erase = it }
        check(T("킥(박자)에 화면 번쩍임", "Flash the screen on the kick (beat)"), o.flash) { o.flash = it }

        heading(T("3. 효과 (VU 미터 · 스피커)", "3. Effects (VU meters · speaker)"))
        cbVu = check(T("VU 미터 바늘이 음악에 맞춰 움직이기 (왼쪽=저음, 오른쪽=고음)", "VU meter needles move with the music (left = bass, right = highs)"), o.vu) {
            o.vu = it
            if (it && o.vuQ.all { q -> q == null } && preview.rawImage() != null) preview.autoFind(2)
        }
        cbSpk = check(T("스피커 콘이 베이스/킥에 맞춰 울리기", "Speaker cone pulses with bass/kick"), o.spk) {
            o.spk = it
            if (it && o.spkGeo == null && preview.rawImage() != null) preview.autoFind(4)
        }
        seek(T("스피커 세기", "Speaker strength"), 0, 100, (o.spkAmt * 100).toInt(), { "$it%" }) { v -> o.spkAmt = v / 100f }
        label(T("처음에는 아무것도 표시되지 않습니다. 위 체크를 켜거나 아래 '찾기' 버튼을 누르면 사진에서 자동으로 찾아 놓습니다.", "Nothing is shown at first. Turn a checkbox on or press a 'Find' button below and it is located on the photo automatically."))

        heading(T("4. 위치 맞추기", "4. Align areas"))
        label(T("미리보기의 점을 끌어 맞춥니다. 노란 점 = 막대 모서리, 하늘색 점 = VU 창 모서리(자유롭게 기울이기 가능), 주황 점 = 스피커 중심(안쪽 점) / 크기(바깥 점). 끄는 동안 원본 사진·격자선·확대경이 나타납니다. 점이 아닌 안쪽을 끌면 통째로 이동합니다. 빈 곳을 문지르면 화면이 스크롤됩니다.", "Drag the dots in the preview to fit. Yellow = bar corners, cyan = VU window corners (can be freely skewed), orange = speaker center (inner dot) / size (outer dot). While dragging, the original photo, grid and a magnifier appear. Drag inside a shape to move it as a whole. Swiping an empty spot scrolls the page."))
        button(T("스펙트럼 막대 찾기", "Find spectrum bars")) { preview.autoFind(1) }
        button(T("VU 미터 찾기", "Find VU meters")) { preview.autoFind(2) }
        button(T("스피커 찾기", "Find speakers")) { preview.autoFind(4) }
        button(T("자동 찾은 위치로 되돌리기 (켜져 있는 것만)", "Back to the auto-found position (shown items only)")) { preview.resetToAuto() }
        button(T("화면 지우기 (막대·VU·스피커 모두 끄기)", "Clear screen (hide bars, VU, speakers)")) { preview.clearAll() }
        button(T("스피커 추가", "Add speaker")) { preview.addSpeaker() }
        button(T("마지막 스피커 지우기", "Remove last speaker")) { preview.removeSpeaker() }
        button(T("VU 추가", "Add VU")) { preview.addVu() }
        button(T("마지막 VU 지우기", "Remove last VU")) { preview.removeVu() }
        check(T("정렬 보기 (원본 사진 + 격자선)", "Alignment view (original photo + grid)"), false) { preview.setGuide(it) }
        spinner(
            T("미세 조정 대상", "Fine-tune target"),
            listOf(T("막대: 왼쪽 위", "Bars: top-left"), T("막대: 오른쪽 위", "Bars: top-right"), T("막대: 오른쪽 아래", "Bars: bottom-right"), T("막대: 왼쪽 아래", "Bars: bottom-left"), T("막대: 전체 이동", "Bars: move all"), T("VU 왼쪽 (전체)", "Left VU (whole)"), T("VU 오른쪽 (전체)", "Right VU (whole)"), T("스피커", "Speaker")),
            4
        ) { nudgeTarget = it }
        spinner(T("이동 단위", "Step size"), listOf(T("작게", "Small"), T("보통", "Medium"), T("크게", "Large")), 1) { nudgeStep = floatArrayOf(2f, 8f, 30f)[it] }
        val arrows = LinearLayout(this)
        arrows.orientation = LinearLayout.HORIZONTAL
        val marks = listOf("◀", "▶", "▲", "▼")
        val dirs = listOf(floatArrayOf(-1f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, -1f), floatArrayOf(0f, 1f))
        for (k in 0 until 4) {
            val b = Button(this)
            b.text = marks[k]
            b.setOnClickListener { preview.nudge(nudgeTarget, dirs[k][0] * nudgeStep, dirs[k][1] * nudgeStep) }
            arrows.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        controls.addView(arrows)
        val sizes = LinearLayout(this)
        sizes.orientation = LinearLayout.HORIZONTAL
        val bigger = Button(this)
        bigger.text = T("키우기", "Grow")
        bigger.setOnClickListener { preview.scaleTarget(nudgeTarget, 1.03f) }
        val smaller = Button(this)
        smaller.text = T("줄이기", "Shrink")
        smaller.setOnClickListener { preview.scaleTarget(nudgeTarget, 0.97f) }
        sizes.addView(bigger, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sizes.addView(smaller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(sizes)

        heading(T("5. 자막", "5. Lyrics style"))
        spinner(T("자막 종류", "Lyrics style"), Cfg.styleNames, 0) { i ->
            val key = Cfg.styleKeys[i]
            if (key != o.lyricStyle) {
                o.lyricStyle = key
                posSeek.progress = (Cfg.defaultLyricPos(key, o.sizeKey) * 100).toInt()
                preview.refresh()
            }
        }
        posSeek = seek(T("자막 위치 (위 0% ~ 아래 100%)", "Lyrics position (top 0% – bottom 100%)"), 0, 100, (o.lyricPos * 100).toInt(), { "$it%" }) { v ->
            o.lyricPos = v / 100f
        }
        seek(T("가사 뒤 어둡게 (0% = 사진 그대로)", "Darken behind lyrics (0% = photo as is)"), 0, 100, (o.shade * 100).toInt(), { "$it%" }) { v -> o.shade = v / 100f }
        spinner(T("글꼴", "Font"), Cfg.fontNames, 0) { i ->
            if (i != o.fontIdx) {
                o.fontIdx = i
                preview.refresh()
            }
        }
        spinner(T("글자 색", "Text color"), Cfg.colorNames, 0) { i ->
            val c = Cfg.colorValues[i]
            if (c != o.textColor) {
                o.textColor = c
                preview.refresh()
            }
        }
        seek(T("글자 크기", "Text size"), 50, 200, 100, { "$it%" }) { v -> o.textScale = v / 100f }
        label(T("강조 단어 (쉼표로 구분, 포함된 줄은 초록색)", "Highlight words (comma-separated; lines containing them turn green)"))
        val hl = EditText(this)
        hl.setSingleLine(true)
        hl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                o.highlight = s?.toString() ?: ""
            }
        })
        controls.addView(hl)
        check(T("곡 제목 표시", "Show song title"), o.showTitle) { o.showTitle = it }
        seek(T("제목 크기", "Title size"), 50, 250, 100, { "$it%" }) { v -> o.titleScale = v / 100f }
        spinner(T("제목 색", "Title color"), Cfg.colorNames, 0) { i ->
            val c = if (i == 0) Color.rgb(235, 232, 225) else Cfg.colorValues[i]
            if (c != o.titleColor) {
                o.titleColor = c
                preview.refresh()
            }
        }
        seek(T("제목 위치 (0 = 자동, 위 1% ~ 아래 100%)", "Title position (0 = auto, top 1% – bottom 100%)"), 0, 100, 0, { if (it == 0) T("자동", "Auto") else "$it%" }) { v -> o.titleY = v }
        spinner(T("제목 정렬", "Title alignment"), listOf(T("왼쪽", "Left"), T("가운데", "Center"), T("오른쪽", "Right")), 0) { i ->
            if (i != o.titleAlign) {
                o.titleAlign = i
                preview.refresh()
            }
        }
        check(T("[Chorus] 같은 구간 이름 표시", "Show section names like [Chorus]"), o.showSection) { o.showSection = it }
        check(T("진행 막대와 시간 표시", "Show progress bar and time"), o.showProgress) { o.showProgress = it }

        heading(T("6. 가사 불러오기", "6. Load lyrics"))
        spinner(T("가사 출처", "Lyrics source"), listOf(T("자동: 음악 파일 속 자막 트랙", "Auto: subtitle track in the music file"), T("가사 파일 (.srt .lrc .txt)", "Lyrics file (.srt .lrc .txt)"), T("가사 없음", "No lyrics")), 0) { i ->
            lyrMode = i
        }
        button(T("가사 파일 선택", "Choose lyrics file")) { pick("*/*", REQ_LYRIC) }
        lyricLabel = label(T("선택 안 됨", "Nothing selected"))
        label(T("타이밍 없는 .txt 가사는 곡 길이에 맞춰 균등 배분됩니다. 노래가 시작/끝나는 초를 알면 아래에 입력하세요 (비우면 전체).", "Untimed .txt lyrics are spread evenly over the song. If you know when the singing starts/ends, enter the seconds below (empty = whole song)."))
        val tr = LinearLayout(this)
        tr.orientation = LinearLayout.HORIZONTAL
        t0Edit = numberEdit(T("시작(초)", "Start (sec)"))
        t1Edit = numberEdit(T("끝(초)", "End (sec)"))
        tr.addView(t0Edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tr.addView(t1Edit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(tr)
        button(T("가사 확인", "Check lyrics")) { checkLyrics() }

        heading(T("7. 속도", "7. Speed"))
        check(T("빠른 모드 (24fps, 작은 해상도 → 훨씬 빠름)", "Fast mode (24 fps, smaller resolution → much faster)"), o.fast) { o.fast = it }
        label(T("끄면 30fps, 전체 해상도로 만들어 더 선명하지만 오래 걸립니다. 만드는 동안 앱을 닫지 말고 화면을 켜 두세요.", "Off = 30 fps at full resolution: sharper but slower. Do not close the app and keep the screen on while it renders."))
    }

    // ------------------------------------------------------------------ pickers

    private fun pick(mime: String, req: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = mime
        startActivityForResult(i, req)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_AUDIO -> {
                audioUri = uri
                val n = ImageTools.displayName(this, uri)
                audioLabel.text = n
                status.text = T("음악: $n", "Music: $n")
                if (imageUri != null) loadPreviewImage()
            }
            REQ_IMAGE -> {
                imageUri = uri
                imageLabel.text = ImageTools.displayName(this, uri)
                loadPreviewImage(true)
            }
            REQ_LYRIC -> {
                lyrUri = uri
                lyricLabel.text = ImageTools.displayName(this, uri)
            }
        }
    }

    private fun loadPreviewImage(fresh: Boolean = false) {
        val u = imageUri ?: return
        val title = ImageTools.displayName(this, audioUri)
        Thread {
            try {
                val bmp = ImageTools.load(this@MainActivity, u, 1200, 1200)
                runOnUiThread {
                    if (fresh) {
                        // pick the video size from the photo's shape, reset marks, then auto-find
                        val ar = bmp.width.toFloat() / bmp.height
                        val key = if (ar < 0.8f) "portrait" else if (ar > 1.25f) "landscape" else "square"
                        o.sizeKey = key
                        o.resetFx()
                        o.showBars = false
                        o.vu = false
                        o.spk = false
                        cbBars.isChecked = false
                        cbVu.isChecked = false
                        cbSpk.isChecked = false
                        sizeSpinner.setSelection(Cfg.sizeKeys.indexOf(key))
                        posSeek.progress = (Cfg.defaultLyricPos(o.lyricStyle, key) * 100).toInt()
                    }
                    preview.setImage(bmp, title)
                }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this@MainActivity, T("이미지를 열 수 없습니다: ", "Cannot open the image: ") + e.message, Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    // ------------------------------------------------------------------ lyrics check

    private fun t0(): Double = t0Edit.text.toString().trim().toDoubleOrNull() ?: 0.0
    private fun t1(): Double = t1Edit.text.toString().trim().toDoubleOrNull() ?: 0.0

    private fun checkLyrics() {
        val a = audioUri
        val mode = lyrMode
        val lu = lyrUri
        val a0 = t0()
        val a1 = t1()
        if (mode == 1 && lu == null) {
            Toast.makeText(this, T("가사 파일을 먼저 선택하세요", "Choose a lyrics file first"), Toast.LENGTH_SHORT).show()
            return
        }
        if (mode == 2) {
            Toast.makeText(this, T("가사 없음으로 설정되어 있습니다", "Lyrics are set to none"), Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val msg = try {
                val r = Lyrics.load(this@MainActivity, a, mode, lu, a0, a1, 240.0)
                if (r.cues.isEmpty()) {
                    T("가사를 찾지 못했습니다.\n\n음악 파일 속에서는 자막 트랙 형태의 가사만 읽을 수 있습니다. .srt / .lrc / .txt 가사 파일을 '가사 파일'로 선택해 주세요.", "No lyrics found.\n\nOnly subtitle-track lyrics can be read from inside the music file. Please choose a .srt / .lrc / .txt file as the lyrics file.")
                } else {
                    val sp = Lyrics.split(r.cues)
                    val sample = sp.first.take(5).joinToString("\n") {
                        val s = it.s.toInt()
                        String.format(Locale.US, "%d:%02d  %s", s / 60, s % 60, it.t)
                    }
                    r.info + T("\n가사 줄 수: ", "\nLyric lines: ") + sp.first.size + "\n\n" + sample
                }
            } catch (e: Throwable) {
                T("읽기 실패: ", "Failed to read: ") + e.message
            }
            runOnUiThread {
                AlertDialog.Builder(this@MainActivity).setMessage(msg).setPositiveButton(T("확인", "OK"), null).show()
            }
        }.start()
    }

    // ------------------------------------------------------------------ render

    private fun setEnabledAll(v: View, en: Boolean) {
        v.isEnabled = en
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) setEnabledAll(v.getChildAt(i), en)
        }
    }

    private fun setBusy(busy: Boolean) {
        running = busy
        setEnabledAll(controls, !busy)
        preview.isEnabled = !busy
        renderBtn.isEnabled = !busy
        previewBtn.isEnabled = !busy
        cancelBtn.isEnabled = busy
        if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun togglePreview() {
        if (player.playing) {
            player.stop()
            previewBtn.text = T("▶ 미리보기", "▶ Preview")
            status.text = T("미리보기를 멈췄습니다", "Preview stopped")
            return
        }
        val a = audioUri
        if (a == null || imageUri == null) {
            Toast.makeText(this, T("음악과 이미지를 모두 선택하세요", "Choose both music and an image"), Toast.LENGTH_LONG).show()
            return
        }
        if (lyrMode == 1 && lyrUri == null) {
            Toast.makeText(this, T("가사 파일을 선택하거나 가사 출처를 바꾸세요", "Choose a lyrics file or change the lyrics source"), Toast.LENGTH_LONG).show()
            return
        }
        previewBtn.text = T("■ 정지", "■ Stop")
        player.start(o, a, lyrMode, lyrUri, t0(), t1(), { status.text = it }) {
            previewBtn.text = T("▶ 미리보기", "▶ Preview")
        }
    }

    override fun onPause() {
        if (::player.isInitialized && player.playing) {
            player.stop()
            previewBtn.text = T("▶ 미리보기", "▶ Preview")
        }
        super.onPause()
    }

    private fun startRender() {
        if (player.playing) {
            player.stop()
            previewBtn.text = T("▶ 미리보기", "▶ Preview")
        }
        val a = audioUri
        val im = imageUri
        if (a == null || im == null) {
            Toast.makeText(this, T("음악과 이미지를 모두 선택하세요", "Choose both music and an image"), Toast.LENGTH_LONG).show()
            return
        }
        if (lyrMode == 1 && lyrUri == null) {
            Toast.makeText(this, T("가사 파일을 선택하거나 가사 출처를 바꾸세요", "Choose a lyrics file or change the lyrics source"), Toast.LENGTH_LONG).show()
            return
        }
        val mode = lyrMode
        val lu = lyrUri
        val a0 = t0()
        val a1 = t1()
        val name = ImageTools.displayName(this, a)
        cancelFlag = false
        setBusy(true)
        bar.progress = 0
        status.text = T("시작합니다…", "Starting…")
        Thread {
            var result: File? = null
            var error: Throwable? = null
            try {
                result = Renderer.render(
                    this@MainActivity, o, a, im, mode, lu, a0, a1,
                    { cancelFlag },
                    { p, msg ->
                        runOnUiThread {
                            bar.progress = (p * 1000).toInt()
                            status.text = msg + " " + (p * 100).toInt() + "%"
                        }
                    }
                )
            } catch (e: Throwable) {
                error = e
            }
            var saved: Uri? = null
            var saveErr: Throwable? = null
            if (result != null) {
                try {
                    saved = saveToGallery(result, name)
                } catch (e: Throwable) {
                    saveErr = e
                } finally {
                    result.delete()
                }
            }
            val err = error ?: saveErr
            val savedUri = saved
            runOnUiThread {
                setBusy(false)
                if (err is InterruptedException) {
                    status.text = T("취소되었습니다", "Cancelled")
                } else if (err != null) {
                    status.text = T("실패", "Failed")
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle(T("만들기 실패", "Creation failed"))
                        .setMessage(err.toString())
                        .setPositiveButton(T("확인", "OK"), null)
                        .show()
                } else if (savedUri != null) {
                    bar.progress = 1000
                    status.text = T("완료! 갤러리 > Movies/SpectrumVideoMaker", "Done! Gallery > Movies/SpectrumVideoMaker")
                    showDone(savedUri)
                }
            }
        }.start()
    }

    private fun saveToGallery(file: File, title: String): Uri {
        val safe = title.replace(Regex("[^\\w가-힣 -]"), "_").trim().ifEmpty { "video" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val cv = ContentValues()
        cv.put(MediaStore.Video.Media.DISPLAY_NAME, safe + "_" + stamp + ".mp4")
        cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/SpectrumVideoMaker")
        cv.put(MediaStore.Video.Media.IS_PENDING, 1)
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException(T("저장 위치를 만들 수 없습니다.", "Cannot create the save location."))
        try {
            contentResolver.openOutputStream(uri)!!.use { out ->
                FileInputStream(file).use { it.copyTo(out) }
            }
        } catch (e: Throwable) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        val done = ContentValues()
        done.put(MediaStore.Video.Media.IS_PENDING, 0)
        contentResolver.update(uri, done, null, null)
        return uri
    }

    private fun showDone(uri: Uri) {
        AlertDialog.Builder(this)
            .setTitle(T("완료", "Done"))
            .setMessage(T("영상이 저장되었습니다.\n갤러리 또는 파일 > Movies > SpectrumVideoMaker", "The video was saved.\nGallery or Files > Movies > SpectrumVideoMaker"))
            .setPositiveButton(T("재생", "Play")) { _, _ ->
                try {
                    val i = Intent(Intent.ACTION_VIEW)
                    i.setDataAndType(uri, "video/mp4")
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(i)
                } catch (e: Exception) {
                    Toast.makeText(this, T("재생할 앱이 없습니다", "No app available to play it"), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(T("닫기", "Close"), null)
            .show()
    }

    override fun onDestroy() {
        if (running) cancelFlag = true
        if (::player.isInitialized) player.stop()
        super.onDestroy()
    }
}
