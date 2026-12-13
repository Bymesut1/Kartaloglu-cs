package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

private data class KedisiSource(
    val id: String,
    val label: String,
    val quality: String,
    val ownerId: Int
)

class HDFilmKedisi : MainAPI() {
    override var mainUrl = DomainAyar.url("HDFilmKedisi", "https://hdfilmkedisi.com")
    override var name = "HDFilmKedisi"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    companion object {
        // true iken link bulunamazsa listede "DEBUG: ..." satırı görünür
        private const val DEBUG = true
        private const val UA =
            "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.46 Mobile Safari/537.36"
    }

    private val siteHeaders = mapOf(
        "User-Agent" to UA,
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8"
    )

    override val mainPage = mainPageOf(
        "/filmler?sort=newest" to "Yeni Eklenenler",
        "/filmler" to "Filmler",
        "/diziler" to "Diziler",
        "/turkce-dublaj" to "Türkçe Dublaj",
        "/turkce-altyazili" to "Türkçe Altyazılı",
        "/imdb-7" to "IMDb 7+",
        "/tur/aile" to "Aile",
        "/tur/aksiyon" to "Aksiyon",
        "/tur/aksiyon-macera" to "Aksiyon & Macera",
        "/tur/animasyon" to "Animasyon",
        "/tur/belgesel" to "Belgesel",
        "/tur/bilim-kurgu" to "Bilim Kurgu",
        "/tur/dram" to "Dram",
        "/tur/fantastik" to "Fantastik",
        "/tur/gerilim" to "Gerilim",
        "/tur/gizem" to "Gizem",
        "/tur/komedi" to "Komedi",
        "/tur/korku" to "Korku",
        "/tur/macera" to "Macera",
        "/tur/muzik" to "Müzik",
        "/tur/romantik" to "Romantik",
        "/tur/savas" to "Savaş",
        "/tur/suc" to "Suç",
        "/tur/tarih" to "Tarih",
        "/tur/western" to "Western"
    )

    // ---------------------------------------------------------------- ANA SAYFA

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = mainUrl + request.data
        val url = if (page <= 1) base
        else base + (if (base.contains("?")) "&" else "?") + "page=$page"
        val doc = app.get(url, headers = siteHeaders).document
        val items = parseCards(doc)
        val maxPage = doc.select("a[href*=page=]").mapNotNull {
            Regex("[?&]page=(\\d+)").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.maxOrNull()
        val hasNext = maxPage != null && page < maxPage
        return newHomePageResponse(request.name, items, hasNext)
    }

