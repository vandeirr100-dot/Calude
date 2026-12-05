package com.tvmundo.app

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var repo: PlaylistRepository
    private lateinit var favorites: Favorites
    private lateinit var customLists: CustomLists
    private lateinit var adapter: ChannelAdapter

    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var sourceTitle: TextView
    private lateinit var countText: TextView
    private lateinit var search: EditText
    private lateinit var swipe: SwipeRefreshLayout

    private var all: List<Channel> = emptyList()
    private var currentSource: Source? = null
    private var showingFavorites = false
    private var loading = false
    private var lastError: String? = null
    private var loadJob: Job? = null

    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repo = PlaylistRepository(this)
        favorites = Favorites.get(this)
        customLists = CustomLists(this)

        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        sourceTitle = findViewById(R.id.sourceTitle)
        countText = findViewById(R.id.countText)
        search = findViewById(R.id.search)
        swipe = findViewById(R.id.swipe)

        val recycler = findViewById<RecyclerView>(R.id.recycler)
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        recycler.layoutManager = GridLayoutManager(this, max(2, (widthDp / 170f).toInt()))
        adapter = ChannelAdapter(favorites, ::openChannel, ::toggleFavorite)
        recycler.adapter = adapter
        recycler.setHasFixedSize(true)

        findViewById<View>(R.id.btnBrasil).setOnClickListener { loadSource(Sources.BRASIL) }
        findViewById<View>(R.id.btnPortugues).setOnClickListener { loadSource(Sources.PORTUGUES) }
        findViewById<View>(R.id.btnPaises).setOnClickListener { pickCountry() }
        findViewById<View>(R.id.btnCategorias).setOnClickListener { pickCategory() }
        findViewById<View>(R.id.btnMundo).setOnClickListener { loadSource(Sources.MUNDO) }
        findViewById<View>(R.id.btnFavoritos).setOnClickListener { showFavorites() }
        findViewById<View>(R.id.btnListas).setOnClickListener { pickCustomList() }

        search.doAfterTextChanged { applyFilter() }

        swipe.setColorSchemeResources(R.color.accent)
        swipe.setOnRefreshListener {
            val src = currentSource
            if (src != null) loadSource(src, force = true) else showFavorites()
        }

        val lastUrl = prefs.getString("lastUrl", null)
        val lastTitle = prefs.getString("lastTitle", null)
        when {
            prefs.getBoolean("lastFav", false) -> showFavorites()
            lastUrl != null && lastTitle != null -> loadSource(Source(lastTitle, lastUrl))
            else -> loadSource(Sources.BRASIL)
        }

        findViewById<View>(R.id.btnBrasil).requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // o usuário pode ter favoritado/desfavoritado algo no player
        if (showingFavorites) {
            all = favorites.all()
            applyFilter()
        } else {
            adapter.submit(adapter.items)
        }
    }

    private fun loadSource(src: Source, force: Boolean = false) {
        showingFavorites = false
        currentSource = src
        prefs.edit()
            .putString("lastUrl", src.url)
            .putString("lastTitle", src.title)
            .putBoolean("lastFav", false)
            .apply()
        sourceTitle.text = src.title

        loadJob?.cancel()
        loading = true
        lastError = null
        all = emptyList()
        applyFilter()
        if (!swipe.isRefreshing) progress.visibility = View.VISIBLE

        loadJob = lifecycleScope.launch {
            try {
                val res = repo.load(src.url, force)
                all = res.channels
                if (res.offline) toast(getString(R.string.offline_cache))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                all = emptyList()
                lastError = getString(R.string.erro_carregar, e.message ?: e.javaClass.simpleName)
            }
            if (isActive) {
                loading = false
                progress.visibility = View.GONE
                swipe.isRefreshing = false
                applyFilter()
            }
        }
    }

    private fun showFavorites() {
        loadJob?.cancel()
        loading = false
        lastError = null
        progress.visibility = View.GONE
        swipe.isRefreshing = false
        showingFavorites = true
        currentSource = null
        prefs.edit().putBoolean("lastFav", true).apply()
        sourceTitle.text = getString(R.string.favoritos)
        all = favorites.all()
        applyFilter()
    }

    private fun applyFilter() {
        val q = Channel.normalize(search.text.toString().trim())
        val list = if (q.isEmpty()) all else all.filter { it.searchKey.contains(q) }
        adapter.submit(list)
        countText.text = if (loading) getString(R.string.carregando) else getString(R.string.n_canais, list.size)

        val msg = when {
            loading -> null
            lastError != null -> lastError
            list.isEmpty() && showingFavorites && q.isEmpty() -> getString(R.string.sem_favoritos)
            list.isEmpty() -> getString(R.string.nenhum_canal)
            else -> null
        }
        status.text = msg ?: ""
        status.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    private fun openChannel(position: Int) {
        if (position == RecyclerView.NO_POSITION || position >= adapter.items.size) return
        ChannelListHolder.channels = adapter.items
        startActivity(
            Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.EXTRA_INDEX, position)
        )
    }

    private fun toggleFavorite(ch: Channel) {
        val added = favorites.toggle(ch)
        toast(getString(if (added) R.string.fav_add else R.string.fav_rem, ch.name))
        if (showingFavorites) {
            all = favorites.all()
            applyFilter()
        } else {
            adapter.submit(adapter.items)
        }
    }

    private fun pickCountry() {
        val list = Sources.countries()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.escolha_pais)
            .setItems(list.map { it.title }.toTypedArray()) { _, i -> loadSource(list[i]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickCategory() {
        val list = Sources.categories()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.escolha_categoria)
            .setItems(list.map { it.title }.toTypedArray()) { _, i -> loadSource(list[i]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickCustomList() {
        val lists = customLists.all()
        val names = lists.map { it.title } + getString(R.string.adicionar_lista)
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.minhas_listas)
            .setItems(names.toTypedArray()) { _, i ->
                if (i < lists.size) loadSource(lists[i]) else addCustomList()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (lists.isNotEmpty()) {
            builder.setNeutralButton(R.string.remover) { _, _ -> removeCustomList() }
        }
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
