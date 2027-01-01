package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

class FilmKafasi : MainAPI() {
    override var mainUrl = DomainAyar.url("FilmKafasi", "https://filmkafasi.com")
    override var name = "FilmKafasi"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie)

    override val mainPage = mainPageOf(
        "/filmler" to "Son Eklenen Filmler",
        "/kategori/aksiyon" to "Aksiyon",
        "/kategori/aile" to "Aile",
        "/kategori/animasyon" to "Animasyon",
        "/kategori/belgesel" to "Belgesel",
        "/kategori/bilim-kurgu" to "Bilim-Kurgu",
        "/kategori/drama" to "Dram",
        "/kategori/fantastik" to "Fantastik",
        "/kategori/gerilim" to "Gerilim",
        "/kategori/gizem" to "Gizem",
        "/kategori/komedi" to "Komedi",
        "/kategori/korku" to "Korku",
        "/kategori/macera" to "Macera",
        "/kategori/muzik" to "Müzik",
        "/kategori/romantik" to "Romantik",
        "/kategori/savas" to "Savaş",
        "/kategori/suc" to "Suç",
        "/kategori/tarih" to "Tarih",
        "/kategori/tv-film" to "TV Film",
        "/kategori/western" to "Vahşi Batı",
        "/kategori/yerli-film" to "Yerli Film",
        "/kategori/asya-film" to "Asya Filmleri",
        "/kategori/hint-film" to "Hint Filmleri",
        "/kategori/kore-film" to "Kore Filmleri"
    )

    /** Eski alan adıyla kaydedilmiş bağlantıları güncel adrese taşır. */
    private fun guncel(url: String): String {
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: return url
        return mainUrl + path
    }

    private fun Element.toResult(): SearchResponse? {
        val href = attr("href").takeIf { it.contains("/film/") } ?: return null
        val title = selectFirst(".mc-title")?.text()?.takeIf { it.isNotBlank() } ?: return null
        return newMovieSearchResponse(title, guncel(href), TvType.Movie) {
            posterUrl = selectFirst("img")?.attr("src")
            year = selectFirst(".rd-mc-m span")?.text()?.toIntOrNull()
            score = Score.from10(selectFirst(".rd-mc-m b")?.text())
        }
    }

    private fun Document.results(): List<SearchResponse> =
        select("a.mc[href*=/film/]").mapNotNull { it.toResult() }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) "$mainUrl${request.data}" else "$mainUrl${request.data}/sayfa/$page"
        val items = app.get(url).document.results()
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val text = app.get("$mainUrl/api/search.php?q=$q&type=film&limit=30", referer = "$mainUrl/").text
        val items = JSONObject(text).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val href = item.optString("url").takeIf { it.contains("/film/") } ?: return@mapNotNull null
            val title = item.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            newMovieSearchResponse(title, guncel(fixUrl(href)), TvType.Movie) {
                posterUrl = item.optString("poster").ifBlank { item.optString("img") }.ifBlank { null }
                year = item.optString("year").toIntOrNull()
            }
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = guncel(url)
        val doc = app.get(pageUrl).document

        val movie = doc.select("script[type=application/ld+json]").firstNotNullOfOrNull { s ->
            runCatching { JSONObject(s.data()) }.getOrNull()?.takeIf { it.optString("@type") == "Movie" }
        }
        val title = movie?.optString("name")?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.substringBefore(" (")
            ?: return null

        fun bilgi(label: String): String? =
            doc.select("li").firstOrNull { it.selectFirst("> span")?.text() == label }
                ?.selectFirst("b")?.text()

        // Oyuncular: isim, rol ve görsel sitenin kendi listesinden
        val actors = doc.select("#rdPpl a, .dx-cast a.dx-person").mapNotNull { a ->
            val actorName = a.selectFirst("b")?.text()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val image = a.selectFirst("img")?.attr("src")?.takeIf { it.isNotBlank() }
            Actor(actorName, image) to a.selectFirst("small")?.text()
        }.distinctBy { it.first.name }

        val sure = bilgi("Süre:").orEmpty()
        val saat = Regex("""(\d+)\s*sa""").find(sure)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val dakika = Regex("""(\d+)\s*dk""").find(sure)?.groupValues?.get(1)?.toIntOrNull() ?: 0

        val trailerId = Regex("""youtube\.com\\?/embed\\?/([\w-]{11})""")
            .find(doc.select("[onclick*=openTrailer]").attr("onclick"))?.groupValues?.get(1)

        val backdrop = Regex("""url\(['"]?([^'")]+)""")
            .find(doc.selectFirst("#playerCover")?.attr("style").orEmpty())?.groupValues?.get(1)

        return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
            posterUrl = doc.selectFirst("meta[property=og:image]")?.attr("content")
            backgroundPosterUrl = backdrop
            plot = doc.selectFirst("p.rd-desc")?.text()
            year = movie?.optString("datePublished")?.take(4)?.toIntOrNull()
            tags = doc.select("li.is-g a").map { it.text() }
            score = Score.from10(bilgi("IMDb:"))
            duration = (saat * 60 + dakika).takeIf { it > 0 }
            recommendations = doc.results().filter { it.url != pageUrl }
            addActors(actors)
            if (trailerId != null) addTrailer("https://www.youtube.com/watch?v=$trailerId")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Oynatıcı imzası 5 dakika geçerli olduğu için sayfa her seferinde yeniden alınır
        val pageUrl = guncel(data)
        val page = app.get(pageUrl)
        val buttons = page.document.select("[data-pid][data-ts][data-sig]").distinctBy { it.attr("data-pid") }
        var found = false

        for (button in buttons) {
            runCatching {
                val sig = URLEncoder.encode(button.attr("data-sig"), "UTF-8")
                val token = JSONObject(
                    app.get(
                        "$mainUrl/api/player-token.php?pid=${button.attr("data-pid")}" +
                            "&_t=${button.attr("data-ts")}&_s=$sig",
                        referer = pageUrl,
                        cookies = page.cookies
                    ).text
                )
                val playerUrl = token.optString("url").takeIf { it.startsWith("http") }
                    ?: return@runCatching
                val player = app.get(playerUrl, referer = "$mainUrl/")
                val origin = URI(playerUrl).let { "${it.scheme}://${it.authority}" }
                fun tam(path: String) = if (path.startsWith("http")) path else "$origin/${path.removePrefix("/")}"

                val source = Regex("""knSrc\s*=\s*"([^"]+)"""").find(player.text)?.groupValues?.get(1)
                    ?.replace("\\u0026", "&")?.replace("\\/", "/")
                    ?: return@runCatching
                val streamHeaders = mapOf("Origin" to origin, "Referer" to "$origin/", "User-Agent" to USER_AGENT)

                player.document.select(".subtitle-item[data-url]").forEach { sub ->
                    subtitleCallback(
                        newSubtitleFile(sub.text().trim().ifBlank { "Altyazı" }, tam(sub.attr("data-url"))) {
                            headers = streamHeaders
                        }
                    )
                }

                // Ana liste olduğu gibi verilir: Türkçe/İngilizce ses seçenekleri korunur
                val label = listOf(name, token.optString("name"), token.optString("lang"))
                    .filter { it.isNotBlank() }.joinToString(" - ")
                callback(
                    newExtractorLink(name, label, tam(source), ExtractorLinkType.M3U8) {
                        referer = "$origin/"
                        headers = streamHeaders
                        quality = Qualities.Unknown.value
                    }
                )
                found = true
            }
        }
        return found
    }
}
