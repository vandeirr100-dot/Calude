package com.tvmundo.app

import org.json.JSONObject
import java.text.Normalizer

data class Channel(
    val name: String,
    val url: String,
    val logo: String? = null,
    val group: String? = null,
    val tvgId: String? = null,
    val userAgent: String? = null,
    val referrer: String? = null,
) {
    /** Código do país extraído do tvg-id da iptv-org (ex.: "Globo.br@SD" -> "BR"). */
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

/** Leitor de listas M3U / M3U8 (formato usado pela iptv-org e pela maioria das listas IPTV). */
object M3uParser {
    private val attrRegex = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    fun parse(text: String): List<Channel> {
        val out = ArrayList<Channel>()
        var info: String? = null
        var ua: String? = null
        var ref: String? = null

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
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
        return out
    }

    private fun build(inf: String, url: String, ua: String?, ref: String?): Channel {
        val comma = nameIndex(inf)
        val attrPart = if (comma >= 0) inf.substring(0, comma) else inf
        val name = if (comma >= 0) inf.substring(comma + 1).trim() else ""
        val attrs = HashMap<String, String>()
        for (m in attrRegex.findAll(attrPart)) {
            attrs[m.groupValues[1].lowercase()] = m.groupValues[2]
        }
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

    /** Posição da vírgula que separa os atributos do nome (ignorando vírgulas entre aspas). */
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

/** Lista atual de canais, compartilhada entre a tela principal e o player (para trocar de canal). */
object ChannelListHolder {
    @Volatile
    var channels: List<Channel> = emptyList()
}
