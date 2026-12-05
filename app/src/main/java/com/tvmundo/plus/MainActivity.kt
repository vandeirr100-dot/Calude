package com.tvmundo.plus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        private const val FAV = "__fav"
        private const val ALL = "__all"
        private const val UNDEFINED = "Undefined"
    }

    private lateinit var repo: PlaylistRepository
    private lateinit var favorites: Favorites
    private lateinit var customLists: CustomLists
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var channelAdapter: ChannelRowAdapter

    private lateinit var sourceBtn: TextView
    private lateinit var epgStatus: TextView
    private lateinit var groupTitle: TextView
    private lateinit var countText: TextView
    private lateinit var searchBox: EditText
    private lateinit var channelList: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var previewFrame: FrameLayout
    private lateinit var previewView: PlayerView
    private lateinit var previewMsg: TextView
    private lateinit var pvLogo: ImageView
    private lateinit var pvName: TextView
    private lateinit var pvTitle: TextView
    private lateinit var pvTime: TextView
    private lateinit var pvProgress: ProgressBar
    private lateinit var pvDesc: TextView
    private lateinit var pvNext: TextView
    private lateinit var clock: TextView

    private var playlist: List<Channel> = emptyList()
    private var playlistEpgUrl: String? = null
    private var groups: List<GroupItem> = emptyList()
    private var selectedGroup = ALL
    private var visible: List<Channel> = emptyList()
    private var currentSource: Source? = null
    private var loading = false
    private var lastError: String? = null
    private var loadJob: Job? = null
    private var epgJob: Job? = null

    private var previewPlayer: ExoPlayer? = null
    private var previewChannel: Channel? = null
    private var previewTriedHls = false
    private var pendingPreview: Channel? = null
    private var infoChannel: Channel? = null

    private val handler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }

    private val previewRunnable = Runnable {
        val ch = pendingPreview
        if (ch != null && ch.url != previewChannel?.url) startPreview(ch)
    }

    private val ticker = object : Runnable {
        override fun run() {
            clock.text = timeFmt.format(Date())
            channelAdapter.refresh()
            updateInfo(infoChannel)
            handler.postDelayed(this, 30_000)
        }
    }

    private val previewListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val ch = previewChannel ?: return
            val p = previewPlayer ?: return
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                p.seekToDefaultPosition()
                p.prepare()
                return
            }
            if (!previewTriedHls && !Playback.isHls(ch)) {
                startPreview(ch, forceHls = true)
                return
            }
            previewMsg.setText(R.string.preview_indisponivel)
            previewMsg.visibility = View.VISIBLE
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) previewMsg.visibility = View.GONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repo = PlaylistRepository(this)
        favorites = Favorites.get(this)
        customLists = CustomLists(this)

        sourceBtn = findViewById(R.id.btnSource)
        epgStatus = findViewById(R.id.epgStatus)
        groupTitle = findViewById(R.id.groupTitle)
        countText = findViewById(R.id.countText)
        searchBox = findViewById(R.id.searchBox)
        channelList = findViewById(R.id.channelList)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        previewFrame = findViewById(R.id.previewFrame)
        previewView = findViewById(R.id.previewView)
        previewMsg = findViewById(R.id.previewMsg)
        pvLogo = findViewById(R.id.pvLogo)
        pvName = findViewById(R.id.pvName)
        pvTitle = findViewById(R.id.pvTitle)
        pvTime = findViewById(R.id.pvTime)
        pvProgress = findViewById(R.id.pvProgress)
        pvDesc = findViewById(R.id.pvDesc)
        pvNext = findViewById(R.id.pvNext)
        clock = findViewById(R.id.clock)

        // Tela inteira: esconde as barras do sistema e só afasta o conteúdo do entalhe da câmera
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val c = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(c.left, c.top, c.right, c.bottom)
            insets
        }
        hideSystemUi()

        previewView.useController = false
        previewView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        previewFrame.post {
            val lp = previewFrame.layoutParams
            lp.height = previewFrame.width * 9 / 16
            previewFrame.layoutParams = lp
        }
        previewFrame.setOnClickListener { openPreviewFullscreen() }

        val groupList = findViewById<RecyclerView>(R.id.groupList)
        groupAdapter = GroupAdapter { selectGroup(it.key) }
        groupList.layoutManager = LinearLayoutManager(this)
        groupList.adapter = groupAdapter
        (groupList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        channelAdapter = ChannelRowAdapter(
            favorites,
            onClick = ::onChannelClick,
            onLongClick = ::onChannelLongClick,
            onFocus = ::onChannelFocus,
        )
        channelList.layoutManager = LinearLayoutManager(this)
        channelList.adapter = channelAdapter
        (channelList.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        sourceBtn.setOnClickListener { pickSource() }
        findViewById<View>(R.id.btnSearch).setOnClickListener { toggleSearch() }
        findViewById<View>(R.id.btnSettings).setOnClickListener { openSettings() }
        searchBox.doAfterTextChanged { applyList() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (searchBox.visibility == View.VISIBLE) closeSearch() else finish()
            }
        })

        updateInfo(null)

        val lastUrl = prefs.getString("lastUrl", null)
        val lastTitle = prefs.getString("lastTitle", null)
        if (lastUrl != null && lastTitle != null) loadSource(Source(lastTitle, lastUrl))
        else loadSource(Sources.BRASIL)
    }

    override fun onStart() {
        super.onStart()
        val last = ChannelListHolder.lastChannel
        if (last != null) {
            ChannelListHolder.lastChannel = null
            previewChannel = last
            val i = visible.indexOfFirst { it.url == last.url }
            if (i >= 0) channelList.scrollToPosition(i)
        }
        previewChannel?.let { startPreview(it) }
        handler.post(ticker)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // diálogos e teclado podem trazer as barras de volta
        if (hasFocus) hideSystemUi()
    }

    private fun hideSystemUi() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(previewRunnable)
        previewPlayer?.let {
            previewView.player = null
            it.release()
        }
        previewPlayer = null
    }

    // ---------- Fontes e listas ----------

    private fun loadSource(src: Source, force: Boolean = false) {
        currentSource = src
        prefs.edit().putString("lastUrl", src.url).putString("lastTitle", src.title).apply()
        sourceBtn.text = getString(R.string.fonte_btn, src.title)

        loadJob?.cancel()
        loading = true
        lastError = null
        playlist = emptyList()
        buildGroups()
        applyList()
        progress.visibility = View.VISIBLE

        loadJob = lifecycleScope.launch {
            try {
                val res = repo.load(src.url, force)
                playlist = res.playlist.channels
                playlistEpgUrl = res.playlist.epgUrl
                if (res.offline) toast(getString(R.string.offline_cache))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playlist = emptyList()
                lastError = getString(R.string.erro_carregar, e.message ?: e.javaClass.simpleName)
            }
            if (isActive) {
                loading = false
                progress.visibility = View.GONE
                buildGroups()
                val saved = prefs.getString("group_" + src.url, null)
                selectedGroup = if (saved != null && groups.any { it.key == saved }) saved else ALL
                groupAdapter.submit(groups, selectedGroup)
                applyList()
                channelList.scrollToPosition(0)
                loadEpg()
            }
        }
    }

    private fun buildGroups() {
        val counts = LinkedHashMap<String, Int>()
        for (c in playlist) {
            for (g in c.groups.ifEmpty { listOf(UNDEFINED) }) counts[g] = (counts[g] ?: 0) + 1
        }
        val collator = Collator.getInstance(Locale("pt", "BR"))
        val list = counts.map { GroupItem(it.key, GroupNames.label(it.key), it.value) }
            .sortedWith { a, b -> collator.compare(a.label, b.label) }
        groups = listOf(
            GroupItem(FAV, getString(R.string.favoritos), favorites.all().size),
            GroupItem(ALL, getString(R.string.todos), playlist.size),
        ) + list
        groupAdapter.submit(groups, selectedGroup)
    }

    private fun channelsFor(key: String): List<Channel> = when (key) {
        FAV -> favorites.all()
        ALL -> playlist
        UNDEFINED -> playlist.filter { it.groups.isEmpty() || UNDEFINED in it.groups }
        else -> playlist.filter { key in it.groups }
    }

    private fun selectGroup(key: String) {
        selectedGroup = key
        currentSource?.let { prefs.edit().putString("group_" + it.url, key).apply() }
        groupAdapter.setSelected(key)
        if (searchBox.visibility == View.VISIBLE) closeSearch() else applyList()
        channelList.scrollToPosition(0)
        if (!channelList.isInTouchMode) {
            channelList.post {
                channelList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
    }

    private fun applyList() {
        val raw = searchBox.text.toString().trim()
        val q = Channel.normalize(raw)
        val searching = searchBox.visibility == View.VISIBLE && q.isNotEmpty()
        visible = if (searching) playlist.filter { it.searchKey.contains(q) } else channelsFor(selectedGroup)
        channelAdapter.playingUrl = previewChannel?.url
        channelAdapter.submit(visible)

        groupTitle.text = if (searching) getString(R.string.resultados, raw)
        else groups.firstOrNull { it.key == selectedGroup }?.label.orEmpty()
        countText.text = if (loading) getString(R.string.carregando) else getString(R.string.n_canais, visible.size)

        val msg = when {
            loading -> null
            lastError != null && !(selectedGroup == FAV && visible.isNotEmpty()) -> lastError
            visible.isEmpty() && selectedGroup == FAV && !searching -> getString(R.string.sem_favoritos)
            visible.isEmpty() -> getString(R.string.nenhum_canal)
            else -> null
        }
        status.text = msg.orEmpty()
        status.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    // ---------- Canais ----------

    private fun onChannelFocus(pos: Int) {
        val ch = visible.getOrNull(pos) ?: return
        updateInfo(ch)
        pendingPreview = ch
        handler.removeCallbacks(previewRunnable)
        handler.postDelayed(previewRunnable, 700)
    }

    /** Toque: 1º toque mostra a prévia, 2º abre em tela cheia. Controle remoto: OK abre direto. */
    private fun onChannelClick(pos: Int, v: View) {
        val ch = visible.getOrNull(pos) ?: return
        if (!v.isInTouchMode || ch.url == previewChannel?.url) {
            openFullscreen(visible, pos)
        } else {
            handler.removeCallbacks(previewRunnable)
            startPreview(ch)
        }
    }

    private fun onChannelLongClick(pos: Int) {
        val ch = visible.getOrNull(pos) ?: return
        val added = favorites.toggle(ch)
        toast(getString(if (added) R.string.fav_add else R.string.fav_rem, ch.name))
        groups = groups.map { if (it.key == FAV) it.copy(count = favorites.all().size) else it }
        groupAdapter.submit(groups, selectedGroup)
        if (selectedGroup == FAV) applyList() else channelAdapter.refresh()
    }

    private fun openFullscreen(list: List<Channel>, pos: Int) {
        if (pos !in list.indices) return
        ChannelListHolder.channels = list
        ChannelListHolder.title = groupTitle.text.toString()
        startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_INDEX, pos))
    }

    private fun openPreviewFullscreen() {
        val ch = previewChannel ?: return
        val i = visible.indexOfFirst { it.url == ch.url }
        if (i >= 0) openFullscreen(visible, i) else openFullscreen(listOf(ch), 0)
    }

    private fun startPreview(ch: Channel, forceHls: Boolean = false) {
        previewChannel = ch
        previewTriedHls = forceHls
        val p = previewPlayer ?: ExoPlayer.Builder(this).build().also {
            it.addListener(previewListener)
            previewView.player = it
            previewPlayer = it
        }
        p.setMediaSource(Playback.mediaSource(this, ch, forceHls))
        p.prepare()
        p.playWhenReady = true
        previewMsg.visibility = View.GONE
        channelAdapter.playingUrl = ch.url
        channelAdapter.refresh()
        updateInfo(ch)
    }

    private fun updateInfo(ch: Channel?) {
        infoChannel = ch
        if (ch == null) {
            pvLogo.setImageResource(R.drawable.ic_tv)
            pvName.setText(R.string.escolha_canal)
            pvTitle.text = ""
            pvTime.text = ""
            pvDesc.setText(R.string.dica_uso)
            pvNext.text = ""
            pvProgress.visibility = View.GONE
            return
        }
        pvName.text = ch.name
        pvLogo.load(ch.logo) {
            placeholder(R.drawable.ic_tv)
            error(R.drawable.ic_tv)
            fallback(R.drawable.ic_tv)
        }
        val now = System.currentTimeMillis()
        val (cur, next) = Epg.nowAndNext(ch, now)
        if (cur != null) {
            pvTitle.text = cur.title
            pvTime.text = getString(R.string.horario, timeFmt.format(Date(cur.start)), timeFmt.format(Date(cur.stop)))
            pvProgress.progress = cur.percent(now)
            pvProgress.visibility = View.VISIBLE
            pvDesc.text = cur.desc.orEmpty()
        } else {
            pvTitle.setText(if (Epg.isLoaded) R.string.sem_guia_canal else R.string.sem_guia)
            pvTime.text = listOfNotNull(
                ch.country,
                ch.groups.joinToString(", ") { GroupNames.label(it) }.ifEmpty { null },
            ).joinToString(" · ")
            pvProgress.visibility = View.GONE
            pvDesc.text = ""
        }
        pvNext.text = next?.let { getString(R.string.a_seguir, timeFmt.format(Date(it.start)), it.title) }.orEmpty()
    }

    // ---------- Guia de programação (EPG) ----------

    private fun epgUrl(): String = prefs.getString("epg", null) ?: playlistEpgUrl ?: Epg.DEFAULT_URL

    private fun loadEpg(force: Boolean = false) {
        val url = epgUrl()
        if (!force && Epg.loadedUrl == url) {
            channelAdapter.refresh()
            return
        }
        epgJob?.cancel()
        epgStatus.setText(R.string.guia_carregando)
        epgJob = lifecycleScope.launch {
            try {
                val n = Epg.load(this@MainActivity, url, force)
                epgStatus.text = getString(R.string.guia_ok, n)
                channelAdapter.refresh()
                updateInfo(infoChannel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                epgStatus.setText(R.string.guia_erro)
            }
        }
    }

    private fun openSettings() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val info = TextView(this).apply {
            setText(R.string.guia_explicacao)
            setPadding(0, 0, 0, pad / 2)
        }
        val field = EditText(this).apply {
            setText(prefs.getString("epg", "").orEmpty())
            hint = Epg.DEFAULT_URL
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        box.addView(info)
        box.addView(field)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.guia_titulo)
            .setView(box)
            .setPositiveButton(R.string.salvar_atualizar) { _, _ ->
                val v = field.text.toString().trim()
                prefs.edit().putString("epg", v.ifEmpty { null }).apply()
                loadEpg(force = true)
            }
            .setNeutralButton(R.string.usar_padrao) { _, _ ->
                prefs.edit().remove("epg").apply()
                loadEpg(force = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- Busca ----------

    private fun toggleSearch() {
        if (searchBox.visibility == View.VISIBLE) {
            closeSearch()
            return
        }
        searchBox.visibility = View.VISIBLE
        searchBox.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(searchBox, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeSearch() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(searchBox.windowToken, 0)
        searchBox.setText("")
        searchBox.visibility = View.GONE
        applyList()
    }

    // ---------- Diálogos de fonte ----------

    private fun pickSource() {
        val options = arrayOf(
            getString(R.string.src_brasil),
            getString(R.string.src_portugues),
            getString(R.string.src_mundo),
            getString(R.string.src_pais),
            getString(R.string.src_categoria),
            getString(R.string.src_minhas),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.escolha_fonte)
            .setItems(options) { _, i ->
                when (i) {
                    0 -> loadSource(Sources.BRASIL)
                    1 -> loadSource(Sources.PORTUGUES)
                    2 -> loadSource(Sources.MUNDO)
                    3 -> pickFrom(Sources.countries(), R.string.escolha_pais)
                    4 -> pickFrom(Sources.categories(), R.string.escolha_categoria)
                    else -> pickCustomList()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickFrom(list: List<Source>, title: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(list.map { it.title }.toTypedArray()) { _, i -> loadSource(list[i]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickCustomList() {
        val lists = customLists.all()
        val names = lists.map { it.title } + getString(R.string.adicionar_lista)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.src_minhas)
            .setItems(names.toTypedArray()) { _, i ->
                if (i < lists.size) loadSource(lists[i]) else addCustomList()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (lists.isNotEmpty()) builder.setNeutralButton(R.string.remover) { _, _ -> removeCustomList() }
        builder.show()
    }

    private fun addCustomList() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val nameField = EditText(this).apply {
            setHint(R.string.nome_lista)
            setSingleLine(true)
        }
        val urlField = EditText(this).apply {
            hint = "https://.../lista.m3u"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        box.addView(nameField)
        box.addView(urlField)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.adicionar_lista)
            .setView(box)
            .setPositiveButton(R.string.salvar) { _, _ ->
                val u = urlField.text.toString().trim()
                if (u.startsWith("http://", true) || u.startsWith("https://", true)) {
                    val title = nameField.text.toString().trim().ifEmpty { u.substringAfterLast('/') }
                    val src = Source(title, u)
                    customLists.add(src)
                    loadSource(src)
                } else {
                    toast(getString(R.string.url_invalida))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removeCustomList() {
        val lists = customLists.all()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.remover_qual)
            .setItems(lists.map { it.title }.toTypedArray()) { _, i ->
                customLists.remove(lists[i])
                toast(getString(R.string.lista_removida, lists[i].title))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
