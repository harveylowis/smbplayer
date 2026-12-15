package com.harvey.smbplayer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt

class PlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private lateinit var view: PlayerView
    private lateinit var balanceBtn: TextView
    private var balance = BalanceProcessor()
    private val prefs by lazy { getSharedPreferences("pos", MODE_PRIVATE) }
    private val audioPrefs by lazy { getSharedPreferences("audio", MODE_PRIVATE) }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) = loadGains()
    }

    @Suppress("DEPRECATION")
    private fun rot(): Int = windowManager.defaultDisplay.rotation

    // Level kiri/kanan disimpan terpisah untuk tiap arah rotasi layar
    private fun loadGains() {
        val r = rot()
        balance.left = audioPrefs.getFloat("l$r", 1f)
        balance.right = audioPrefs.getFloat("r$r", 1f)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        view = PlayerView(this).apply {
            setShowSubtitleButton(true)
            controllerShowTimeoutMs = 3000
        }
        balanceBtn = TextView(this).apply {
            text = "🔊 L/R"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(32, 20, 32, 20)
            setBackgroundColor(0x88000000.toInt())
            setOnClickListener { showBalanceDialog() }
        }
        val root = FrameLayout(this)
        root.addView(
            view,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        root.addView(
            balanceBtn,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { topMargin = 48; rightMargin = 48 }
        )
        setContentView(root)
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
            balanceBtn.visibility = v
        })

        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Hindari video/kontrol tertutup notch (LG V50)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val c = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(c.left, c.top, c.right, c.bottom)
            insets
        }
        WindowInsetsControllerCompat(window, root).let {
            it.hide(WindowInsetsCompat.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onStart() {
        super.onStart()
        val uri = intent.data ?: run { finish(); return }

        val bal = BalanceProcessor()
        balance = bal
        loadGains()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .registerDisplayListener(displayListener, null)

        // MediaCodec = decoder hardware (HW acceleration) secara default; software hanya cadangan.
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
        factory.setEnableDecoderFallback(true)

        val p = ExoPlayer.Builder(this, factory).build()
        view.player = p
        p.setMediaItem(MediaItem.fromUri(uri))
        val pos = prefs.getLong(uri.toString(), 0L)
        if (pos > 0) p.seekTo(pos)
        p.prepare()
        p.playWhenReady = true
        player = p
    }

    override fun onStop() {
        super.onStop()
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .unregisterDisplayListener(displayListener)
        val p = player ?: return
        val key = intent.data?.toString()
        if (key != null) {
            val pos = if (p.playbackState == Player.STATE_ENDED) 0L else p.currentPosition
            prefs.edit().putLong(key, pos).apply()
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
            audioPrefs.edit().putFloat("l$r", it).apply()
        }
        slider("Kanan", balance.right) {
            balance.right = it
            audioPrefs.edit().putFloat("r$r", it).apply()
        }
        AlertDialog.Builder(this)
            .setTitle("Level suara (${describe(r)})")
            .setView(col)
            .setPositiveButton("Selesai", null)
            .setNeutralButton("Reset") { _, _ ->
                balance.left = 1f
                balance.right = 1f
                audioPrefs.edit().putFloat("l$r", 1f).putFloat("r$r", 1f).apply()
            }
            .show()
    }
}
