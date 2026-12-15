package com.bymesut1

import android.util.Base64
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class FullHDFilmizle : MainAPI() {
    override var mainUrl = DomainAyar.url("FullHDFilmizle", "https://fullhdfilmizle.now")
    override var name = "FullHDFilmizle"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p/w500"
    private val tmdbBack = "https://image.tmdb.org/t/p/w1280"
    private val tmdbStill = "https://image.tmdb.org/t/p/w300"

    override val mainPage = mainPageOf(
        "/" to "Son Eklenen Filmler",
        "/yabanci-dizi-izle" to "Yabancı Diziler",
        "/yabanci-filmler-izle" to "Yabancı Filmler",
        "/tur/yerli-film-izle" to "Yerli Filmler",
        "/seri-filmler" to "Seri Filmler",
        "/dil/dublaj" to "Türkçe Dublaj",
        "/dil/altyazi" to "Türkçe Altyazılı",
        "/tur/aile-filmleri-izle" to "Aile",
        "/tur/aksiyon-filmleri-izle" to "Aksiyon",
        "/tur/animasyon-filmleri-izle" to "Animasyon",
        "/tur/belgesel-filmleri-izle" to "Belgesel",
        "/tur/bilim-kurgu-filmleri-izle" to "Bilim Kurgu",
        "/tur/biyografi-filmleri-izle" to "Biyografi",
        "/tur/bluray-filmler-izle" to "Blu Ray",
        "/tur/cizgi-filmler-izle" to "Çizgi",
        "/tur/dram-filmleri-izle" to "Dram",
        "/tur/fantastik-filmler-izle" to "Fantastik",
        "/tur/gerilim-filmleri-izle" to "Gerilim",
        "/tur/gizem-filmleri-izle" to "Gizem",
        "/tur/hint-filmleri-izle" to "Hint",
        "/tur/kisa-filmleri-izle" to "Kısa",
        "/tur/komedi-filmleri-izle" to "Komedi",
        "/tur/korku-filmleri-izle" to "Korku",
        "/tur/macera-filmleri-izle" to "Macera",
        "/tur/muzikal-filmler-izle" to "Müzikal",
        "/tur/polisiye-filmleri-izle" to "Polisiye",
        "/tur/psikolojik-filmler-izle" to "Psikolojik",
        "/tur/romantik-filmler-izle" to "Romantik",
        "/tur/savas-filmleri-izle" to "Savaş",
        "/tur/spor-filmleri-izle" to "Spor",
        "/tur/suc-filmleri-izle" to "Suç",
        "/tur/tarih-filmleri-izle" to "Tarih",
        "/tur/western-filmler-izle" to "Western",
        "/tur/tv-filmi" to "TV Filmi",
        "/tur/aksiyon-macera" to "Dizi: Aksiyon & Macera",
        "/tur/bilim-kurgu-fantastik" to "Dizi: Bilim Kurgu & Fantastik",
        "/tur/savas-politika" to "Dizi: Savaş & Politika",
        "/tur/pembe-dizi" to "Dizi: Pembe Dizi",
        "/tur/realite" to "Dizi: Realite",
        "/tur/talk-show" to "Dizi: Talk Show",
        "/tur/cocuk" to "Dizi: Çocuk",
        "/tur/politik" to "Dizi: Politik",
        "/tur/muzik" to "Müzik"
    )

    // Jsoup attr() dönüş tipindeki @Nullable anotasyonu tip çıkarımını bozuyordu
    private fun Element.attrS(name: String): String {
        val v: String? = this.attr(name)
        return v ?: ""
    }

    // ---------------------------------------------------------------- Ana sayfa

    private fun pageUrl(path: String, page: Int): String {
        val p = path.trimEnd('/')
        return if (page <= 1) mainUrl + (if (p.isEmpty()) "/" else p)
        else "$mainUrl$p/sayfa/$page"
    }

    private fun Element.toSearch(): SearchResponse? {
        val a = selectFirst("a.mc-link") ?: return null
        val href: String = a.attrS("href")
        if (href.isBlank()) return null
        val url = fixUrl(href)
        var title: String = selectFirst(".film-title")?.text()?.trim() ?: ""
        if (title.isBlank()) title = a.attrS("title").removeSuffix(" izle").trim()
        if (title.isBlank()) return null
        val img: Element? = selectFirst("img.mc-afis") ?: selectFirst("img")
        var poster: String = ""
        if (img != null) {
            poster = img.attrS("data-src")
            if (poster.isBlank()) poster = img.attrS("src")
        }
        val posterFinal: String? = if (poster.isBlank()) null else poster
        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = fixUrlNull(posterFinal)
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = fixUrlNull(posterFinal)
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(pageUrl(request.data, page)).document
        var cards = doc.select(".movie-grid[data-tab-grid] article.movie-card")
        if (cards.isEmpty()) cards = doc.select("article.movie-card")
        var items = cards.mapNotNull { it.toSearch() }.distinctBy { it.url }
        if (request.data.startsWith("/yabanci-dizi")) {
            items = items.filter { it.url.contains("/dizi/") }
        }
        return newHomePageResponse(request.name, items, hasNext = items.isNotEmpty())
    }

    // ---------------------------------------------------------------- Arama

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.trim().length < 2) return emptyList()
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val txt = app.get(
            "$mainUrl/api/ara?q=$q",
            headers = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "application/json"),
            referer = "$mainUrl/"
        ).text
        val arr = try {
            JSONObject(txt).optJSONArray("results") ?: JSONArray()
        } catch (e: Exception) {
            JSONArray()
        }
        val list = ArrayList<SearchResponse>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val href = o.optString("url")
            if (title.isBlank() || href.isBlank()) continue
            val poster: String? = o.optString("poster").takeIf { it.isNotBlank() }
            val url = fixUrl(href)
            if (href.contains("/dizi/") || o.optString("type") == "dizi") {
                list.add(newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = fixUrlNull(poster)
                })
            } else {
                list.add(newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = fixUrlNull(poster)
                })
            }
        }
        return list.distinctBy { it.url }
    }

    // ---------------------------------------------------------------- Detay

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        return if (url.contains("/dizi/")) loadSeries(url, doc) else loadMovie(url, doc)
    }

    private fun siteCast(doc: Document): List<Pair<Actor, String?>> {
        val result = ArrayList<Pair<Actor, String?>>()
        for (c in doc.select(".cast-card")) {
            val n: String = c.selectFirst(".cc-name")?.text()?.trim() ?: ""
            if (n.isBlank()) continue
            val roleRaw: String = c.selectFirst(".cc-role")?.text()?.trim() ?: ""
            val role: String? = if (roleRaw.isBlank()) null else roleRaw
            val imgEl: Element? = c.selectFirst(".cc-photo img")
            val imgRaw: String = imgEl?.attrS("src") ?: ""
            val img: String? = if (imgRaw.isBlank()) null else imgRaw
            result.add(Pair(Actor(n, fixUrlNull(img)), role))
        }
        return result
    }

    private fun siteTags(doc: Document): List<String> {
        val row = doc.select(".meta-row").firstOrNull {
            it.selectFirst(".mr-label")?.text()?.trim() == "Türler"
        }
        return row?.select("a.chip")?.map { it.text().trim() }?.filter { it.isNotBlank() } ?: emptyList()
    }

    private fun siteTrailer(doc: Document): String? {
        val el: Element? = doc.selectFirst("[data-trailer-modal-open]")
        val id: String = el?.attrS("data-trailer-modal-open") ?: ""
        return if (id.isBlank()) null else "https://www.youtube.com/watch?v=$id"
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title: String = doc.selectFirst("h1.film-title-h1")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim() ?: return null
        val posterEl: Element? = doc.selectFirst(".detail-poster img")
        var poster: String = posterEl?.attrS("src") ?: ""
        if (poster.isBlank()) {
            poster = doc.selectFirst("meta[property=og:image]")?.attrS("content") ?: ""
        }
        val styleAttr: String = doc.selectFirst(".vp-stage")?.attrS("style") ?: ""
        val backdrop: String? = Regex("""url\(['"]?([^'")]+)""").find(styleAttr)?.groupValues?.get(1)
        val plot: String? = doc.selectFirst(".detail-synopsis")?.text()?.trim()
        val year: Int? = doc.selectFirst(".fact-chip[href^=/yil/]")?.text()?.trim()?.toIntOrNull()
        val duration: Int? = doc.select(".fact-chip").map { it.text() }
            .firstOrNull { it.contains("dakika") }
            ?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
        val tags = siteTags(doc)
        val actors = siteCast(doc)
        val trailer = siteTrailer(doc)
        val recs = doc.select(".carousel article.movie-card").mapNotNull { it.toSearch() }
            .distinctBy { it.url }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = fixUrlNull(if (poster.isBlank()) null else poster)
            this.backgroundPosterUrl = fixUrlNull(backdrop)
            this.plot = plot
            this.year = year
            this.duration = duration
            this.tags = tags
            this.recommendations = recs
            if (actors.isNotEmpty()) addActors(actors)
            addTrailer(trailer)
        }
    }

    private suspend fun tmdbGet(path: String): JSONObject? {
        return try {
            val sep = if (path.contains("?")) "&" else "?"
            JSONObject(app.get("$tmdbApi$path${sep}api_key=$tmdbKey").text)
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun tmdbFindSeries(title: String, year: Int?): Int? {
        val q = URLEncoder.encode(title, "UTF-8")
        val tries = ArrayList<String>()
        if (year != null) tries.add("/search/tv?language=tr-TR&query=$q&first_air_date_year=$year")
        tries.add("/search/tv?language=tr-TR&query=$q")
        for (t in tries) {
            val res = tmdbGet(t)?.optJSONArray("results") ?: continue
            if (res.length() == 0) continue
            for (i in 0 until res.length()) {
                val o = res.optJSONObject(i) ?: continue
                if (o.optString("name").equals(title, true) ||
                    o.optString("original_name").equals(title, true)
                ) return o.optInt("id")
            }
            return res.optJSONObject(0)?.optInt("id")
        }
        return null
    }

    private data class SiteEp(val s: Int, val e: Int, val url: String, val title: String)

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1") ?: return null
        val title: String = h1.ownText().trim().ifBlank { h1.text().trim() }
        val year: Int? = h1.selectFirst(".ph-sub")?.text()
            ?.let { Regex("""\d{4}""").find(it)?.value?.toIntOrNull() }
        val posterEl: Element? = doc.selectFirst(".detail-poster img")
        var sitePoster: String = posterEl?.attrS("src") ?: ""
        if (sitePoster.isBlank()) {
            sitePoster = doc.selectFirst("meta[property=og:image]")?.attrS("content") ?: ""
        }
        val sitePlot: String? = doc.selectFirst(".detail-synopsis")?.text()?.trim()
        val siteTagList = siteTags(doc)
        val siteActors = siteCast(doc)
        val siteTrailerUrl = siteTrailer(doc)

        // Sitedeki bölümler (sadece bunlar listelenir)
        val siteEps = ArrayList<SiteEp>()
        for (a in doc.select("a.episode-box")) {
            val href: String = a.attrS("href")
            val m = Regex("""sezon-(\d+)/bolum-(\d+)""").find(href) ?: continue
            val et: String = a.selectFirst(".eb-title")?.text()?.trim() ?: ""
            siteEps.add(SiteEp(m.groupValues[1].toInt(), m.groupValues[2].toInt(), fixUrl(href), et))
        }
        val ordered = siteEps.distinctBy { it.url }.sortedWith(compareBy({ it.s }, { it.e }))

        // TMDB
        val tmdbId = tmdbFindSeries(title, year)
        val detail = tmdbId?.let { tmdbGet("/tv/$it?language=tr-TR&append_to_response=credits,videos") }

        val seasonMap = HashMap<Int, Map<Int, JSONObject>>()
        if (tmdbId != null) {
            for (s in ordered.map { it.s }.distinct()) {
                val sj = tmdbGet("/tv/$tmdbId/season/$s?language=tr-TR")
                val arr = sj?.optJSONArray("episodes") ?: continue
                val m = HashMap<Int, JSONObject>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    m[o.optInt("episode_number")] = o
                }
                seasonMap[s] = m
            }
        }

        val episodes = ordered.map { ep ->
            val t: JSONObject? = seasonMap[ep.s]?.get(ep.e)
            val tName: String = t?.optString("name") ?: ""
            val tOverview: String = t?.optString("overview") ?: ""
            val tStill: String = t?.optString("still_path") ?: ""
            newEpisode(ep.url) {
                this.name = if (tName.isNotBlank()) tName else ep.title.ifBlank { "${ep.e}. Bölüm" }
                this.season = ep.s
                this.episode = ep.e
                this.description = if (tOverview.isBlank()) null else tOverview
                this.posterUrl = if (tStill.isBlank() || tStill == "null") null else tmdbStill + tStill
            }
        }

        var poster: String? = if (sitePoster.isBlank()) null else sitePoster
        var backdrop: String? = null
        var plot: String? = sitePlot
        var tags: List<String> = siteTagList
        var actors: List<Pair<Actor, String?>> = siteActors
        var trailer: String? = siteTrailerUrl
        var yr: Int? = year

        if (detail != null) {
            val pp = detail.optString("poster_path")
            if (pp.isNotBlank() && pp != "null") poster = tmdbImg + pp
            val bp = detail.optString("backdrop_path")
            if (bp.isNotBlank() && bp != "null") backdrop = tmdbBack + bp
            val ov = detail.optString("overview")
            if (ov.isNotBlank()) plot = ov
            val fy = detail.optString("first_air_date").take(4).toIntOrNull()
            if (fy != null) yr = fy
            val g = detail.optJSONArray("genres")
            if (g != null && g.length() > 0) {
                val names = ArrayList<String>()
                for (i in 0 until g.length()) {
                    val n = g.optJSONObject(i)?.optString("name") ?: ""
                    if (n.isNotBlank()) names.add(n)
                }
                if (names.isNotEmpty()) tags = names
            }
            val cast = detail.optJSONObject("credits")?.optJSONArray("cast")
            if (cast != null && cast.length() > 0) {
                val list = ArrayList<Pair<Actor, String?>>()
                for (i in 0 until minOf(cast.length(), 30)) {
                    val c = cast.optJSONObject(i) ?: continue
                    val n = c.optString("name")
                    if (n.isBlank()) continue
                    val prof = c.optString("profile_path")
                    val img: String? = if (prof.isBlank() || prof == "null") null else tmdbImg + prof
                    val ch = c.optString("character")
                    val role: String? = if (ch.isBlank()) null else ch
                    list.add(Pair(Actor(n, img), role))
                }
                if (list.isNotEmpty()) actors = list
            }
            if (trailer == null) {
                val vids = detail.optJSONObject("videos")?.optJSONArray("results")
                if (vids != null) {
                    for (i in 0 until vids.length()) {
                        val v = vids.optJSONObject(i) ?: continue
                        if (v.optString("site") == "YouTube" && v.optString("type") == "Trailer") {
                            trailer = "https://www.youtube.com/watch?v=" + v.optString("key")
                            break
                        }
                    }
                }
            }
        }

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = fixUrlNull(poster)
            this.backgroundPosterUrl = backdrop
            this.plot = plot
            this.year = yr
            this.tags = tags
            if (actors.isNotEmpty()) addActors(actors)
            addTrailer(trailer)
        }
    }

    // ---------------------------------------------------------------- Linkler

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val page = app.get(data, referer = "$mainUrl/")
        val doc = page.document
        val cookies = HashMap<String, String>(page.cookies)

        val embeds = ArrayList<String>()

        val btn: Element? = doc.selectFirst("button.vp-face[data-src-id]")
        if (btn != null) {
            val type: String = btn.attrS("data-src-type")
            val id: String = btn.attrS("data-src-id")
            val key: String = btn.attrS("data-src-token")
            val ajax = mapOf("X-Requested-With" to "XMLHttpRequest", "Accept" to "*/*")

            val tokRes = app.get("$mainUrl/api/token", headers = ajax, referer = data, cookies = cookies)
            cookies.putAll(tokRes.cookies)
            val csrf = try {
                JSONObject(tokRes.text).optString("token")
            } catch (e: Exception) {
                ""
            }

            val viewRes = app.post(
                "$mainUrl/api/view",
                data = mapOf("t" to type, "i" to id, "k" to key, "csrf_token" to csrf),
                headers = ajax,
                referer = data,
                cookies = cookies
            )
            try {
                val j = JSONObject(viewRes.text)
                val emb = j.optString("embed")
                if (emb.startsWith("http")) embeds.add(emb)
                val pr = j.optJSONArray("pr")
                if (pr != null) {
                    for (i in 0 until pr.length()) {
                        val any: Any? = pr.opt(i)
                        var u = ""
                        if (any is String) {
                            u = any
                        } else if (any is JSONObject) {
                            u = any.optString("embed")
                            if (u.isBlank()) u = any.optString("url")
                            if (u.isBlank()) u = any.optString("src")
                        }
                        if (u.startsWith("http")) embeds.add(u)
                    }
                }
            } catch (e: Exception) {
            }
        }

        // Sayfada doğrudan iframe varsa onu da dene
        for (f in doc.select(".player-wrap iframe[src]")) {
            val s: String = f.attrS("src")
            if (s.startsWith("http")) embeds.add(s)
        }

        var found = false
        for (embed in embeds.distinct()) {
            if (embed.contains("vidmixi")) {
                if (resolveVidmixi(embed, subtitleCallback, callback)) found = true
            } else {
                try {
                    loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
                    found = true
                } catch (e: Exception) {
                }
            }
        }
        return found
    }

    private suspend fun resolveVidmixi(
        embed: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val u = URL(embed)
        val base = u.protocol + "://" + u.host
        val html = app.get(embed, referer = "$mainUrl/").text
        val m = Regex("""bePlayer\('([^']+)'\s*,\s*'(\{.*?\})'""", RegexOption.DOT_MATCHES_ALL)
            .find(html) ?: return false
        val pass = m.groupValues[1]
        val enc = try {
            JSONObject(m.groupValues[2])
        } catch (e: Exception) {
            return false
        }
        val plain = try {
            cryptoJsDecrypt(pass, enc.optString("ct"), enc.optString("s"), enc.optString("iv"))
        } catch (e: Exception) {
            return false
        }
        val cfg = try {
            JSONObject(plain)
        } catch (e: Exception) {
            return false
        }

        val subs = cfg.optJSONArray("strSubtitles")
        if (subs != null) {
            for (i in 0 until subs.length()) {
                val s = subs.optJSONObject(i) ?: continue
                val f = s.optString("file")
                if (f.isBlank()) continue
                val full = if (f.startsWith("http")) f else base + (if (f.startsWith("/")) f else "/$f")
                val label = s.optString("label").ifBlank { s.optString("language") }
                subtitleCallback(SubtitleFile(label, full))
            }
        }

        val video = cfg.optString("video_location")
        if (video.isBlank()) return false
        val ref = "$base/"
        callback(
            newExtractorLink(name, "$name Vidmixi", video, ExtractorLinkType.M3U8) {
                this.referer = ref
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("Referer" to ref, "Origin" to base)
            }
        )
        return true
    }

    // ---------------------------------------------------------------- Oynatma listesi onarımı

    // Vidmixi bazı videolarda Int sınırını aşan BANDWIDTH değeri gönderiyor (örn. 3016522000).
    // ExoPlayer bunu okuyamayıp "Source error (2000)" veriyor; liste oynatıcıya gitmeden düzeltilir.
    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? {
        if (!extractorLink.name.endsWith("Vidmixi")) return null

        return Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val body: ResponseBody? = response.body
            // Video parçalarına dokunma, sadece m3u8 listeleri
            if (body == null || !response.isSuccessful || response.peekBody(7).string() != "#EXTM3U") {
                response
            } else {
                val type = body.contentType()
                val fixed = fixBandwidth(body.string())
                response.newBuilder()
                    .removeHeader("Content-Length")
                    .removeHeader("Content-Encoding")
                    .body(fixed.toResponseBody(type))
                    .build()
            }
        }
    }

    private fun fixBandwidth(playlist: String): String {
        // BANDWIDTH ve AVERAGE-BANDWIDTH değerlerinin ikisini de yakalar
        val regex = Regex("""BANDWIDTH=(\d+)""")
        val max = regex.findAll(playlist)
            .mapNotNull { it.groupValues[1].toLongOrNull() }
            .maxOrNull() ?: return playlist
        if (max <= Int.MAX_VALUE) return playlist

        // Kalite sıralaması bozulmasın diye tüm değerler aynı oranda küçültülür
        var divisor = 1000L
        while (max / divisor > Int.MAX_VALUE) divisor *= 1000L

        return regex.replace(playlist) { match ->
            val value = match.groupValues[1].toLongOrNull() ?: 0L
            "BANDWIDTH=${(value / divisor).coerceAtLeast(1L)}"
        }
    }

    private fun hexToBytes(h: String): ByteArray =
        h.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // CryptoJS.AES.decrypt(parola) uyumlu: EvpKDF(MD5, 1 tur) + AES-256-CBC
    private fun cryptoJsDecrypt(pass: String, ctB64: String, saltHex: String, ivHex: String?): String {
        val salt = hexToBytes(saltHex)
        val pw = pass.toByteArray(Charsets.UTF_8)
        val md = MessageDigest.getInstance("MD5")
        val out = ByteArrayOutputStream()
        var block = ByteArray(0)
        while (out.size() < 48) {
            md.reset()
            md.update(block)
            md.update(pw)
            md.update(salt)
            block = md.digest()
            out.write(block)
        }
        val dk = out.toByteArray()
        val key = dk.copyOfRange(0, 32)
        val iv = if (!ivHex.isNullOrBlank()) hexToBytes(ivHex) else dk.copyOfRange(32, 48)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return String(cipher.doFinal(Base64.decode(ctB64, Base64.DEFAULT)), Charsets.UTF_8)
    }
}
