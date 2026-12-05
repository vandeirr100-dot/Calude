package com.tvmundo.plus

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import org.json.JSONObject
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

data class Channel(
    val name: String,
    val url: String,
    val logo: String? = null,
    val group: String? = null,
    val tvgId: String? = null,
    val userAgent: String? = null,
    val referrer: String? = null,
) {
    /** Um canal pode estar em vários grupos ("News;General"). */
    val groups: List<String> = group
        ?.split(';')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()

    /** País pelo tvg-id da iptv-org (ex.: "Globo.br@SD" -> "BR"). */
    val country: String? = tvgId
        ?.substringBefore('@')
        ?.substringAfterLast('.', "")
        ?.takeIf { it.length == 2 }
        ?.uppercase()

    val searchKey: String by lazy {
        normalize(listOfNotNull(name, group, country).joinToString(" "))
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("url", url)
        putOpt("logo", logo)
        putOpt("group", group)
        putOpt("tvgId", tvgId)
        putOpt("ua", userAgent)
        putOpt("ref", referrer)
    }

    companion object {
        private val marks = Regex("\\p{Mn}+")

        fun normalize(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase()

        private fun JSONObject.str(key: String): String? = optString(key, "").ifEmpty { null }

        fun fromJson(o: JSONObject) = Channel(
            name = o.optString("name"),
            url = o.optString("url"),
            logo = o.str("logo"),
            group = o.str("group"),
            tvgId = o.str("tvgId"),
            userAgent = o.str("ua"),
            referrer = o.str("ref"),
        )
    }
}

data class Playlist(val channels: List<Channel>, val epgUrl: String?)

data class GroupItem(val key: String, val label: String, val count: Int)

/** Leitor de listas M3U / M3U8. */
object M3uParser {
    private val attrRegex = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    fun parse(text: String): Playlist {
        val out = ArrayList<Channel>()
        var epgUrl: String? = null
        var info: String? = null
        var ua: String? = null
        var ref: String? = null

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    val attrs = attrs(line)
                    epgUrl = (attrs["x-tvg-url"] ?: attrs["url-tvg"])
                        ?.split(',')?.map { it.trim() }?.firstOrNull { it.startsWith("http") }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    info = line; ua = null; ref = null
                }
                line.startsWith("#EXTVLCOPT", ignoreCase = true) -> {
                    val opt = line.substringAfter(':')
                    when {
                        opt.startsWith("http-user-agent=", true) -> ua = opt.substringAfter('=').trim()
                        opt.startsWith("http-referrer=", true) -> ref = opt.substringAfter('=').trim()
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val inf = info
                    if (inf != null) {
                        out += build(inf, line, ua, ref)
                    } else if (line.startsWith("http", ignoreCase = true)) {
                        out += Channel(name = line.substringAfterLast('/'), url = line)
                    }
                    info = null; ua = null; ref = null
                }
            }
        }
        return Playlist(out, epgUrl)
    }

    private fun attrs(s: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in attrRegex.findAll(s)) map[m.groupValues[1].lowercase()] = m.groupValues[2]
        return map
    }

    private fun build(inf: String, url: String, ua: String?, ref: String?): Channel {
        val comma = nameIndex(inf)
        val attrs = attrs(if (comma >= 0) inf.substring(0, comma) else inf)
        val name = if (comma >= 0) inf.substring(comma + 1).trim() else ""
        return Channel(
            name = name.ifEmpty { attrs["tvg-name"] ?: url.substringAfterLast('/') },
            url = url,
            logo = attrs["tvg-logo"]?.ifBlank { null },
            group = attrs["group-title"]?.ifBlank { null },
            tvgId = attrs["tvg-id"]?.ifBlank { null },
            userAgent = ua ?: attrs["http-user-agent"] ?: attrs["user-agent"],
            referrer = ref ?: attrs["http-referrer"] ?: attrs["referrer"],
        )
    }

    private fun nameIndex(inf: String): Int {
        var inQuote = false
        for (i in inf.indices) {
            val c = inf[i]
            if (c == '"') inQuote = !inQuote
            else if (c == ',' && !inQuote) return i
        }
        return -1
    }
}

