package com.harvey.smbplayer

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.MediaCodecList
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

class PlayerActivity : ComponentActivity() {
    private enum class G { NONE, BRIGHT, VOLUME, SEEK }

    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var bar: LinearLayout
    private lateinit var speedChips: LinearLayout
    private lateinit var topLeft: LinearLayout
    private lateinit var closeBtn: TextView
    private lateinit var speedBtn: TextView
    private lateinit var unlockBtn: TextView
    private lateinit var infoTv: TextView
    private lateinit var gestureLabel: TextView
    private var balance = BalanceProcessor()
    private var speed = 1f
    private var locked = false

    // orientasi manual (tidak ikut auto-rotate)
    private var orient = 0
    private val orientNames = arrayOf("Landscape", "Landscape terbalik", "Portrait", "Otomatis (ikut sensor)")
    private val orientModes = intArrayOf(
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    )

    // pemakaian baterai selama sesi nonton
    private var baseLevel = -1
    private var curLevel = -1
    private var baseCharge = -1L
    private var baseTime = 0L
    private var chargingNow = false
    private val bm by lazy { getSystemService(Context.BATTERY_SERVICE) as BatteryManager }

    // decoder: 0 = otomatis, 1 = hardware saja, 2 = software saja
    private var decMode = 0
    private var decoderName = ""
    private lateinit var decBtn: TextView

    // gestur geser
    private var g = G.NONE
    private var brightness = 0.5f
    private var volF = 0f
    private var seekStart = 0L
    private var seekTarget = 0L

    // zoom (cubit) + geser gambar
    private var zoomTarget: View? = null
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var scaling = false
    private var ignoreRest = false

    // posisi subtitle (tekan tahan lalu geser)
    private var subFrac = 0f // fraksi tinggi layar; negatif = naik
    private var moveSub = false
    private var lastY = 0f
    private var curY = 0f

    // jam & baterai
    private var batteryText = ""
    private var receiverOn = false

    private val prefs by lazy { getSharedPreferences("pos", MODE_PRIVATE) }
    private val audioPrefs by lazy { getSharedPreferences("audio", MODE_PRIVATE) }
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    private val hideUnlock = Runnable {
        unlockBtn.visibility = View.GONE
        if (locked) topLeft.visibility = View.GONE
    }
    private val hideLabel = Runnable { gestureLabel.visibility = View.GONE }

