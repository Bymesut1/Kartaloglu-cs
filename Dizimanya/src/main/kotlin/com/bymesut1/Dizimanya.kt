package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTMDbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import kotlin.math.abs

class Dizimanya : MainAPI() {
    override var mainUrl = DomainAyar.url("Dizimanya", "https://dizimanya.com")
    override var name = "Dizimanya"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    override val mainPage = mainPageOf(
        "/diziler/?sirala=yeni" to "Yeni Eklenen Diziler",
        "/diziler/?sirala=guncel" to "Son Bölümü Eklenenler",
        "/diziler/?sirala=imdb" to "IMDb Puanı Yüksek",
        "/diziler/?dil=dublaj" to "Türkçe Dublaj",
        "/diziler/?dil=altyazi" to "Türkçe Altyazılı",
        "/yerli-diziler/" to "Yerli Diziler",
        "/asya-dizileri/" to "Asya Dizileri",
        "/efsane-diziler/" to "Efsane Diziler",
        genre("Aile"),
        genre("Aksiyon"),
        genre("Animasyon"),
        genre("Belgesel"),
        genre("Bilim Kurgu"),
        genre("Çocuklar"),
        genre("Dram"),
        genre("Fantazi"),
        genre("Gerçeklik"),
        genre("Gerilim"),
        genre("Gizem"),
        genre("Komedi"),
        genre("Macera"),
        genre("Pembe Dizi"),
        genre("Politik"),
        genre("Savaş"),
        genre("Suç"),
        genre("Talk"),
        genre("Vahşi Batı"),
    )

    private fun genre(tur: String) = "/diziler/?tur%5B%5D=${encode(tur)}" to tur

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")

