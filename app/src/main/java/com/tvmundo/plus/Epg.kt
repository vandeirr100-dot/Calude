package com.tvmundo.plus

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

data class Program(val start: Long, val stop: Long, val title: String, val desc: String?) {
    fun percent(now: Long): Int {
        val total = stop - start
        if (total <= 0) return 0
        return ((now - start) * 100 / total).coerceIn(0, 100).toInt()
    }
}

/**
 * Guia de programação (EPG) no formato XMLTV (.xml ou .xml.gz).
 * Os canais da lista são ligados ao guia pelo tvg-id ou, se não bater, pelo nome.
 */
object Epg {
    /** Guia público dos canais brasileiros (epgshare01). */
    const val DEFAULT_URL = "https://epgshare01.online/epgshare01/epg_ripper_BR1.xml.gz"

    private const val NONE = ""
    private const val MAX_AGE_MS = 12L * 60 * 60 * 1000

    private val mutex = Mutex()
    private val matchCache = ConcurrentHashMap<String, String>()

    @Volatile var loadedUrl: String? = null
        private set
    @Volatile private var byId: Map<String, List<Program>> = emptyMap()
    @Volatile private var idLower: Map<String, String> = emptyMap()
    @Volatile private var nameToId: Map<String, String> = emptyMap()

    val isLoaded: Boolean get() = byId.isNotEmpty()

    /** Carrega um ou mais guias (separados por vírgula). Retorna quantos canais têm programação. */
    suspend fun load(context: Context, urls: String, force: Boolean): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            val programs = HashMap<String, MutableList<Program>>()
            val names = HashMap<String, String>()
            var lastError: Exception? = null
            for (u in urls.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                try {
                    parseInto(fetch(context, u, force), programs, names)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                }
            }
            if (programs.isEmpty()) {
                lastError?.let { throw it }
            }
            for (list in programs.values) list.sortBy { it.start }
            byId = programs
            idLower = programs.keys.associateBy { it.lowercase() }
            nameToId = names
            matchCache.clear()
            loadedUrl = urls
            programs.size
        }
    }

    fun nowAndNext(ch: Channel, now: Long = System.currentTimeMillis()): Pair<Program?, Program?> {
        val list = programsFor(ch) ?: return Pair(null, null)
        val i = list.indexOfFirst { it.stop > now }
        if (i < 0) return Pair(null, null)
        val cur = list[i]
        return if (cur.start <= now) Pair(cur, list.getOrNull(i + 1)) else Pair(null, cur)
    }

    fun programsFor(ch: Channel): List<Program>? {
        val map = byId
        if (map.isEmpty()) return null
        val cached = matchCache[ch.url]
        if (cached != null) return if (cached == NONE) null else map[cached]
        val id = findId(ch, map)
        matchCache[ch.url] = id ?: NONE
        return if (id == null) null else map[id]
    }

    private fun findId(ch: Channel, map: Map<String, List<Program>>): String? {
        val tvg = ch.tvgId
        if (tvg != null) {
            if (map.containsKey(tvg)) return tvg
            val base = tvg.substringBefore('@')
            if (map.containsKey(base)) return base
            val lower = idLower[base.lowercase()]
            if (lower != null) return lower
        }
        val names = nameToId
        for (k in keys(ch.name)) {
            val id = names[k]
            if (id != null) return id
        }
        if (tvg != null) {
            for (k in keys(tvg.substringBefore('@').substringBeforeLast('.'))) {
                val id = names[k]
                if (id != null) return id
            }
        }
        return null
    }

    private val junk = Regex("\\(.*?\\)|\\[.*?\\]")
    private val quality = Regex("\\b(hd|fhd|uhd|sd|4k|hevc|h265|1080p|720p|576p|480p|360p)\\b")
    private val nonAlnum = Regex("[^a-z0-9]")

    /** Chaves de comparação de nomes: "TV Globo (1080p)" -> ["tvglobo", "globo"]. */
    fun keys(s: String): List<String> {
        val base = Channel.normalize(s).replace(junk, " ").replace(quality, " ").replace(nonAlnum, "")
        if (base.isEmpty()) return emptyList()
        val noTv = base.replace("tv", "")
        return if (noTv.isNotEmpty() && noTv != base) listOf(base, noTv) else listOf(base)
    }

    private fun fetch(context: Context, url: String, force: Boolean): File {
        val dir = File(context.cacheDir, "epg").apply { mkdirs() }
        val file = File(dir, Net.sha1(url) + ".dat")
        val fresh = file.exists() && file.length() > 0 &&
            System.currentTimeMillis() - file.lastModified() < MAX_AGE_MS
        if (!force && fresh) return file
        try {
            val tmp = File(dir, "download.tmp")
            val (conn, input) = Net.open(url)
            try {
                input.use { inp -> tmp.outputStream().use { out -> inp.copyTo(out, 64 * 1024) } }
            } finally {
                conn.disconnect()
            }
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            if (file.exists() && file.length() > 0) return file
            throw e
        }
        return file
    }

    private fun parseInto(
        file: File,
        programs: HashMap<String, MutableList<Program>>,
        names: HashMap<String, String>,
    ) {
        val fmtZone = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val fmtUtc = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        fun time(s: String?): Long {
            if (s == null) return 0L
            val t = s.trim()
            if (t.length < 14) return 0L
            return try {
                val zone = t.substring(14).trim()
                if (zone.isNotEmpty()) fmtZone.parse(t.substring(0, 14) + " " + zone)?.time ?: 0L
                else fmtUtc.parse(t.substring(0, 14))?.time ?: 0L
            } catch (e: Exception) {
                0L
            }
        }

        val now = System.currentTimeMillis()
        val from = now - 3L * 60 * 60 * 1000
        val to = now + 48L * 60 * 60 * 1000

        val raw = BufferedInputStream(FileInputStream(file), 64 * 1024)
        raw.mark(4)
        val b1 = raw.read()
        val b2 = raw.read()
        raw.reset()
        val input: InputStream = if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(raw, 64 * 1024) else raw

        input.use { stream ->
            val p = Xml.newPullParser()
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            p.setInput(stream, null)

            var channelId: String? = null
            var progChannel: String? = null
            var start = 0L
            var stop = 0L
            var title: String? = null
            var desc: String? = null
            var keep = false

            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (p.name) {
                        "channel" -> channelId = p.getAttributeValue(null, "id")
                        "display-name" -> {
                            val id = channelId
                            if (id != null) {
                                for (k in keys(p.nextText())) {
                                    if (!names.containsKey(k)) names[k] = id
                                }
                            }
                        }
                        "programme" -> {
                            progChannel = p.getAttributeValue(null, "channel")
                            start = time(p.getAttributeValue(null, "start"))
                            stop = time(p.getAttributeValue(null, "stop"))
                            title = null
                            desc = null
                            keep = progChannel != null && stop > from && start < to && stop > start
                        }
                        "title" -> if (keep && title == null) title = p.nextText()
                        "desc" -> if (keep && desc == null) desc = p.nextText()
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (p.name) {
                        "channel" -> channelId = null
                        "programme" -> {
                            val id = progChannel
                            if (keep && id != null) {
                                programs.getOrPut(id) { ArrayList() }
                                    .add(Program(start, stop, title?.trim().orEmpty(), desc?.trim()))
                            }
                            keep = false
                        }
                    }
                }
                ev = p.next()
            }
        }
    }
}
