package com.tvmundo.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Baixa as listas M3U e guarda uma cópia para abrir rápido e funcionar sem internet. */
class PlaylistRepository(private val context: Context) {

    data class Result(val channels: List<Channel>, val offline: Boolean)

    private val maxAgeMs = 6L * 60 * 60 * 1000 // 6 horas

    suspend fun load(url: String, force: Boolean): Result = withContext(Dispatchers.IO) {
        val cache = cacheFile(url)
        if (!force && cache.exists() && System.currentTimeMillis() - cache.lastModified() < maxAgeMs) {
            return@withContext Result(M3uParser.parse(cache.readText()), offline = false)
        }
        try {
            val text = download(url)
            cache.writeText(text)
            Result(M3uParser.parse(text), offline = false)
        } catch (e: Exception) {
            if (cache.exists()) Result(M3uParser.parse(cache.readText()), offline = true) else throw e
        }
    }

    private fun download(url: String): String {
        var current = url
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 45_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "TVMundo/1.0 (Android)")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("HTTP $code")
                    current = URL(URL(current), loc).toString()
                    return@repeat
                }
                if (code == 404) throw IOException(context.getString(R.string.lista_nao_existe))
                if (code !in 200..299) throw IOException("HTTP $code")
                return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Redirecionamentos demais")
    }

    private fun cacheFile(url: String): File {
        val dir = File(context.filesDir, "playlists").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.m3u")
    }
}

/** Canais favoritos (guardados no aparelho). */
class Favorites private constructor(context: Context) {

    companion object {
        @Volatile
        private var instance: Favorites? = null

        fun get(context: Context): Favorites =
            instance ?: synchronized(this) {
                instance ?: Favorites(context.applicationContext).also { instance = it }
            }
    }

    private val prefs = context.getSharedPreferences("favoritos", Context.MODE_PRIVATE)
    private val list: MutableList<Channel> = read()
    private val urls: MutableSet<String> = list.mapTo(HashSet()) { it.url }

    private fun read(): MutableList<Channel> = try {
        val arr = JSONArray(prefs.getString("list", "[]"))
        MutableList(arr.length()) { Channel.fromJson(arr.getJSONObject(it)) }
    } catch (e: Exception) {
        mutableListOf()
    }

    private fun save() {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    @Synchronized
    fun all(): List<Channel> = list.toList()

    fun isFav(url: String): Boolean = url in urls

    /** Retorna true se o canal foi adicionado, false se foi removido. */
    @Synchronized
    fun toggle(ch: Channel): Boolean {
        val added = if (ch.url in urls) {
            list.removeAll { it.url == ch.url }
            urls.remove(ch.url)
            false
        } else {
            list.add(ch)
            urls.add(ch.url)
            true
        }
        save()
        return added
    }
}

/** Listas M3U adicionadas pelo usuário (por URL). */
class CustomLists(context: Context) {
    private val prefs = context.getSharedPreferences("listas", Context.MODE_PRIVATE)

    fun all(): List<Source> = try {
        val arr = JSONArray(prefs.getString("list", "[]"))
        List(arr.length()) {
            val o = arr.getJSONObject(it)
            Source(o.optString("title"), o.optString("url"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(items: List<Source>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("title", it.title).put("url", it.url)) }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    fun add(src: Source) = write(all().filterNot { it.url == src.url } + src)

    fun remove(src: Source) = write(all().filterNot { it.url == src.url })
}