    // ---------------------------------------------------------------- Liste / arama

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = "$mainUrl${request.data}"
        val url = if (page <= 1) base else {
            base + (if (base.contains("?")) "&" else "?") + "sayfa=$page"
        }
        val doc = app.get(url).document
        val hasNext = doc.selectFirst("a.next.page-numbers") != null
        return newHomePageResponse(request.name, doc.cards(), hasNext)
    }

    private fun Document.cards(): List<SearchResponse> =
        select(".r-arsiv-izgara a.r-card")
            .ifEmpty { select("#content a.r-card") }
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = fixUrlNull(attr("href")) ?: return null
        if (!href.contains("/dizi/")) return null
        val title = selectFirst(".r-cap-t")?.text()?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixUrlNull(selectFirst("img")?.attr("src"))
        val cardYear = selectFirst(".r-cap-s")?.text()?.let { yearOf(it) }
        val imdb = selectFirst(".r-imdb")?.ownText()?.trim()

        return newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
            this.posterUrl = poster
            this.year = cardYear
            this.score = Score.from10(imdb)
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        for (page in 1..3) {
            val suffix = if (page == 1) "" else "&sayfa=$page"
            val doc = app.get("$mainUrl/diziler/?q=${encode(query)}$suffix").document
            results.addAll(doc.cards())
            if (doc.selectFirst("a.next.page-numbers") == null) break
        }
        return results.distinctBy { it.url }
    }

    // ---------------------------------------------------------------- Detay

    private data class SiteEpisode(val url: String, val season: Int, val episode: Int)

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1")?.text()?.removeSuffix(" izle")?.trim() ?: return null
        val sitePoster = fixUrlNull(doc.selectFirst(".r-dposter img")?.attr("src"))
        val sitePlot = doc.selectFirst(".serie-intro p")?.text()?.trim()
        val siteYear = doc.select(".r-meta > span").firstNotNullOfOrNull {
            if (it.text().matches(Regex("""(19|20)\d{2}"""))) it.text().toInt() else null
        }
        val siteImdb = doc.selectFirst(".r-meta .r-imdb")?.ownText()?.trim()
        val siteTags = doc.select(".r-chips a.r-chip[href*=/tur/]").map { it.text().trim() }
        val trailer = doc.selectFirst("iframe.trailer-video")?.attr("src")
        val related = doc.select("a.r-card").mapNotNull { it.toSearchResult() }
            .filter { it.url != url }
            .distinctBy { it.url }

        // Yalnızca sitede bulunan sezon ve bölümler
        val siteEpisodes = doc.select("div.bolumust a[href]").mapNotNull { a ->
            val href = fixUrlNull(a.attr("href")) ?: return@mapNotNull null
            val match = Regex("""(\d+)\.\s*Sezon\s+(\d+)\.\s*Bölüm""")
                .find(a.selectFirst(".r-sr")?.text().orEmpty())
                ?: Regex("""-(\d+)-sezon-(\d+)-bolum""").find(href)
                ?: return@mapNotNull null
            SiteEpisode(href, match.groupValues[1].toInt(), match.groupValues[2].toInt())
        }.distinctBy { it.url }.sortedWith(compareBy({ it.season }, { it.episode }))

        val tmdbId = findTmdbId(title, siteYear, sitePoster)
        val details = tmdbId?.let {
            tmdbGet("/tv/$it", "&append_to_response=aggregate_credits,external_ids")
        }

        // TMDB sezon bilgileri: (sezon, bölüm) -> bölüm verisi
        val tmdbEpisodes = mutableMapOf<Pair<Int, Int>, JSONObject>()
        if (tmdbId != null) {
            siteEpisodes.map { it.season }.distinct().amap { season ->
                season to tmdbGet("/tv/$tmdbId/season/$season")
            }.forEach { (season, json) ->
                val list = json?.optJSONArray("episodes") ?: return@forEach
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    tmdbEpisodes[season to item.optInt("episode_number")] = item
                }
            }
        }

        val episodes = siteEpisodes.map { ep ->
            val info = tmdbEpisodes[ep.season to ep.episode]
            newEpisode(ep.url) {
                this.season = ep.season
                this.episode = ep.episode
                this.name = info?.str("name") ?: "${ep.episode}. Bölüm"
                this.description = info?.str("overview")
                this.posterUrl = info?.str("still_path")?.let { "$tmdbImg/w500$it" }
                this.score = info?.optDouble("vote_average")
                    ?.takeIf { it > 0 }?.let { Score.from10(it) }
                addDate(info?.str("air_date"))
            }
        }

        val tmdbActors = mutableListOf<ActorData>()
        val cast = details?.optJSONObject("aggregate_credits")?.optJSONArray("cast")
        if (cast != null) {
            for (i in 0 until minOf(cast.length(), 30)) {
                val person = cast.optJSONObject(i) ?: continue
                val personName = person.str("name") ?: continue
                val image = person.str("profile_path")?.let { "$tmdbImg/w185$it" }
                val role = person.optJSONArray("roles")?.optJSONObject(0)?.str("character")
                tmdbActors.add(ActorData(Actor(personName, image), roleString = role))
            }
        }

        val tmdbGenres = details?.optJSONArray("genres")?.let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it)?.str("name") }
        }.orEmpty()

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = details?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl =
                details?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" } ?: sitePoster
            this.plot = details?.str("overview") ?: sitePlot
            this.year = details?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
            this.tags = tmdbGenres.ifEmpty { siteTags }
            this.score = details?.optDouble("vote_average")
                ?.takeIf { it > 0 }?.let { Score.from10(it) }
                ?: Score.from10(siteImdb)
            this.showStatus = when (details?.str("status")) {
                "Ended", "Canceled" -> ShowStatus.Completed
                "Returning Series" -> ShowStatus.Ongoing
                else -> null
            }
            this.actors = tmdbActors.ifEmpty { siteActors(doc) }
            this.recommendations = related
            addTMDbId(tmdbId?.toString())
            addImdbId(details?.optJSONObject("external_ids")?.str("imdb_id"))
            addTrailer(trailer)
        }
    }

    /** TMDB eşleşmesi yoksa sitenin JSON-LD verisindeki oyuncu adları. */
    private fun siteActors(doc: Document): List<ActorData> {
        for (script in doc.select("script[type=application/ld+json]")) {
            val graph = runCatching { JSONObject(script.data()).optJSONArray("@graph") }
                .getOrNull() ?: continue
            for (i in 0 until graph.length()) {
                val list = graph.optJSONObject(i)?.optJSONArray("actor") ?: continue
                return (0 until list.length()).mapNotNull { j ->
                    list.optJSONObject(j)?.str("name")?.let { ActorData(Actor(it)) }
                }
            }
        }
        return emptyList()
    }

    // ---------------------------------------------------------------- TMDB

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private suspend fun tmdbGet(path: String, extra: String = ""): JSONObject? = runCatching {
        val response = app.get("$tmdbApi$path?api_key=$tmdbKey&language=tr-TR$extra")
        if (response.code == 200) JSONObject(response.text) else null
    }.getOrNull()

    private fun normalize(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Sitedeki afişler TMDB'den geldiği için önce afiş dosya adı karşılaştırılır,
     * olmazsa ad + yıl. Emin olunamazsa yanlış dizi göstermemek için null döner.
     */
    private suspend fun findTmdbId(title: String, year: Int?, poster: String?): Int? {
        val query = title.replace(Regex("""\(.*?\)"""), "").trim()
        val array = tmdbGet("/search/tv", "&query=${encode(query)}")
            ?.optJSONArray("results") ?: return null
        val results = (0 until array.length()).mapNotNull { array.optJSONObject(it) }

        val posterFile = poster?.substringAfterLast('/')
        results.firstOrNull { it.str("poster_path")?.substringAfterLast('/') == posterFile && posterFile != null }
            ?.let { return it.optInt("id") }

        val wanted = normalize(query)
        return results.firstOrNull { item ->
            val sameName = listOfNotNull(item.str("name"), item.str("original_name"))
                .any { normalize(it) == wanted }
            val itemYear = item.str("first_air_date")?.take(4)?.toIntOrNull()
            sameName && (year == null || itemYear == null || abs(itemYear - year) <= 1)
        }?.optInt("id")
    }

    private fun yearOf(text: String) = Regex("""(19|20)\d{2}""").find(text)?.value?.toIntOrNull()

    // ---------------------------------------------------------------- Oynatıcılar

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val frames = app.get(data).document.select("iframe[src]")
            .filterNot { it.hasClass("trailer-video") }
            .mapNotNull { fixUrlNull(it.attr("src")) }
            .filterNot { it.contains("youtube.com") }
            .distinct()

        var found = false
        for (frame in frames) {
            runCatching {
                resolvePlayer(frame, "$mainUrl/", 0, subtitleCallback) {
                    found = true
                    callback(it)
                }
            }
        }
        return found
    }

    private fun originOf(url: String): String {
        val uri = URI(url)
        return "${uri.scheme}://${uri.host}"
    }

    /** `window.AD = {...}` biçimindeki ayar nesnesini okur. */
    private fun jsConfig(html: String, variable: String): JSONObject? {
        val match = Regex("""window\.$variable\s*=\s*""").find(html) ?: return null
        return runCatching {
            JSONTokener(html.substring(match.range.last + 1)).nextValue() as? JSONObject
        }.getOrNull()
    }

    /** yabancidizim "rplayer" sayfasındaki şifreli (Hunter) JavaScript'i çözer. */
    private fun unpackHunter(html: String): String? = runCatching {
        val match = Regex("""\}\("([A-Za-z]+)",\d+,"([A-Za-z]+)",(\d+),(\d+),\d+\)\)""")
            .find(html) ?: return@runCatching null
        val (payload, alphabet, offsetText, baseText) = match.destructured
        val offset = offsetText.toInt()
        val base = baseText.toInt()
        val bytes = payload.split(alphabet[base]).filter { it.isNotEmpty() }.map { chunk ->
            val digits = chunk.map { alphabet.indexOf(it) }.joinToString("")
            (digits.toInt(base) - offset).toByte()
        }.toByteArray()
        String(bytes, Charsets.UTF_8)
    }.getOrNull()

    private suspend fun emit(
        url: String,
        label: String,
        referer: String,
        headers: Map<String, String>,
        callback: (ExtractorLink) -> Unit
    ) {
        val type = if (url.contains(".mp4") && !url.contains(".m3u8")) {
            ExtractorLinkType.VIDEO
        } else {
            ExtractorLinkType.M3U8
        }
        callback(
            newExtractorLink(name, "$name - $label", url, type) {
                this.referer = referer
                this.headers = headers
                this.quality = Qualities.Unknown.value
            }
        )
    }

    private suspend fun emitSubtitles(
        config: JSONObject,
        pageUrl: String,
        subtitleCallback: (SubtitleFile) -> Unit
    ) {
        val list = config.optJSONArray("subtitles") ?: return
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val file = item.str("url") ?: continue
            val label = item.str("label") ?: item.str("lang") ?: "Altyazı"
            subtitleCallback(newSubtitleFile(label, URI(pageUrl).resolve(file).toString()))
        }
    }

    private suspend fun resolvePlayer(
        url: String,
        referer: String,
        depth: Int,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        if (depth > 3) return
        val html = app.get(url, referer = referer).text
        val origin = originOf(url)

        // 1) yabancidizim "psource": kaynaklar doğrudan parts listesinde
        val parts = jsConfig(html, "PSOURCE_CONFIG")?.optJSONArray("parts")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                var link = part.str("url") ?: continue
                val label = part.str("label") ?: "Kaynak ${i + 1}"
                if (label.equals("message", ignoreCase = true)) continue

                if (link.contains("dygdigital.com") && !link.contains(".m3u8")) {
                    link = JSONObject(app.get(link).text)
                        .optJSONObject("data")?.optJSONObject("flavors")?.str("hls") ?: continue
                }
                emit(link, label, "", mapOf("Origin" to origin), callback)
            }
            return
        }

        // 2) ksdpictures "dzembed": NP_CONFIG içinde sources + subtitles
        val config = jsConfig(html, "NP_CONFIG")
        val sources = config?.optJSONArray("sources")
        if (sources != null && sources.length() > 0) {
            for (i in 0 until sources.length()) {
                val source = sources.optJSONObject(i) ?: continue
                val master = source.str("master") ?: continue
                val label = if (source.str("kind") == "dub") "Dublaj" else source.str("title") ?: "Orijinal"
                emit(URI(url).resolve(master).toString(), label, url, emptyMap(), callback)
            }
            emitSubtitles(config, url, subtitleCallback)
            return
        }

        // 3) yabancidizim "rplayer": şifreli kodun içinden asıl iframe
        val code = unpackHunter(html) ?: html
        val inner = Regex("""iframe\.src\s*=\s*["']([^"']+)""").find(code)?.groupValues?.get(1)
            ?: Regex("""<iframe[^>]+src=["']([^"']+)""").find(code)?.groupValues?.get(1)
        if (inner != null && !inner.contains("youtube.com")) {
            val next = URI(url).resolve(inner.replace("&amp;", "&")).toString()
            resolvePlayer(next, "$origin/", depth + 1, subtitleCallback, callback)
            return
        }

        // 4) pichive ve benzerleri: openPlayer + source2.php
        val playerId = Regex("""openPlayer\(\s*["']([^"']+)""").find(html)?.groupValues?.get(1)
        if (playerId != null) {
            val json = app.get(
                "$origin/source2.php?v=${encode(playerId)}",
                referer = url,
                headers = mapOf("X-Requested-With" to "XMLHttpRequest")
            ).text
            Regex(""""file"\s*:\s*"([^"]+)""").findAll(json)
                .map { it.groupValues[1].replace("\\/", "/").replace("m.php", "master.m3u8") }
                .distinct()
                .toList()
                .forEach { emit(it, "Pichive", url, mapOf("Origin" to origin), callback) }
            return
        }

        // 5) Son çare: sayfadaki m3u8 adresi, o da yoksa hazır çıkarıcılar
        val direct = Regex("""https?:[^"'\s<>]+\.m3u8[^"'\s<>]*""").find(code.replace("\\/", "/"))
        if (direct != null) {
            emit(direct.value, "Kaynak", url, mapOf("Origin" to origin), callback)
        } else {
            loadExtractor(url, referer, subtitleCallback, callback)
        }
    }
}