    // Saat terkunci, tombol Back hanya memunculkan tombol buka kunci
    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showUnlock()
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) = loadGains()
    }

    private val infoReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            updateInfo(if (i.action == Intent.ACTION_BATTERY_CHANGED) i else null)
        }
    }

    private val scaleDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                scaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom(zoom * detector.scaleFactor)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
            }
        })
    }

    private val detector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (locked) showUnlock()
                else if (view.isControllerFullyVisible) view.hideController()
                else view.showController()
                return true
            }

            // Tekan tahan di area subtitle, lalu geser naik/turun untuk memindahkan subtitle
            override fun onLongPress(e: MotionEvent) {
                if (locked) return
                val h = view.height.toFloat()
                if (h <= 0f) return
                val subY = h * (0.90f + subFrac)
                if (abs(e.y - subY) < h * 0.15f) {
                    moveSub = true
                    lastY = curY
                    showLabel("↕ Geser untuk memindah subtitle")
                }
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null) return false
                // Sedang di-zoom: satu jari menggeser gambar
                if (zoom > 1.01f) {
                    panX -= dx
                    panY -= dy
                    applyZoom()
                    return true
                }
                val w = view.width.toFloat()
                val h = view.height.toFloat()
                if (w <= 0f || h <= 0f) return false
                if (g == G.NONE) {
                    g = when {
                        abs(dx) > abs(dy) -> G.SEEK
                        e1.x < w / 2f -> G.BRIGHT
                        else -> G.VOLUME
                    }
                    when (g) {
                        G.BRIGHT -> brightness = currentBrightness()
                        G.VOLUME -> volF = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                        G.SEEK -> {
                            seekStart = player?.currentPosition ?: 0L
                            seekTarget = seekStart
                        }
                        else -> {}
                    }
                }
                when (g) {
                    G.BRIGHT -> {
                        brightness = (brightness + dy / (h * 0.8f)).coerceIn(0.02f, 1f)
                        val lp = window.attributes
                        lp.screenBrightness = brightness
                        window.attributes = lp
                        showLabel("☀ ${(brightness * 100).roundToInt()}%")
                    }
                    G.VOLUME -> {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        volF = (volF + dy / (h * 0.8f) * max).coerceIn(0f, max.toFloat())
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volF.roundToInt(), 0)
                        showLabel("🔊 ${volF.roundToInt()}/$max")
                    }
                    G.SEEK -> {
                        val dur = player?.duration ?: 0L
                        val limit = if (dur > 0) dur else Long.MAX_VALUE
                        // layar penuh digeser = 90 detik
                        seekTarget = (seekTarget - (dx * 90_000f / w).toLong()).coerceIn(0L, limit)
                        val d = seekTarget - seekStart
                        val sign = if (d >= 0) "+" else "-"
                        showLabel("${Store.formatDuration(seekTarget)}  ($sign${Store.formatDuration(abs(d))})")
                    }
                    else -> {}
                }
                return true
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun rot(): Int = windowManager.defaultDisplay.rotation

    // Level kiri/kanan disimpan terpisah untuk tiap arah rotasi layar
    private fun loadGains() {
        val r = rot()
        // Kalau arah rotasi ini belum pernah diatur, pakai pengaturan terakhir (bukan 100/100)
        balance.left = audioPrefs.getFloat("l$r", audioPrefs.getFloat("lastL", 1f))
        balance.right = audioPrefs.getFloat("r$r", audioPrefs.getFloat("lastR", 1f))
    }

    private fun fmt(s: Float) = "${(s * 100).roundToInt() / 100f}x"

    private fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0f) return b
        return try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Exception) {
            0.5f
        }
    }

    private fun showLabel(text: String) {
        gestureLabel.text = text
        gestureLabel.visibility = View.VISIBLE
        gestureLabel.removeCallbacks(hideLabel)
        gestureLabel.postDelayed(hideLabel, 800)
    }

    private fun endGesture() {
        if (g == G.SEEK) player?.seekTo(seekTarget)
        g = G.NONE
    }

    private fun applyZoom() {
        val t = zoomTarget ?: return
        val sw = t.width * zoom
        val sh = t.height * zoom
        val maxX = maxOf(0f, (sw - view.width) / 2f)
        val maxY = maxOf(0f, (sh - view.height) / 2f)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
        t.pivotX = t.width / 2f
        t.pivotY = t.height / 2f
        t.scaleX = zoom
        t.scaleY = zoom
        t.translationX = panX
        t.translationY = panY
    }

    /** Zoom bebas 25% - 500% (100% = pas di layar). */
    private fun setZoom(z: Float, label: Boolean = true) {
        zoom = z.coerceIn(0.25f, 5f)
        applyZoom()
        if (label) showLabel("🔍 ${(zoom * 100).roundToInt()}%")
    }

    private fun showZoomDialog() {
        val label = TextView(this).apply {
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val sb = SeekBar(this).apply { max = 475 } // 25% .. 500%
        fun refresh() {
            val pct = (zoom * 100).roundToInt()
            label.text = "$pct%"
            sb.progress = (pct - 25).coerceIn(0, 475)
        }
        fun step(d: Int) {
            val pct = ((zoom * 100).roundToInt() + d).coerceIn(25, 500)
            setZoom(pct / 100f, false)
            refresh()
        }
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    setZoom((p + 25) / 100f, false)
                    label.text = "${p + 25}%"
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        val minus = Button(this).apply { text = "−1%"; setOnClickListener { step(-1) } }
        val plus = Button(this).apply { text = "+1%"; setOnClickListener { step(1) } }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(minus)
            addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(plus)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(row)
            addView(sb)
        }
        refresh()
        AlertDialog.Builder(this)
            .setTitle("Ukuran video")
            .setView(col)
            .setPositiveButton("Selesai", null)
            .setNeutralButton("100%") { _, _ -> setZoom(1f, false) }
            .setNegativeButton("Isi layar") { _, _ ->
                val t = zoomTarget
                if (t != null && t.width > 0 && t.height > 0) {
                    setZoom(maxOf(view.width.toFloat() / t.width, view.height.toFloat() / t.height), false)
                }
            }
            .show()
    }

    private fun applySubtitleOffset() {
        view.subtitleView?.translationY = subFrac * view.height
    }

    private fun moveSubtitle(dy: Float) {
        val h = view.height.toFloat()
        if (h <= 0f) return
        subFrac = (subFrac + dy / h).coerceIn(-0.85f, 0.08f)
        applySubtitleOffset()
        showLabel("↕ Posisi subtitle")
    }

    private fun findFrame(v: View): View? {
        if (v is AspectRatioFrameLayout) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) findFrame(v.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun pill(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 16f
        setPadding(28, 20, 28, 20)
        setOnClickListener { onClick() }
    }

    private fun updateInfo(batt: Intent?) {
        if (batt != null) {
            val lvl = batt.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batt.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val st = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            chargingNow = st == BatteryManager.BATTERY_STATUS_CHARGING ||
                st == BatteryManager.BATTERY_STATUS_FULL
            if (lvl >= 0 && scale > 0) {
                curLevel = lvl * 100 / scale
                batteryText = "${if (chargingNow) "⚡" else "🔋"} $curLevel%"
            }
        }
        val mins = (SystemClock.elapsedRealtime() - baseTime) / 60000
        val usage = if (chargingNow) {
            "mengisi daya"
        } else {
            val dPct = if (baseLevel >= 0 && curLevel >= 0) maxOf(0, baseLevel - curLevel) else 0
            val cc = chargeCounter()
            val mah = if (baseCharge > 0 && cc > 0) maxOf(0L, (baseCharge - cc) / 1000) else -1L
            "▼$dPct%" + if (mah >= 0) " · $mah mAh" else ""
        }
        infoTv.text = "${DateFormat.getTimeFormat(this).format(Date())}   $batteryText\n$mins mnt · $usage"
    }

    /** Sisa muatan baterai dalam µAh; -1 kalau HP tidak menyediakan. */
    private fun chargeCounter(): Long {
        val v = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        return if (v == Long.MIN_VALUE || v <= 0L) -1L else v
    }

    private fun initBatteryBaseline() {
        baseTime = SystemClock.elapsedRealtime()
        baseCharge = chargeCounter()
        val st = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (st != null) {
            val lvl = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = st.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (lvl >= 0 && scale > 0) {
                baseLevel = lvl * 100 / scale
                curLevel = baseLevel
            }
        }
    }

    // ---------- Orientasi manual ----------
    private fun applyOrientation() {
        requestedOrientation = orientModes[orient.coerceIn(0, orientModes.size - 1)]
    }

    private fun showOrientDialog() {
        AlertDialog.Builder(this)
            .setTitle("Orientasi layar")
            .setSingleChoiceItems(orientNames, orient) { d, which ->
                orient = which
                audioPrefs.edit().putInt("orient", which).apply()
                applyOrientation()
                d.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Decoder hardware / software ----------
    private fun isHardware(name: String): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val info = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.firstOrNull { it.name == name }
                if (info != null) return info.isHardwareAccelerated
            } catch (e: Exception) {
            }
        }
        val n = name.lowercase()
        return !(n.startsWith("omx.google.") || n.startsWith("c2.android.") ||
            n.startsWith("c2.google.") || n.contains(".sw."))
    }

    private fun updateDecBtn() {
        if (!::decBtn.isInitialized) return
        if (decoderName.isEmpty()) {
            decBtn.text = "…"
            decBtn.setTextColor(Color.WHITE)
        } else {
            val hw = isHardware(decoderName)
            decBtn.text = if (hw) "HW" else "SW"
            decBtn.setTextColor(if (hw) 0xFF66FF66.toInt() else 0xFFFFAA33.toInt())
        }
    }

    private fun showDecoderDialog() {
        val names = arrayOf("Otomatis (hardware dulu, software cadangan)", "Hardware saja", "Software saja")
        val cur = if (decoderName.isEmpty()) "belum aktif"
        else "$decoderName (${if (isHardware(decoderName)) "HW" else "SW"})"
        AlertDialog.Builder(this)
            .setTitle("Decoder video: $cur")
            .setSingleChoiceItems(names, decMode) { d, which ->
                d.dismiss()
                if (which != decMode) {
                    decMode = which
                    audioPrefs.edit().putInt("decmode", which).apply()
                    restartPlayer()
                }
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun restartPlayer() {
        val p = player ?: return
        val uri = intent.data ?: return
        val pos = p.currentPosition
        val play = p.playWhenReady
        view.player = null
        p.release()
        player = null
        createPlayer(uri, pos, play)
        showLabel("Decoder diganti, memuat ulang…")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawableResource(android.R.color.black) // sisi kiri/kanan hitam pekat
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        onBackPressedDispatcher.addCallback(this, backCb)
        subFrac = audioPrefs.getFloat("subfrac", 0f)
        orient = audioPrefs.getInt("orient", 0)
        decMode = audioPrefs.getInt("decmode", 0)
        applyOrientation()
        initBatteryBaseline()

        view = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setShutterBackgroundColor(Color.BLACK)
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 3000
        }
        // Subtitle: putih tebal, garis tepi hitam, tanpa kotak latar
        view.subtitleView?.apply {
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            setStyle(
                CaptionStyleCompat(
                    Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK,
                    Typeface.create("sans-serif-medium", Typeface.BOLD)
                )
            )
            setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.15f)
        }
        // Izinkan gambar yang di-zoom / subtitle yang digeser keluar dari kotak video (dipotong di tepi layar)
        (findFrame(view) as? ViewGroup)?.clipChildren = false
        zoomTarget = view.videoSurfaceView
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyZoom()
            applySubtitleOffset()
        }

        // Semua sentuhan di luar tombol kontrol ditangani di sini
        view.setOnTouchListener { _, ev ->
            curY = ev.y
            val act = ev.actionMasked
            val ending = act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL
            if (act == MotionEvent.ACTION_DOWN) ignoreRest = false

            if (locked) {
                detector.onTouchEvent(ev)
                return@setOnTouchListener true
            }

            if (moveSub) {
                if (act == MotionEvent.ACTION_MOVE) {
                    moveSubtitle(ev.y - lastY)
                    lastY = ev.y
                } else if (ending) {
                    moveSub = false
                    audioPrefs.edit().putFloat("subfrac", subFrac).apply()
                    detector.onTouchEvent(ev)
                }
                return@setOnTouchListener true
            }

            scaleDetector.onTouchEvent(ev)
            if (scaling || ev.pointerCount > 1) {
                if (!ignoreRest) {
                    ignoreRest = true
                    val c = MotionEvent.obtain(ev)
                    c.action = MotionEvent.ACTION_CANCEL
                    detector.onTouchEvent(c)
                    c.recycle()
                    g = G.NONE
                }
                return@setOnTouchListener true
            }
            if (ignoreRest) {
                if (ending) ignoreRest = false
                return@setOnTouchListener true
            }

            detector.onTouchEvent(ev)
            if (ending) endGesture()
            true
        }

        // Bar tombol kanan atas: kunci, kecepatan, level suara
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x88000000.toInt())
        }
        speedBtn = pill(fmt(speed)) { showSpeedDialog() }
        bar.addView(pill("🔒") { lock() })
        bar.addView(pill("🔄") { showOrientDialog() })
        bar.addView(pill("🔍") { showZoomDialog() })
        bar.addView(speedBtn)
        decBtn = pill("…") { showDecoderDialog() }
        bar.addView(decBtn)
        bar.addView(pill("🔊 L/R") { showBalanceDialog() })

        // Jalan pintas kecepatan di kanan bawah (tanpa kecepatan di bawah 1x)
        speedChips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x88000000.toInt())
        }
        for (sp in listOf(1f, 1.25f, 1.5f, 2f, 2.5f)) {
            val chip = pill(fmt(sp)) { setSpeed(sp) }
            chip.tag = sp
            speedChips.addView(chip)
        }
        updateChips()

        // Kiri atas: tombol tutup (✕) + jam + baterai
        closeBtn = pill("✕") { finish() }.apply { textSize = 20f }
        infoTv = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(8, 20, 28, 20)
        }
        topLeft = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x88000000.toInt())
            addView(closeBtn)
            addView(infoTv)
        }

        // Label gestur di tengah
        gestureLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 24f
            setPadding(48, 28, 48, 28)
            setBackgroundColor(0xAA000000.toInt())
            visibility = View.GONE
        }

        // Tombol buka kunci (tahan untuk membuka)
        unlockBtn = TextView(this).apply {
            text = "🔓 Tahan untuk membuka kunci"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(48, 32, 48, 32)
            setBackgroundColor(0xAA000000.toInt())
            visibility = View.GONE
            setOnLongClickListener { unlock(); true }
        }

        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(
            view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // Overlay tombol: diberi jarak dari notch. Video sendiri tetap penuh layar dan tepat di tengah.
        val overlay = FrameLayout(this)
        root.addView(
            overlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        overlay.addView(
            bar,
            FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.END)
                .apply { topMargin = 48; rightMargin = 48 }
        )
        val dp = resources.displayMetrics.density
        overlay.addView(
            speedChips,
            FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.END)
                .apply { bottomMargin = (110 * dp).toInt(); rightMargin = (16 * dp).toInt() }
        )
        overlay.addView(
            topLeft,
            FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.START)
                .apply { topMargin = 48; leftMargin = 48 }
        )
        overlay.addView(gestureLabel, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
        overlay.addView(
            unlockBtn,
            FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = 96 }
        )
        setContentView(root)
        updateInfo(null)

        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            bar.visibility = if (locked) View.GONE else v
            speedChips.visibility = if (locked) View.GONE else v
            if (!locked) topLeft.visibility = v
            if (v == View.VISIBLE) updateInfo(null)
        })

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Hindari video/kontrol tertutup notch (LG V50)
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { v, insets ->
            val c = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(c.left, c.top, c.right, c.bottom)
            insets
        }
        WindowInsetsControllerCompat(window, root).let {
            it.hide(WindowInsetsCompat.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------- Kunci layar ----------
    private fun lock() {
        locked = true
        backCb.isEnabled = true
        view.setUseController(false)
        bar.visibility = View.GONE
        speedChips.visibility = View.GONE
        closeBtn.visibility = View.GONE
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED // kunci rotasi juga
        showUnlock()
    }

    private fun unlock() {
        locked = false
        backCb.isEnabled = false
        unlockBtn.removeCallbacks(hideUnlock)
        unlockBtn.visibility = View.GONE
        applyOrientation()
        view.setUseController(true)
        bar.visibility = View.VISIBLE
        speedChips.visibility = View.VISIBLE
        closeBtn.visibility = View.VISIBLE
        topLeft.visibility = View.VISIBLE
        view.showController()
    }

    private fun showUnlock() {
        unlockBtn.visibility = View.VISIBLE
        topLeft.visibility = View.VISIBLE
        unlockBtn.removeCallbacks(hideUnlock)
        unlockBtn.postDelayed(hideUnlock, 2500)
    }

    // ---------- Kecepatan ----------
    private fun setSpeed(s: Float) {
        val v = ((s.coerceIn(1f, 4f)) * 10).roundToInt() / 10f
        speed = v
        player?.setPlaybackSpeed(v)
        speedBtn.text = fmt(v)
        updateChips()
    }

    private fun updateChips() {
        if (!::speedChips.isInitialized) return
        for (i in 0 until speedChips.childCount) {
            val c = speedChips.getChildAt(i) as TextView
            val s = c.tag as Float
            c.setTextColor(if (abs(s - speed) < 0.001f) Color.YELLOW else Color.WHITE)
        }
    }

    private fun showSpeedDialog() {
        val cur = player?.playbackParameters?.speed ?: speed
        val label = TextView(this).apply {
            text = fmt(cur)
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        fun change(d: Float) {
            val base = player?.playbackParameters?.speed ?: speed
            setSpeed(base + d)
            label.text = fmt(speed)
        }
        val minus = Button(this).apply { text = "−0.1"; setOnClickListener { change(-0.1f) } }
        val plus = Button(this).apply { text = "+0.1"; setOnClickListener { change(0.1f) } }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 24, 24, 0)
            addView(minus)
            addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(plus)
        }
        AlertDialog.Builder(this)
            .setTitle("Kecepatan putar")
            .setView(row)
            .setPositiveButton("Selesai", null)
            .setNeutralButton("Normal 1.0x") { _, _ -> setSpeed(1f) }
            .show()
    }

    override fun onStart() {
        super.onStart()
        val uri = intent.data ?: run { finish(); return }

        val bal = BalanceProcessor()
        balance = bal
        loadGains()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, null)

        // Jam dan baterai: hanya aktif selama pemutar tampil (TIME_TICK = 1x per menit)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
        }
        val sticky = ContextCompat.registerReceiver(this, infoReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverOn = true
        updateInfo(sticky)

        createPlayer(uri, prefs.getLong(uri.toString(), 0L), true)
    }

    private fun createPlayer(uri: Uri, startPos: Long, play: Boolean) {
        val bal = balance
        decoderName = ""
        updateDecBtn()
        val mode = decMode
        // Pilihan decoder video: hardware saja / software saja / otomatis. Audio tidak disaring.
        val selector = MediaCodecSelector { mimeType, secure, tunneling ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
            if (!mimeType.startsWith("video/")) all
            else when (mode) {
                1 -> all.filter { it.hardwareAccelerated }.ifEmpty { all }
                2 -> all.filter { it.softwareOnly }.ifEmpty { all }
                else -> all
            }
        }
        val factory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink? = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf<AudioProcessor>(bal))
                .build()
        }
        factory.setMediaCodecSelector(selector)
        factory.setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, factory).build()
        view.player = p
        p.addListener(object : Player.Listener {
            // Ikut berubah kalau kecepatan diganti dari menu gear bawaan
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                if (playbackParameters.speed < 1f) {
                    p.setPlaybackSpeed(1f) // tidak ada slow down
                    return
                }
                speed = playbackParameters.speed
                speedBtn.text = fmt(speed)
                updateChips()
            }
        })
        // Decoder yang benar-benar dipakai (HW atau SW)
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                this@PlayerActivity.decoderName = decoderName
                updateDecBtn()
            }
        })
        p.setMediaItem(MediaItem.fromUri(uri))
        if (startPos > 0) p.seekTo(startPos)
        p.setPlaybackSpeed(speed)
        p.prepare()
        p.playWhenReady = play
        player = p
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .unregisterDisplayListener(displayListener)
        if (receiverOn) {
            unregisterReceiver(infoReceiver)
            receiverOn = false
        }
        val p = player ?: return
        val key = intent.data?.toString()
        if (key != null) {
            val ended = p.playbackState == Player.STATE_ENDED
            val dur = p.duration
            prefs.edit()
                .putLong(key, if (ended) 0L else p.currentPosition)
                .putLong("dur:$key", if (dur > 0) dur else 0L)
                .putLong("last:$key", System.currentTimeMillis())
                .putString(
                    "name:$key",
                    intent.getStringExtra("title") ?: intent.data?.lastPathSegment ?: "video"
                )
                .apply()
        }
        view.player = null
        p.release()
        player = null
    }

    private fun describe(r: Int) = when (r) {
        1 -> "landscape, speaker bawah di KANAN"
        3 -> "landscape, speaker bawah di KIRI"
        2 -> "portrait terbalik"
        else -> "portrait"
    }

    private fun showBalanceDialog() {
        val r = rot()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }
        fun slider(title: String, init: Float, onChange: (Float) -> Unit) {
            val tv = TextView(this).apply {
                text = "$title: ${(init * 100).roundToInt()}%"
                setTextColor(Color.WHITE)
                setPadding(0, 24, 0, 0)
            }
            val sb = SeekBar(this).apply {
                max = 150
                progress = (init * 100).roundToInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        tv.text = "$title: $p%"
                        onChange(p / 100f)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            col.addView(tv)
            col.addView(sb)
        }
        slider("Kiri", balance.left) {
            balance.left = it
            audioPrefs.edit().putFloat("l$r", it).putFloat("lastL", it).apply()
        }
        slider("Kanan", balance.right) {
            balance.right = it
            audioPrefs.edit().putFloat("r$r", it).putFloat("lastR", it).apply()
        }
        AlertDialog.Builder(this)
            .setTitle("Level suara (${describe(r)})")
            .setView(col)
            .setPositiveButton("Selesai", null)
            .setNeutralButton("Reset") { _, _ ->
                balance.left = 1f
                balance.right = 1f
                audioPrefs.edit().putFloat("l$r", 1f).putFloat("r$r", 1f)
                    .putFloat("lastL", 1f).putFloat("lastR", 1f).apply()
            }
            .show()
    }
}
