package com.bymesut1

import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
// DomainAyar'ın gerçek paketi depoda farklıysa SADECE bu import satırını düzelt.
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HdUltraIzle : MainAPI() {
    override var mainUrl = DomainAyar.url("HdUltraIzle", "https://hdultraizle.com")
    override var name = "HdUltraIzle"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    override val mainPage = mainPageOf(
        "" to "Son Eklenenler",
        "kategori/aile" to "Aile",
        "kategori/aksiyon" to "Aksiyon",
        "kategori/animasyon" to "Animasyon",
        "kategori/belgesel" to "Belgesel",
        "kategori/bilim-kurgu" to "Bilim Kurgu",
        "kategori/dram" to "Dram",
        "kategori/fantastik" to "Fantastik",
        "kategori/gerilim" to "Gerilim",
        "kategori/gizem" to "Gizem",
        "kategori/komedi" to "Komedi",
        "kategori/korku" to "Korku",
        "kategori/macera" to "Macera",
        "kategori/muzik" to "Müzik",
        "kategori/romantik" to "Romantik",
        "kategori/savas" to "Savaş",
        "kategori/suc" to "Suç",
        "kategori/tarih" to "Tarih",
        "kategori/tv-film" to "TV Film",
        "kategori/vahsi-bati" to "Vahşi Batı",
    )

    // ------------------------------------------------------------------ ANA SAYFA / ARAMA

    private fun pageUrl(path: String, page: Int): String {
        val p = path.trim('/')
        val base = mainUrl.trimEnd('/') + "/" + (if (p.isEmpty()) "" else "$p/")
        return if (page <= 1) base else "${base}page/$page/"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = try {
            listCards(app.get(pageUrl(request.data, page)).document)
        } catch (e: Exception) {
            emptyList()
        }
        return newHomePageResponse(HomePageList(request.name, items), hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/?s=${enc(query)}").document
        return listCards(doc)
    }

    private fun listCards(doc: Document): List<SearchResponse> {
        val els = doc.select("#listehizala .listmovie").ifEmpty { doc.select(".listmovie") }
        return els.mapNotNull { it.toSearch() }.distinctBy { it.url }
    }

    private fun Element.toSearch(): SearchResponse? {
        val a = selectFirst(".film-ismi a") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = a.text().trim()
        if (title.isEmpty()) return null
        val img = selectFirst(".poster img")
        val poster = fixUrlNull(
            img?.attr("data-src")?.takeIf { it.isNotBlank() } ?: img?.attr("src")
        )
        val year = selectFirst(".film-yil")?.text()?.filter { it.isDigit() }?.toIntOrNull()
        return if (isSeries(title, href)) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                this.posterUrl = poster
                this.year = year
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
                this.year = year
            }
        }
    }

    // ------------------------------------------------------------------ BAŞLIK YARDIMCILARI

    private val seasonRegex = Regex("""(?i)(\d+)\s*\.?\s*sezon""")
    private val seriesWordRegex = Regex("""(?i)(\d+\s*\.?\s*sezon|-sezon|dizi)""")

    private fun isSeries(title: String, url: String): Boolean =
        seriesWordRegex.containsMatchIn(title) || seriesWordRegex.containsMatchIn(url.substringAfterLast(mainUrl))

    private fun seasonOf(title: String, url: String): Int =
        seasonRegex.find(title)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""(?i)-(\d+)-sezon""").find(url)?.groupValues?.get(1)?.toIntOrNull()
            ?: 1

    private fun baseName(t: String): String =
        t.replace(seasonRegex, " ")
            .replace(Regex("""\(\s*(19|20)\d{2}\s*\)"""), " ")
            .replace(Regex("""(?i)\b(hbo max|netflix|kanal d|dizisi|dizi|full|izle)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '–', ':')

    private fun tmdbCandidates(rawTitle: String, orig: String?): List<String> {
        val out = LinkedHashSet<String>()
        fun add(s: String?) {
            val c = s
                ?.replace(Regex("""\(\s*(19|20)\d{2}\s*\)"""), " ")
                ?.replace(Regex("""\s(19|20)\d{2}$"""), " ")
                ?.replace(seasonRegex, " ")
                ?.replace(Regex("""(?i)\b(izle|full|hbo max|dizisi|kanal d)\b"""), " ")
                ?.replace(Regex("""\s+"""), " ")
                ?.trim(' ', '-', '–', ':')
            if (!c.isNullOrBlank()) out.add(c)
        }
        add(orig)
        rawTitle.split(Regex("""\s[–—-]\s""")).reversed().forEach { add(it) }
        add(rawTitle)
        return out.toList()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ------------------------------------------------------------------ LOAD

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val rawTitle = doc.selectFirst("h1.title-border")?.text()?.trim().orEmpty()
        if (rawTitle.isEmpty()) return null

        val orig = doc.selectFirst(".bolum-ismi")?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val sitePoster = fixUrlNull(doc.selectFirst(".film-afis img")?.attr("src"))
        val sitePlot = doc.selectFirst("#film-aciklama")?.text()?.trim()
        val siteTags = doc.select("#listelements .elements a").map { it.text().trim() }.filter { it.isNotEmpty() }
        val siteYear = doc.selectFirst("a[href*=/yil/]")?.text()?.trim()?.toIntOrNull()
            ?: Regex("""\(((?:19|20)\d{2})\)""").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()
        val siteTrailer = doc.selectFirst("iframe.trailer-video")?.attr("src")?.takeIf { it.isNotBlank() }
        val siteActors = doc.select(".list-item:has(i.fa-users) a").map { it.text().trim() }.filter { it.isNotEmpty() }
        val recs = doc.select(".singlecontent .listmovie").mapNotNull { it.toSearch() }
            .filter { it.url != url }.distinctBy { it.url }

        val candidates = tmdbCandidates(rawTitle, orig)

        return if (isSeries(rawTitle, url)) {
            loadSeries(url, doc, rawTitle, candidates, sitePoster, sitePlot, siteTags, siteYear, siteTrailer, siteActors, recs)
        } else {
            val tm = findTmdbId("movie", candidates, siteYear)?.let { tmdbMovie(it) }
            val title = baseName(rawTitle).ifEmpty { rawTitle }
            newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = tm?.poster ?: sitePoster
                this.backgroundPosterUrl = tm?.backdrop
                this.year = siteYear ?: tm?.year
                this.plot = tm?.overview?.takeIf { it.isNotBlank() } ?: sitePlot
                this.tags = if (siteTags.isNotEmpty()) siteTags else tm?.genres
                this.duration = tm?.runtime
                tm?.vote?.takeIf { it > 0.0 }?.let { this.score = Score.from10(it) }
                this.actors = buildActors(tm, siteActors)
                this.recommendations = recs
                addTrailer(siteTrailer ?: tm?.trailer)
            }
        }
    }

    private suspend fun loadSeries(
        url: String,
        doc: Document,
        rawTitle: String,
        candidates: List<String>,
        sitePoster: String?,
        sitePlot: String?,
        siteTags: List<String>,
        siteYear: Int?,
        siteTrailer: String?,
        siteActors: List<String>,
        recs: List<SearchResponse>,
    ): LoadResponse {
        val season = seasonOf(rawTitle, url)
        val base = baseName(rawTitle).ifEmpty { rawTitle }

        // Yalnızca sitede bulunan sezonlar: aynı dizinin diğer sezon yazılarını siteden bul.
        val seasonPosts = findSeasonPosts(base, url, season)

        val tmdbId = findTmdbId("tv", candidates, if (season == 1) siteYear else null)
        val tm = tmdbId?.let { tmdbTv(it) }

        val episodes = ArrayList<Episode>()
        for ((sNo, sUrl) in seasonPosts) {
            val sDoc = if (sUrl == url) doc else runCatching { app.get(sUrl).document }.getOrNull() ?: continue
            val parts = parseEpisodes(sDoc, sUrl)
            val tmEps = tmdbId?.let { tmdbSeasonEpisodes(it, sNo) } ?: emptyMap()
            parts.forEach { p ->
                val t = tmEps[p.number]
                episodes.add(
                    newEpisode(p.data) {
                        this.season = sNo
                        this.episode = p.number
                        this.name = t?.name?.takeIf { it.isNotBlank() } ?: "${p.number}. Bölüm"
                        this.posterUrl = t?.still
                        this.description = t?.overview?.takeIf { it.isNotBlank() }
                        t?.air?.let { addDate(it) }
                    }
                )
            }
        }

        val title = tm?.title?.takeIf { it.isNotBlank() } ?: base
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = tm?.poster ?: sitePoster
            this.backgroundPosterUrl = tm?.backdrop
            this.year = tm?.year ?: siteYear
            this.plot = tm?.overview?.takeIf { it.isNotBlank() } ?: sitePlot
            this.tags = if (siteTags.isNotEmpty()) siteTags else tm?.genres
            tm?.vote?.takeIf { it > 0.0 }?.let { this.score = Score.from10(it) }
            this.actors = buildActors(tm, siteActors)
            this.recommendations = recs
            addTrailer(siteTrailer ?: tm?.trailer)
        }
    }

    private suspend fun findSeasonPosts(base: String, currentUrl: String, currentSeason: Int): Map<Int, String> {
        val out = sortedMapOf(currentSeason to currentUrl)
        try {
            val doc = app.get("$mainUrl/?s=${enc(base)}").document
            doc.select("#listehizala .listmovie").forEach { el ->
                val a = el.selectFirst(".film-ismi a") ?: return@forEach
                val t = a.text().trim()
                val h = fixUrl(a.attr("href"))
                if (!isSeries(t, h)) return@forEach
                if (!baseName(t).equals(base, ignoreCase = true)) return@forEach
                val s = seasonOf(t, h)
                if (!out.containsKey(s) && out.size < 20) out[s] = h
            }
        } catch (_: Exception) {
        }
        return out
    }

    // ------------------------------------------------------------------ BÖLÜM AYRIŞTIRMA

    private data class EpPart(val number: Int, val label: String, val data: String)

    private fun parseEpisodes(doc: Document, pageUrl: String): List<EpPart> {
        val labelRx = Regex("""(?i)(\d+)\s*\.?\s*(?:bölüm|bolum|episode|ep)\b""")
        val numOnly = Regex("""^\s*(\d{1,4})\s*$""")
        fun numOf(s: String): Int? =
            labelRx.find(s)?.groupValues?.get(1)?.toIntOrNull()
                ?: numOnly.find(s)?.groupValues?.get(1)?.toIntOrNull()

        val pageParts = ArrayList<Pair<String, String>>()
        doc.selectFirst(".filmplus_sources .sources span.current_dil")?.text()?.trim()
            ?.let { pageParts.add(it to pageUrl) }
        doc.select(".filmplus_sources .sources a.post-page-numbers").forEach { a ->
            val l = (a.selectFirst("span.dil")?.text() ?: a.text()).trim()
            pageParts.add(l to fixUrl(a.attr("href")))
        }

        // 1) Her sayfa parçası bir bölümse (örn. "3. Bölüm")
        val byPage = pageParts.mapNotNull { (l, u) -> numOf(l)?.let { EpPart(it, l, "$u#ep") } }
        if (byPage.isNotEmpty()) return byPage.distinctBy { it.number }.sortedBy { it.number }

        // 2) Aynı sayfadaki iframe'ler bölüm başlığı taşıyorsa
        val byFrame = frames(doc, "").mapIndexedNotNull { i, (l, _) ->
            numOf(l)?.let { EpPart(it, l, "$pageUrl#frame=$i") }
        }
        if (byFrame.isNotEmpty()) return byFrame.distinctBy { it.number }.sortedBy { it.number }

        // 3) Bölüm bilgisi okunamadı: tek parça olarak sun (dizi sayfası örneği ile doğrulanmalı).
        return listOf(EpPart(1, "1. Bölüm", pageUrl))
    }

    /** Sayfadaki oynatıcı iframe'lerini (etiket, adres) olarak döndürür. */
    private fun frames(doc: Document, defaultLabel: String): List<Pair<String, String>> {
        val box = doc.selectFirst(".filmalani .video") ?: doc.selectFirst(".video-container") ?: return emptyList()
        val html = box.html()
        val rx = Regex(
            """<!--\s*baslik:(.*?)-->|<iframe[^>]*?\ssrc=["']([^"']+)["']""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        var label = defaultLabel
        val out = ArrayList<Pair<String, String>>()
        rx.findAll(html).forEach { m ->
            val src = m.groupValues[2]
            if (src.isNotEmpty()) out.add(label to fixUrl(src))
            else label = m.groupValues[1].trim()
        }
        return out
    }

    // ------------------------------------------------------------------ LİNKLER

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val base = data.substringBefore("#")
        val flag = data.substringAfter("#", "")
        val doc = app.get(base, referer = "$mainUrl/").document
        val curLabel = doc.selectFirst(".filmplus_sources .sources span.current_dil")?.text()?.trim().orEmpty()

        val found = ArrayList<Pair<String, String>>()
        val own = frames(doc, curLabel)
        if (flag.startsWith("frame=")) {
            own.getOrNull(flag.removePrefix("frame=").toIntOrNull() ?: -1)?.let { found.add(it) }
        } else {
            found.addAll(own)
        }

        // Film: Türkçe / Altyazılı gibi diğer parçaları da topla (/2/, /3/ ...)
        if (flag.isEmpty()) {
            doc.select(".filmplus_sources .sources a.post-page-numbers").forEach { a ->
                val lbl = (a.selectFirst("span.dil")?.text() ?: a.text()).trim()
                val u = fixUrl(a.attr("href"))
                val d2 = runCatching { app.get(u, referer = "$mainUrl/").document }.getOrNull()
                if (d2 != null) found.addAll(frames(d2, lbl))
            }
        }

        var ok = false
        found.distinctBy { it.second }.forEach { (label, src) ->
            if (resolveBePlayer(src, label, base, subtitleCallback, callback)) {
                ok = true
            } else if (loadExtractor(src, base, subtitleCallback, callback)) {
                ok = true
            }
        }
        return ok
    }

    /**
     * "be-player" tabanlı gömme sayfaları (HotStream): sayfadaki data-config içindeki
     * settings, videoId parolasıyla CryptoJS-AES (EVP_BytesToKey/MD5) şifreli gelir.
     * Çözülünce video_location (ana m3u8) ve altyazılar çıkar.
     *
     * Liste adresi oturum çerezi olmadan 404 verebildiği için çerezler taşınır ve
     * bağlantı yalnızca gerçekten #EXTM3U dönerse eklenir. Dönmezse sayfa WebView'de
     * açılıp oynatıcının kendi yaptığı istek yakalanır.
     */
    private suspend fun resolveBePlayer(
        embedUrl: String,
        label: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val res = app.get(embedUrl, referer = referer, headers = mapOf("User-Agent" to USER_AGENT))
            val attr = res.document.selectFirst("#be-player-config")?.attr("data-config")
                ?.takeIf { it.isNotBlank() } ?: return false
            val cfg = JSONObject(attr)
            val videoId = cfg.optString("videoId")
            val settings = cfg.optString("settings")
            if (videoId.isEmpty() || settings.isEmpty()) return false

            val json = JSONObject(decryptCryptoJs(settings, videoId))
            val origin = URI(embedUrl).let { "${it.scheme}://${it.host}" }

            val subs = json.optJSONArray("strSubtitles")
            if (subs != null) {
                for (i in 0 until subs.length()) {
                    val o = subs.optJSONObject(i) ?: continue
                    if (o.isNull("file")) continue
                    val f = o.optString("file")
                    if (f.isBlank() || f == "null") continue
                    val subUrl = absolute(f, origin)
                    val l = o.optString("label").let { if (it.equals("TR", true)) "Türkçe" else it.ifBlank { "Altyazı" } }
                    subtitleCallback.invoke(SubtitleFile(l, subUrl))
                }
            }

            val sourceName = "HotStream" + if (label.isNotBlank()) " $label" else ""
            val master = json.optString("video_location").takeIf { it.isNotBlank() }
                ?.let { absolute(it, origin) }

            // 1) Doğrudan: gömme sayfasının çerezleriyle
            if (master != null) {
                val headers = playHeaders(embedUrl, origin, cookieHeader(res.cookies, master))
                if (isPlaylist(master, headers)) {
                    emit(sourceName, master, embedUrl, headers, callback)
                    return true
                }
            }

            // 2) Yedek: WebView'de oynatıcının istediği gerçek adresi yakala
            val rx = Regex("""hotstream\.[a-z]+/list/|\.m3u8""")
            val click = "document.querySelector('.jw-icon-display, .vjs-big-play-button, " +
                ".plyr__control--overlaid, #be-player, video')?.click();"
            val caught = app.get(
                embedUrl,
                referer = referer,
                interceptor = WebViewResolver(
                    interceptUrl = rx,
                    userAgent = USER_AGENT,
                    useOkhttp = false,
                    script = click,
                    timeout = 20_000L
                )
            )
            val realUrl = caught.url
            if (!rx.containsMatchIn(realUrl)) {
                Log.d("HdUltra", "WebView liste istegi yakalayamadi: $embedUrl")
                return false
            }

            val webHeaders = caught.okhttpResponse.request.headers.toMap()
                .filterKeys { !it.equals("Range", true) }
                .toMutableMap()
            playHeaders(embedUrl, origin, cookieHeader(res.cookies, realUrl)).forEach { (k, v) ->
                if (webHeaders.keys.none { it.equals(k, true) }) webHeaders[k] = v
            }
            // Tekrar deneme yapılmaz: adres tek kullanımlık olabilir.
            emit(sourceName, realUrl, embedUrl, webHeaders, callback)
            true
        } catch (e: Exception) {
            Log.d("HdUltra", "be-player hatasi: ${e.message}")
            false
        }
    }

    private fun absolute(path: String, origin: String): String = when {
        path.startsWith("http") -> path
        path.startsWith("//") -> "https:$path"
        path.startsWith("/") -> origin + path
        else -> "$origin/$path"
    }

    private fun playHeaders(embedUrl: String, origin: String, cookie: String): Map<String, String> {
        val h = mutableMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "*/*",
            "Referer" to embedUrl,
            "Origin" to origin,
        )
        if (cookie.isNotBlank()) h["Cookie"] = cookie
        return h
    }

    private fun cookieHeader(cookies: Map<String, String>, url: String): String {
        val own = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val web = runCatching { CookieManager.getInstance()?.getCookie(url) }.getOrNull().orEmpty()
        return listOf(own, web).filter { it.isNotBlank() }.joinToString("; ")
    }

    private suspend fun isPlaylist(url: String, headers: Map<String, String>): Boolean = try {
        val r = app.get(url, headers = headers)
        val body = r.text.trimStart()
        Log.d("HdUltra", "liste HTTP ${r.code}: ${body.take(120)}")
        r.code == 200 && body.startsWith("#EXTM3U")
    } catch (e: Exception) {
        Log.d("HdUltra", "liste istegi hatasi: ${e.message}")
        false
    }

    private suspend fun emit(
        sourceName: String,
        url: String,
        embedUrl: String,
        headers: Map<String, String>,
        callback: (ExtractorLink) -> Unit
    ) {
        callback.invoke(
            newExtractorLink(sourceName, sourceName, url, ExtractorLinkType.M3U8) {
                this.referer = embedUrl
                this.headers = headers
                this.quality = Qualities.Unknown.value
            }
        )
    }

    private fun decryptCryptoJs(settingsJson: String, pass: String): String {
        val o = JSONObject(settingsJson)
        val ct = Base64.decode(o.getString("ct"), Base64.DEFAULT)
        val salt = hex(o.getString("s"))
        val iv = hex(o.getString("iv"))
        val md = MessageDigest.getInstance("MD5")
        var block = ByteArray(0)
        var all = ByteArray(0)
        while (all.size < 48) {
            md.reset()
            md.update(block)
            md.update(pass.toByteArray(Charsets.UTF_8))
            md.update(salt)
            block = md.digest()
            all += block
        }
        val key = all.copyOfRange(0, 32)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun hex(s: String): ByteArray =
        s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // ------------------------------------------------------------------ TMDB

    private companion object {
        const val TMDB_KEY = "000316508321ce461cf81e7c6815eec7"
        const val TMDB_API = "https://api.themoviedb.org/3"
        const val IMG = "https://image.tmdb.org/t/p"
    }

    private data class TmdbMeta(
        val title: String?,
        val overview: String?,
        val poster: String?,
        val backdrop: String?,
        val year: Int?,
        val runtime: Int?,
        val vote: Double?,
        val genres: List<String>,
        val cast: List<Triple<String, String?, String?>>,
        val trailer: String?,
    )

    private data class TmdbEp(val name: String?, val overview: String?, val still: String?, val air: String?)

    private suspend fun tmdb(path: String, vararg q: Pair<String, String>): JSONObject? = try {
        val params = (listOf("api_key" to TMDB_KEY, "language" to "tr-TR") + q)
            .joinToString("&") { "${it.first}=${enc(it.second)}" }
        JSONObject(app.get("$TMDB_API$path?$params").text)
    } catch (e: Exception) {
        null
    }

    private suspend fun findTmdbId(kind: String, candidates: List<String>, year: Int?): Int? {
        val yearKey = if (kind == "movie") "year" else "first_air_date_year"
        for (c in candidates) {
            val attempts = if (year != null) listOf(year, null) else listOf<Int?>(null)
            for (y in attempts) {
                val args = ArrayList<Pair<String, String>>()
                args.add("query" to c)
                if (y != null) args.add(yearKey to y.toString())
                val r = tmdb("/search/$kind", *args.toTypedArray()) ?: continue
                val id = r.optJSONArray("results")?.optJSONObject(0)?.optInt("id", 0) ?: 0
                if (id > 0) return id
            }
        }
        return null
    }

    private fun img(path: String?, size: String): String? =
        path?.takeIf { it.isNotBlank() && it != "null" }?.let { "$IMG/$size$it" }

    private fun parseMeta(j: JSONObject, isMovie: Boolean): TmdbMeta {
        val date = j.optString(if (isMovie) "release_date" else "first_air_date")
        val genres = j.optJSONArray("genres")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
        } ?: emptyList()
        val cast = j.optJSONObject("credits")?.optJSONArray("cast")?.let { a ->
            (0 until minOf(a.length(), 30)).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val n = o.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Triple(n, img(o.optString("profile_path"), "w185"), o.optString("character").takeIf { it.isNotBlank() })
            }
        } ?: emptyList()
        val yt = j.optJSONObject("videos")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }
                .firstOrNull { it.optString("site") == "YouTube" && it.optString("type") == "Trailer" }
                ?.optString("key")?.takeIf { it.isNotBlank() }
        }
        return TmdbMeta(
            title = j.optString(if (isMovie) "title" else "name").takeIf { it.isNotBlank() },
            overview = j.optString("overview").takeIf { it.isNotBlank() },
            poster = img(j.optString("poster_path"), "w500"),
            backdrop = img(j.optString("backdrop_path"), "original"),
            year = date.take(4).toIntOrNull(),
            runtime = if (isMovie) j.optInt("runtime", 0).takeIf { it > 0 } else null,
            vote = j.optDouble("vote_average", 0.0),
            genres = genres,
            cast = cast,
            trailer = yt?.let { "https://www.youtube.com/watch?v=$it" },
        )
    }

    private suspend fun tmdbMovie(id: Int): TmdbMeta? =
        tmdb("/movie/$id", "append_to_response" to "credits,videos", "include_video_language" to "tr,en,null")
            ?.let { parseMeta(it, true) }

    private suspend fun tmdbTv(id: Int): TmdbMeta? =
        tmdb("/tv/$id", "append_to_response" to "credits,videos", "include_video_language" to "tr,en,null")
            ?.let { parseMeta(it, false) }

    private suspend fun tmdbSeasonEpisodes(id: Int, season: Int): Map<Int, TmdbEp> {
        val j = tmdb("/tv/$id/season/$season") ?: return emptyMap()
        val arr = j.optJSONArray("episodes") ?: return emptyMap()
        val out = HashMap<Int, TmdbEp>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val n = e.optInt("episode_number", 0)
            if (n <= 0) continue
            out[n] = TmdbEp(
                name = e.optString("name").takeIf { it.isNotBlank() },
                overview = e.optString("overview").takeIf { it.isNotBlank() },
                still = img(e.optString("still_path"), "w300"),
                air = e.optString("air_date").takeIf { it.isNotBlank() && it != "null" },
            )
        }
        return out
    }

    private fun buildActors(tm: TmdbMeta?, siteNames: List<String>): List<ActorData> {
        if (tm != null && tm.cast.isNotEmpty()) {
            return tm.cast.map { (n, i, r) -> ActorData(Actor(n, i), roleString = r) }
        }
        return siteNames.map { ActorData(Actor(it)) }
    }
}