    // ---------------------------------------------------------------- ARAMA

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/aranan?q=$q", headers = siteHeaders).document
        return parseCards(doc)
    }

    private fun parseCards(doc: Document): List<SearchResponse> {
        return doc.select("a[href^='/film/'], a[href^='/dizi/']")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = this.attr("href")
        if (!Regex("^/(film|dizi)/[^/#?]+$").matches(href)) return null
        val img = this.selectFirst("img") ?: return null
        val title = img.attr("alt").trim().ifBlank { return null }
        val poster = fixPoster(img.attr("src"))
        val url = fixUrl(href)
        return if (href.startsWith("/dizi/")) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // "/_next/image?url=<tmdb>&w=..." -> doğrudan tmdb adresi
    private fun fixPoster(src: String?): String? {
        if (src.isNullOrBlank()) return null
        val m = Regex("[?&]url=([^&]+)").find(src)
        if (m != null) {
            return try {
                URLDecoder.decode(m.groupValues[1], "UTF-8")
            } catch (e: Exception) {
                null
            }
        }
        return fixUrlNull(src)
    }

    // ---------------------------------------------------------------- DETAY

    override suspend fun load(url: String): LoadResponse? {
        val cleanUrl = url.substringBefore("#").substringBefore("?")
        val res = app.get(cleanUrl, headers = siteHeaders)
        val doc = res.document
        val rsc = rscText(doc)
        val isSeries = cleanUrl.contains("/dizi/")
        val slug = cleanUrl.trimEnd('/').substringAfterLast("/")

        val obj = findItemObject(rsc, slug)
        val ldItem = ldObjects(doc).firstOrNull {
            val t = it.optString("@type")
            t == "Movie" || t == "TVSeries"
        }

        val title = firstNonBlank(
            obj?.optString("title"),
            ldItem?.optString("name"),
            doc.selectFirst("h1")?.text()
        ) ?: return null

        val posterPath = obj?.optString("poster").orEmpty()
        val poster = if (posterPath.startsWith("/")) "https://image.tmdb.org/t/p/w500$posterPath"
        else doc.selectFirst("meta[property=og:image]")?.attr("content")

        val backdropPath = obj?.optString("backdrop").orEmpty()
        val backdrop = if (backdropPath.startsWith("/")) "https://image.tmdb.org/t/p/w1280$backdropPath" else null

        val plot = firstNonBlank(
            obj?.optString("overview"),
            ldItem?.optString("description"),
            doc.selectFirst("meta[name=description]")?.attr("content")
        )

        val year = firstNonBlank(
            obj?.optString("releaseDate"),
            obj?.optString("firstAirDate"),
            ldItem?.optString("datePublished")
        )?.take(4)?.toIntOrNull()

        val tags = mutableListOf<String>()
        obj?.optJSONArray("genres")?.let { g ->
            for (i in 0 until g.length()) {
                val n = g.optJSONObject(i)?.optString("nameTr").orEmpty()
                if (n.isNotBlank()) tags.add(n)
            }
        }

        val actorList = mutableListOf<ActorData>()
        obj?.optJSONArray("cast")?.let { c ->
            for (i in 0 until c.length()) {
                val a = c.optJSONObject(i) ?: continue
                val n = a.optString("name")
                if (n.isBlank()) continue
                val ph = a.optString("photo").takeIf { it.startsWith("/") }
                    ?.let { "https://image.tmdb.org/t/p/w185$it" }
                val role = a.optString("character").takeIf { it.isNotBlank() }
                actorList.add(ActorData(Actor(n, ph), roleString = role))
            }
        }

        val trailer = obj?.optString("trailerUrl")?.takeIf { it.isNotBlank() }
        val duration = obj?.optInt("runtime", 0)?.takeIf { it > 0 }

        return if (isSeries) {
            val episodes = loadEpisodes(cleanUrl, doc)
            newTvSeriesLoadResponse(title, cleanUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.actors = actorList
                if (trailer != null) addTrailer(trailer)
            }
        } else {
            newMovieLoadResponse(title, cleanUrl, TvType.Movie, cleanUrl) {
                this.posterUrl = poster
                this.backgroundPosterUrl = backdrop
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = duration
                this.actors = actorList
                if (trailer != null) addTrailer(trailer)
            }
        }
    }

    private suspend fun loadEpisodes(seriesUrl: String, firstDoc: Document): List<Episode> {
        val seasonNums = firstDoc.select("a[href*='sezon=']").mapNotNull {
            Regex("[?&]sezon=(\\d+)").find(it.attr("href"))?.groupValues?.get(1)?.toIntOrNull()
        }.distinct().sorted().ifEmpty { listOf(1) }

        data class Ep(val s: Int, val e: Int, var name: String?, val url: String, var poster: String?)

        val map = LinkedHashMap<String, Ep>()

        for (s in seasonNums) {
            val doc = try {
                app.get("$seriesUrl?sezon=$s", headers = siteHeaders).document
            } catch (e: Exception) {
                continue
            }

            // 1) JSON-LD (ItemList / TVEpisode)
            for (ld in ldObjects(doc)) {
                if (ld.optString("@type") != "ItemList") continue
                val arr = ld.optJSONArray("itemListElement") ?: continue
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i)?.optJSONObject("item") ?: continue
                    if (item.optString("@type") != "TVEpisode") continue
                    val se = item.optInt("seasonNumber", s)
                    val ep = item.optInt("episodeNumber", -1)
                    val u = item.optString("url")
                    if (ep < 0 || u.isBlank()) continue
                    map["$se-$ep"] = Ep(se, ep, item.optString("alternateName").ifBlank { null }, u, null)
                }
            }

            // 2) bölüm linkleri (yedek + poster)
            for (a in doc.select("a[href*='/bolum-']")) {
                val href = a.attr("href").substringBefore("#").substringBefore("?")
                val m = Regex("/sezon-(\\d+)/bolum-(\\d+)$").find(href) ?: continue
                val se = m.groupValues[1].toInt()
                val ep = m.groupValues[2].toInt()
                val img = a.selectFirst("img")
                val poster = fixPoster(img?.attr("src"))
                val existing = map["$se-$ep"]
                if (existing != null) {
                    if (existing.poster == null) existing.poster = poster
                } else {
                    map["$se-$ep"] = Ep(se, ep, img?.attr("alt")?.ifBlank { null }, fixUrl(href), poster)
                }
            }
        }

        return map.values.sortedWith(compareBy({ it.s }, { it.e })).map { ep ->
            newEpisode(ep.url) {
                this.name = ep.name ?: "${ep.e}. Bölüm"
                this.season = ep.s
                this.episode = ep.e
                this.posterUrl = ep.poster
            }
        }
    }

    // ---------------------------------------------------------------- LİNKLER

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = data.substringBefore("#")
        val dbg = StringBuilder()
        val pageRes = app.get(pageUrl, headers = siteHeaders)
        val doc = pageRes.document
        val rsc = rscText(doc)

        // Tüm isteklerden gelen çerezler burada toplanır, oynatıcıya da verilir
        val jar = LinkedHashMap<String, String>()
        jar.putAll(pageRes.cookies)

        val slug = Regex("/(?:film|dizi)/([^/?#]+)").find(pageUrl)?.groupValues?.get(1).orEmpty()
        val epMatch = Regex("/sezon-(\\d+)/bolum-(\\d+)").find(pageUrl)
        val season = epMatch?.groupValues?.get(1)?.toIntOrNull()
        val episode = epMatch?.groupValues?.get(2)?.toIntOrNull()
        val isEpisode = season != null && episode != null

        val sources = collectSources(rsc, slug, season, episode)
        dbg.append("src=${sources.size} ")

        var found = false

        for (src in sources) {
            val seriesId = if (isEpisode) (findItemObject(rsc, slug)?.optInt("id") ?: 0) else 0

            val paths = mutableListOf<String>()
            if (!isEpisode) {
                paths.add("/api/movies/${src.ownerId}/play")
            } else {
                paths.add("/api/episodes/${src.ownerId}/play")
                if (seriesId > 0) paths.add("/api/series/$seriesId/episodes/${src.ownerId}/play")
            }

            var embedSrc: String? = null
            for (p in paths) {
                embedSrc = tryPlay(p, src.id, pageUrl, jar, dbg)
                if (embedSrc != null) break
            }

            // Bölüm için endpoint bulunamadıysa sitenin JS dosyalarından keşfet
            if (embedSrc == null && isEpisode) {
                val ids = listOf(seriesId, src.ownerId).filter { it > 0 }
                for (t in discoverPlayTemplates(doc)) {
                    val p = fillTemplate(t, ids) ?: continue
                    embedSrc = tryPlay(p, src.id, pageUrl, jar, dbg)
                    if (embedSrc != null) break
                }
            }
            if (embedSrc == null) continue

            // Embed sayfası -> masterUrl + altyazılar
            val embedAbs = fixUrl(embedSrc)
            val embedRes = try {
                app.get(
                    embedAbs,
                    headers = siteHeaders + mapOf("Referer" to pageUrl),
                    cookies = jar.toMap()
                )
            } catch (e: Exception) {
                dbg.append("[embed ERR ${e.message?.take(40)}] ")
                continue
            }
            jar.putAll(embedRes.cookies)

            val er = rscText(embedRes.document).ifBlank { embedRes.text.replace("\\\"", "\"") }
            val master = Regex("\"masterUrl\":\"([^\"]+)\"").find(er)?.groupValues?.get(1)
            val proxy = Regex("\"proxyMasterUrl\":\"([^\"]+)\"").find(er)?.groupValues?.get(1)
            if (master == null) {
                dbg.append("[no masterUrl] ")
                continue
            }

            val cookieHeader = jar.entries.joinToString("; ") { "${it.key}=${it.value}" }
            val linkHeaders = mutableMapOf(
                "Referer" to embedAbs,
                "Origin" to mainUrl,
                "User-Agent" to UA
            )
            if (cookieHeader.isNotBlank()) linkHeaders["Cookie"] = cookieHeader
            dbg.append("[cookies=${jar.keys.joinToString(",")}] ")

            Regex("\"file\":\"([^\"]+)\",\"kind\":\"captions\",\"label\":\"([^\"]+)\"")
                .findAll(er).forEach { m ->
                    val label = when {
                        m.groupValues[2].contains("Forced", true) -> "Türkçe (Forced)"
                        m.groupValues[2].contains("İngilizce", true) -> "English"
                        else -> "Türkçe"
                    }
                    subtitleCallback(
                        newSubtitleFile(label, fixUrl(m.groupValues[1])) {
                            this.headers = linkHeaders
                        }
                    )
                }

            val quality = getQualityFromName(src.quality)

            // Master doğrudan verilir (ses TR/EN ayrı grup, bölersek ses kaybolur)
            callback(
                newExtractorLink(name, "$name ${src.label}", fixUrl(master), ExtractorLinkType.M3U8) {
                    this.referer = embedAbs
                    this.quality = quality
                    this.headers = linkHeaders
                }
            )
            found = true

            if (proxy != null && proxy != master) {
                callback(
                    newExtractorLink(name, "$name ${src.label} (Proxy)", fixUrl(proxy), ExtractorLinkType.M3U8) {
                        this.referer = embedAbs
                        this.quality = quality
                        this.headers = linkHeaders
                    }
                )
            }
        }

        if (!found && DEBUG) {
            callback(
                newExtractorLink(name, "DEBUG: ${dbg.toString().take(180)}", pageUrl, ExtractorLinkType.VIDEO) {
                    this.referer = mainUrl
                }
            )
        }
        return found
    }

    private suspend fun tryPlay(
        path: String,
        sourceId: String,
        pageUrl: String,
        jar: MutableMap<String, String>,
        dbg: StringBuilder
    ): String? {
        return try {
            val r = app.post(
                fixUrl(path),
                headers = siteHeaders + mapOf(
                    "Origin" to mainUrl,
                    "Referer" to pageUrl,
                    "Accept" to "application/json"
                ),
                cookies = jar.toMap(),
                json = mapOf("sourceId" to sourceId)
            )
            jar.putAll(r.cookies)
            dbg.append("[$path ${r.code}] ")
            val j = JSONObject(r.text)
            if (j.optBoolean("ok")) j.optString("src").takeIf { it.isNotBlank() } else null
        } catch (e: Exception) {
            dbg.append("[$path ERR ${e.message?.take(40)}] ")
            null
        }
    }

    private suspend fun discoverPlayTemplates(doc: Document): List<String> {
        val out = linkedSetOf<String>()
        val srcs = doc.select("script[src]").map { it.attr("src") }
            .filter { it.contains("/_next/static/chunks/") }
            .distinct().take(30)
        val re = Regex("/api/[A-Za-z0-9_\\-/]*(?:\\$\\{[^}]*\\}[A-Za-z0-9_\\-/]*)+/play")
        for (s in srcs) {
            val js = try {
                app.get(fixUrl(s), headers = siteHeaders).text
            } catch (e: Exception) {
                continue
            }
            if (!js.contains("/play")) continue
            re.findAll(js).forEach { if (!it.value.contains("/movies/")) out.add(it.value) }
        }
        return out.toList()
    }

    private fun fillTemplate(t: String, ids: List<Int>): String? {
        val ph = Regex("\\$\\{[^}]*\\}")
        val n = ph.findAll(t).count()
        if (n == 0 || n > ids.size) return null
        val use = ids.takeLast(n).iterator()
        return ph.replace(t) { use.next().toString() }
    }

    // ---------------------------------------------------------------- YARDIMCILAR

    private fun firstNonBlank(vararg v: String?): String? =
        v.firstOrNull { !it.isNullOrBlank() }?.trim()

    // Next.js RSC verisi: self.__next_f.push([1,"..."]) parçalarını birleştirir
    private fun rscText(doc: Document): String {
        val sb = StringBuilder()
        for (s in doc.select("script")) {
            val raw = s.data().trim()
            if (!raw.startsWith("self.__next_f.push(")) continue
            try {
                val inner = raw.removePrefix("self.__next_f.push(")
                    .removeSuffix(";").trim().removeSuffix(")")
                val arr = JSONArray(inner)
                if (arr.length() > 1) {
                    val v = arr.opt(1)
                    if (v is String) sb.append(v)
                }
            } catch (_: Exception) {
            }
        }
        return sb.toString()
    }

    private fun ldObjects(doc: Document): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        for (s in doc.select("script[type=application/ld+json]")) {
            val t = s.data().trim()
            try {
                if (t.startsWith("[")) {
                    val a = JSONArray(t)
                    for (i in 0 until a.length()) a.optJSONObject(i)?.let { out.add(it) }
                } else {
                    out.add(JSONObject(t))
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    // {"id":123,"slug":"<slug>", ...} nesnesini bulur
    private fun findItemObject(rsc: String, slug: String): JSONObject? {
        if (slug.isBlank()) return null
        val re = Regex("\\{\"id\":(\\d+),\"slug\":\"" + Regex.escape(slug) + "\"")
        for (m in re.findAll(rsc)) {
            val s = balanced(rsc, m.range.first) ?: continue
            try {
                return JSONObject(s)
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun balanced(text: String, open: Int): String? {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in open until text.length) {
            val c = text[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(open, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun ownerOf(rsc: String, idx: Int): JSONObject? {
        val starts = Regex("\\{\"id\":\\d+,").findAll(rsc.substring(0, idx))
            .map { it.range.first }.toList().asReversed()
        for (st in starts.take(40)) {
            val s = balanced(rsc, st) ?: continue
            if (st + s.length > idx) {
                return try {
                    JSONObject(s)
                } catch (e: Exception) {
                    null
                }
            }
        }
        return null
    }

    private fun parseSources(arr: JSONArray, ownerId: Int): List<KedisiSource> {
        val out = mutableListOf<KedisiSource>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val label = o.optString("label").ifBlank { o.optString("provider").ifBlank { "Kedi Player" } }
            out.add(KedisiSource(id, label, o.optString("quality"), ownerId))
        }
        return out
    }

    private fun collectSources(rsc: String, slug: String, season: Int?, episode: Int?): List<KedisiSource> {
        if (season == null) {
            val o = findItemObject(rsc, slug)
            val arr = o?.optJSONArray("sources")
            if (o != null && arr != null && arr.length() > 0) return parseSources(arr, o.optInt("id"))
        }
        val results = mutableListOf<Pair<JSONObject, JSONArray>>()
        for (m in Regex("\"sources\":\\[\\{").findAll(rsc).take(8)) {
            val owner = ownerOf(rsc, m.range.first) ?: continue
            val arr = owner.optJSONArray("sources") ?: continue
            if (arr.length() > 0) results.add(owner to arr)
        }
        val pick = results.firstOrNull {
            season != null &&
                it.first.optInt("seasonNumber", -1) == season &&
                it.first.optInt("episodeNumber", -1) == episode
        } ?: results.firstOrNull { it.first.has("episodeNumber") } ?: results.firstOrNull()
        return pick?.let { parseSources(it.second, it.first.optInt("id")) } ?: emptyList()
    }
}
