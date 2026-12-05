package com.tvmundo.app

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INDEX = "index"
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var channelName: TextView
    private lateinit var errorText: TextView
    private lateinit var btnFav: ImageButton
    private lateinit var favorites: Favorites

    private var channels: List<Channel> = emptyList()
    private var index = 0
    private var triedHlsFallback = false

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
        topBar = findViewById(R.id.topBar)
        channelName = findViewById(R.id.channelName)
        errorText = findViewById(R.id.errorText)
        btnFav = findViewById(R.id.btnFav)

        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        playerView.controllerShowTimeoutMs = 3500
        playerView.keepScreenOn = true
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                topBar.visibility = if (errorText.visibility == View.VISIBLE) View.VISIBLE else visibility
            }
        )

        findViewById<View>(R.id.btnPrev).setOnClickListener { zap(-1) }
        findViewById<View>(R.id.btnNext).setOnClickListener { zap(+1) }
        btnFav.setOnClickListener { toggleFavorite() }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
    }

    override fun onStart() {
        super.onStart()
        initPlayer()
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
    }

    override fun onStop() {
        super.onStop()
        releasePlayer()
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
            override fun onPlayerError(error: PlaybackException) {
                handleError(error)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    errorText.visibility = View.GONE
                }
            }
        })
        p.playWhenReady = true
        playerView.player = p
        player = p
        playCurrent()
    }

    private fun releasePlayer() {
        player?.let {
            playerView.player = null
            it.release()
        }
        player = null
    }

    private fun playCurrent(forceHls: Boolean = false) {
        val p = player ?: return
        val ch = channels[index]
        channelName.text = getString(R.string.canal_titulo, index + 1, channels.size, ch.name)
        updateFavIcon()
        errorText.visibility = View.GONE

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ch.userAgent ?: DEFAULT_UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        ch.referrer?.let { ref ->
            http.setDefaultRequestProperties(mapOf("Referer" to ref, "Origin" to ref.trimEnd('/')))
        }
        val factory = DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))

        val item = MediaItem.Builder().setUri(ch.url)
        if (forceHls || ch.url.contains(".m3u8", ignoreCase = true)) {
            item.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        p.setMediaSource(factory.createMediaSource(item.build()))
        p.prepare()
        p.play()
        playerView.showController()
    }

    private fun handleError(error: PlaybackException) {
        val p = player ?: return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val ch = channels[index]
        // muitos links IPTV são HLS sem ".m3u8" no endereço: tenta de novo como HLS
        if (!triedHlsFallback && !ch.url.contains(".m3u8", ignoreCase = true)) {
            triedHlsFallback = true
            playCurrent(forceHls = true)
            return
        }
        errorText.text = getString(R.string.canal_indisponivel, ch.name)
        errorText.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
    }

    private fun zap(delta: Int) {
        if (channels.isEmpty()) return
        index = ((index + delta) % channels.size + channels.size) % channels.size
        triedHlsFallback = false
        playCurrent()
    }

    private fun toggleFavorite() {
        val ch = channels[index]
        val added = favorites.toggle(ch)
        Toast.makeText(
            this,
            getString(if (added) R.string.fav_add else R.string.fav_rem, ch.name),
            Toast.LENGTH_SHORT
        ).show()
        updateFavIcon()
    }

    private fun updateFavIcon() {
        val fav = favorites.isFav(channels[index].url)
        btnFav.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_border)
    }

    /** Controle remoto: CH+/CH- ou ▲/▼ (com o menu escondido) trocam de canal. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && channels.isNotEmpty()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    zap(+1); return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    zap(-1); return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> if (!playerView.isControllerFullyVisible) {
                    zap(+1); return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (!playerView.isControllerFullyVisible) {
                    zap(-1); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
