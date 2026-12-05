package com.tvmundo.app

import java.text.Collator
import java.util.Locale

data class Source(val title: String, val url: String)

/**
 * Listas públicas do projeto iptv-org (https://github.com/iptv-org/iptv),
 * que reúne canais de TV abertos e gratuitos do mundo todo.
 */
object Sources {
    private const val BASE = "https://iptv-org.github.io/iptv"

    val BRASIL = Source("Brasil", "$BASE/countries/br.m3u")
    val PORTUGUES = Source("Canais em português", "$BASE/languages/por.m3u")
    val MUNDO = Source("Mundo (todos os canais)", "$BASE/index.m3u")

    private val categoryList = listOf(
        "news" to "Notícias",
        "sports" to "Esportes",
        "movies" to "Filmes",
        "series" to "Séries",
        "kids" to "Infantil",
        "animation" to "Desenhos / Animação",
        "music" to "Música",
        "entertainment" to "Entretenimento",
        "general" to "Variedades / Geral",
        "documentary" to "Documentários",
        "education" to "Educação",
        "science" to "Ciência",
        "religious" to "Religiosos",
        "comedy" to "Comédia",
        "cooking" to "Culinária",
        "travel" to "Viagem",
        "outdoor" to "Natureza / Ao ar livre",
        "lifestyle" to "Estilo de vida",
        "family" to "Família",
        "culture" to "Cultura",
        "classic" to "Clássicos",
        "business" to "Negócios",
        "legislative" to "Legislativo / Governo",
        "weather" to "Tempo",
        "auto" to "Automóveis",
        "shop" to "Compras",
        "relax" to "Relaxamento",
    )

    fun categories(): List<Source> =
        categoryList.map { (id, name) -> Source(name, "$BASE/categories/$id.m3u") }

    fun countries(): List<Source> {
        val ptBR = Locale("pt", "BR")
        val collator = Collator.getInstance(ptBR)
        val list = Locale.getISOCountries().map { code ->
            val name = Locale("", code).getDisplayCountry(ptBR).ifBlank { code }
            // a iptv-org usa "uk" para o Reino Unido
            val file = if (code == "GB") "uk" else code.lowercase()
            Source(name, "$BASE/countries/$file.m3u")
        }.sortedWith { a, b -> collator.compare(a.title, b.title) }
        return listOf(Source("Internacionais", "$BASE/countries/int.m3u")) + list
    }
}
