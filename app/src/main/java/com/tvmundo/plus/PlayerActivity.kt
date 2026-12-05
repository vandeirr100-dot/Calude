package com.tvmundo.plus

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import coil.load
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tela cheia. Controles:
 *  - toque na tela / OK / ◀ : abre a lista de canais lateral
 *  - ▲ ▼ ou CH+ CH− : troca de canal
 *  - ▶ ou INFO : mostra a barra de informações
 *  - números : digita o número do canal
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INDEX = "index"
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var listOverlay: View
    private lateinit var listRecycler: RecyclerView
    private lateinit var infoBar: View
    private lateinit var infoNumber: TextView
    private lateinit var infoLogo: ImageView
    private lateinit var infoName: TextView
    private lateinit var infoNow: TextView
    private lateinit var infoProgress: ProgressBar
    private lateinit var infoTime: TextView
    private lateinit var infoNext: TextView
    private lateinit var infoClock: TextView
    private lateinit var numberInput: TextView
    private lateinit var errorText: TextView
    private lateinit var adapter: ChannelRowAdapter
    private lateinit var favorites: Favorites

    private var channels: List<Channel> = emptyList()
    private var index = 0
    private var triedHls = false
    private val numberBuffer = StringBuilder()

    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val hideInfo = Runnable { if (errorText.visibility != View.VISIBLE) infoBar.visibility = View.GONE }
    private val commitNumber = Runnable {
        val n = numberBuffer.toString().toIntOrNull()
        numberBuffer.setLength(0)
        numberInput.visibility = View.GONE
        if (n != null && n in 1..channels.size) playIndex(n - 1)
        else Toast.makeText(this, R.string.numero_invalido, Toast.LENGTH_SHORT).show()
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (infoBar.visibility == View.VISIBLE) fillInfo()
            if (listOverlay.visibility == View.VISIBLE) adapter.refresh()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        channels = ChannelListHolder.channels
        index = savedInstanceState?.getInt(EXTRA_INDEX) ?: intent.getIntExtra(EXTRA_INDEX, 0)
        if (channels.isEmpty() || index !in channels.indices) {
            finish()
            return
        }

        favorites = Favorites.get(this)
        playerView = findViewById(R.id.playerView)
        listOverlay = findViewById(R.id.listOverlay)
        listRecycler = findViewById(R.id.listRecycler)
        infoBar = findViewById(R.id.infoBar)
        infoNumber = findViewById(R.id.infoNumber)
        infoLogo = findViewById(R.id.infoLogo)
        infoName = findViewById(R.id.infoName)
        infoNow = findViewById(R.id.infoNow)
        infoProgress = findViewById(R.id.infoProgress)
        infoTime = findViewById(R.id.infoTime)
        infoNext = findViewById(R.id.infoNext)
        infoClock = findViewById(R.id.infoClock)
        numberInput = findViewById(R.id.numberInput)
        errorText = findViewById(R.id.errorText)

        findViewById<TextView>(R.id.listTitle).text = ChannelListHolder.title

        playerView.useController = false
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        playerView.keepScreenOn = true

        // Formato da imagem: Ajustar / Preencher (padrão, sem faixas pretas) / Esticar
        val btnAspect = findViewById<TextView>(R.id.btnAspect)
        val aspectPrefs = getSharedPreferences("app", MODE_PRIVATE)
        var aspect = aspectPrefs.getInt("aspect", 1).coerceIn(0, 2)
        fun applyAspect() {
            playerView.resizeMode = when (aspect) {
                0 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
            btnAspect.setText(
                when (aspect) {
                    0 -> R.string.aspect_fit
                    1 -> R.string.aspect_zoom
                    else -> R.string.aspect_fill
                }
            )
        }
        applyAspect()
        btnAspect.setOnClickListener {
            aspect = (aspect + 1) % 3
            aspectPrefs.edit().putInt("aspect", aspect).apply()
            applyAspect()
            showInfo()
        }

        adapter = ChannelRowAdapter(
            favorites,
            onClick = { pos, _ ->
                hideList()
                if (pos != index) playIndex(pos) else showInfo()
            },
            onLongClick = { pos -> toggleFavorite(pos) },
            onFocus = { },
        )
        listRecycler.layoutManager = LinearLayoutManager(this)
        listRecycler.adapter = adapter
        (listRecycler.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        adapter.submit(channels)

        findViewById<View>(R.id.touchLayer).setOnClickListener {
            if (listOverlay.visibility == View.VISIBLE) hideList() else {
                showInfo()
                showList()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (listOverlay.visibility == View.VISIBLE) hideList() else finish()
            }
        })

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        player?.let {
            playerView.player = null
            it.release()
        }
        player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_INDEX, index)
    }

    private fun hideSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun initPlayer() {
        if (player != null) return
        val p = ExoPlayer.Builder(this).build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = handleError(error)
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) errorText.visibility = View.GONE
            }
        })
        p.playWhenReady = true
        playerView.player = p
        player = p
        play()
        showInfo()
    }

    private fun play(forceHls: Boolean = false) {
        val p = player ?: return
        val ch = channels[index]
        ChannelListHolder.lastChannel = ch
        errorText.visibility = View.GONE
        p.setMediaSource(Playback.mediaSource(this, ch, forceHls))
        p.prepare()
        p.play()
        adapter.playingUrl = ch.url
        adapter.refresh()
    }

    private fun playIndex(i: Int) {
        index = i
        triedHls = false
        play()
        showInfo()
    }

    private fun zap(delta: Int) {
        if (channels.isEmpty()) return
        playIndex(((index + delta) % channels.size + channels.size) % channels.size)
    }

    private fun handleError(error: PlaybackException) {
        val p = player ?: return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val ch = channels[index]
        if (!triedHls && !Playback.isHls(ch)) {
            triedHls = true
            play(forceHls = true)
            return
        }
        errorText.text = getString(R.string.canal_indisponivel, ch.name)
        errorText.visibility = View.VISIBLE
        showInfo()
    }

    // ---------- Sobreposições ----------

    private fun showInfo() {
        fillInfo()
        infoBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 5_000)
    }

    private fun fillInfo() {
        val ch = channels[index]
        infoNumber.text = (index + 1).toString()
        infoName.text = ch.name
        infoClock.text = timeFmt.format(Date())
        infoLogo.load(ch.logo) {
            placeholder(R.drawable.ic_tv)
            error(R.drawable.ic_tv)
            fallback(R.drawable.ic_tv)
        }
        val now = System.currentTimeMillis()
        val (cur, next) = Epg.nowAndNext(ch, now)
        if (cur != null) {
            infoNow.text = cur.title
            infoTime.text = getString(R.string.horario, timeFmt.format(Date(cur.start)), timeFmt.format(Date(cur.stop)))
            infoProgress.progress = cur.percent(now)
            infoProgress.visibility = View.VISIBLE
        } else {
            infoNow.setText(if (Epg.isLoaded) R.string.sem_guia_canal else R.string.sem_guia)
            infoTime.text = ch.groups.joinToString(" · ") { GroupNames.label(it) }
            infoProgress.visibility = View.GONE
        }
        infoNext.text = next?.let { getString(R.string.a_seguir, timeFmt.format(Date(it.start)), it.title) }.orEmpty()
        infoNext.visibility = if (next != null) View.VISIBLE else View.GONE
    }

    private fun showList() {
        listOverlay.visibility = View.VISIBLE
        adapter.refresh()
        (listRecycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(index, 120)
        listRecycler.post {
            listRecycler.findViewHolderForAdapterPosition(index)?.itemView?.requestFocus()
        }
    }

    private fun hideList() {
        listOverlay.visibility = View.GONE
    }

    private fun toggleFavorite(pos: Int) {
        val ch = channels.getOrNull(pos) ?: return
        val added = favorites.toggle(ch)
        Toast.makeText(
            this,
            getString(if (added) R.string.fav_add else R.string.fav_rem, ch.name),
            Toast.LENGTH_SHORT
        ).show()
        adapter.refresh()
    }

    private fun onNumber(digit: Int) {
        if (numberBuffer.length >= 5) return
        numberBuffer.append(digit)
        numberInput.text = numberBuffer.toString()
        numberInput.visibility = View.VISIBLE
        handler.removeCallbacks(commitNumber)
        handler.postDelayed(commitNumber, 1_500)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && channels.isNotEmpty()) {
            val k = event.keyCode
            if (k in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) {
                onNumber(k - KeyEvent.KEYCODE_0)
                return true
            }
            if (k in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) {
                onNumber(k - KeyEvent.KEYCODE_NUMPAD_0)
                return true
            }
            when (k) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    zap(+1); return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    zap(-1); return true
                }
                KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_GUIDE -> {
                    showInfo(); return true
                }
            }
            if (listOverlay.visibility != View.VISIBLE) {
                when (k) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        zap(-1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        zap(+1); return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_LEFT -> {
                        showList(); return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        showInfo(); return true
                    }
                }
            } else if (k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                hideList()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