/** Lista compartilhada entre a tela principal e o player. */
object ChannelListHolder {
    @Volatile var channels: List<Channel> = emptyList()
    @Volatile var title: String = ""
    /** Último canal assistido em tela cheia (para voltar com ele na prévia). */
    @Volatile var lastChannel: Channel? = null
}

data class Source(val title: String, val url: String)

/** Listas públicas do projeto iptv-org (canais abertos e gratuitos). */
object Sources {
    private const val BASE = "https://iptv-org.github.io/iptv"

    val BRASIL = Source("Brasil", "$BASE/countries/br.m3u")
    val PORTUGUES = Source("Canais em português", "$BASE/languages/por.m3u")
    /** Lista completa agrupada por país. */
    val MUNDO = Source("Mundo (por país)", "$BASE/index.country.m3u")

    fun categories(): List<Source> =
        GroupNames.categoryIds.map { id -> Source(GroupNames.label(id), "$BASE/categories/$id.m3u") }

    fun countries(): List<Source> {
        val ptBR = Locale("pt", "BR")
        val collator = Collator.getInstance(ptBR)
        val list = Locale.getISOCountries().map { code ->
            val name = Locale("", code).getDisplayCountry(ptBR).ifBlank { code }
            val file = if (code == "GB") "uk" else code.lowercase()
            Source(name, "$BASE/countries/$file.m3u")
        }.sortedWith { a, b -> collator.compare(a.title, b.title) }
        return listOf(Source("Internacionais", "$BASE/countries/int.m3u")) + list
    }
}

/** Traduz os nomes de grupos da iptv-org (categorias e países em inglês) para português. */
object GroupNames {
    private val categories = linkedMapOf(
        "news" to "Notícias",
        "sports" to "Esportes",
        "movies" to "Filmes",
        "series" to "Séries",
        "kids" to "Infantil",
        "animation" to "Desenhos",
        "music" to "Música",
        "entertainment" to "Entretenimento",
        "general" to "Variedades",
        "documentary" to "Documentários",
        "education" to "Educação",
        "science" to "Ciência",
        "religious" to "Religiosos",
        "comedy" to "Comédia",
        "cooking" to "Culinária",
        "travel" to "Viagem",
        "outdoor" to "Natureza",
        "lifestyle" to "Estilo de vida",
        "family" to "Família",
        "culture" to "Cultura",
        "classic" to "Clássicos",
        "business" to "Negócios",
        "legislative" to "Legislativo",
        "weather" to "Tempo",
        "auto" to "Automóveis",
        "shop" to "Compras",
        "relax" to "Relaxamento",
        "public" to "Públicos",
        "interactive" to "Interativos",
        "xxx" to "Adulto",
        "undefined" to "Outros",
    )

    val categoryIds: List<String> = categories.keys.filter { it != "undefined" && it != "xxx" && it != "public" && it != "interactive" }

    private val countries: Map<String, String> by lazy {
        val pt = Locale("pt", "BR")
        val map = HashMap<String, String>()
        for (code in Locale.getISOCountries()) {
            val loc = Locale("", code)
            map[loc.getDisplayCountry(Locale.ENGLISH).lowercase()] = loc.getDisplayCountry(pt)
        }
        map["united kingdom"] = Locale("", "GB").getDisplayCountry(pt)
        map["international"] = "Internacionais"
        map
    }

    fun label(raw: String): String {
        val k = raw.trim().lowercase()
        return categories[k] ?: countries[k] ?: raw
    }
}

/** Monta a fonte de mídia (HLS, DASH ou direto) com user-agent e referer do canal. */
@OptIn(UnstableApi::class)
object Playback {
    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    fun mediaSource(context: Context, ch: Channel, forceHls: Boolean): MediaSource {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ch.userAgent ?: DEFAULT_UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        ch.referrer?.let { ref ->
            http.setDefaultRequestProperties(mapOf("Referer" to ref, "Origin" to ref.trimEnd('/')))
        }
        val item = MediaItem.Builder().setUri(ch.url)
        if (forceHls || isHls(ch)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))
            .createMediaSource(item.build())
    }

    fun isHls(ch: Channel) = ch.url.contains(".m3u8", ignoreCase = true)
}
