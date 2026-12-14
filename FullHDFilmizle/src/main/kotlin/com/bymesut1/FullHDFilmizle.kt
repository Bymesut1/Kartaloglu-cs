package com.bymesut1

import android.util.Base64
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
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

    // ---------------------------------------------------------------- Ana sayfa

    private fun pageUrl(path: String, page: Int): String {
        val p = path.trimEnd('/')
        return if (page <= 1) mainUrl + (if (p.isEmpty()) "/" else p)
        else "$mainUrl$p/sayfa/$page"
    }

    private fun Element.toSearch(): SearchResponse? {
        val a = selectFirst("a.mc-link") ?: return null
        val href = a.attr("href").ifBlank { return null }
        val url = fixUrl(href)
        val title = selectFirst(".film-title")?.text()?.trim()
            ?: a.attr("title").removeSuffix(" izle").trim()
        if (title.isBlank()) return null
        val img = selectFirst("img.mc-afis") ?: selectFirst("img")
        val poster = img?.let { it.attr("data-src").ifBlank { it.attr("src") } }
            ?.takeIf { it.isNotBlank() }
        return if (href.contains("/dizi/")) {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                this.posterUrl = fixUrlNull(poster)
            }
        } else {
            newMovieSearchResponse(title, url, TvType.Movie) {
                this.posterUrl = fixUrlNull(poster)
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
            val poster = o.optString("poster").takeIf { it.isNotBlank() }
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
        return doc.select(".cast-card").mapNotNull { c ->
            val n = c.selectFirst(".cc-name")?.text()?.trim().orEmpty()
            if (n.isBlank()) return@mapNotNull null
            val role = c.selectFirst(".cc-role")?.text()?.trim()?.takeIf { it.isNotBlank() }
            val img = c.selectFirst(".cc-photo img")?.attr("src")?.takeIf { it.isNotBlank() }
            Pair(Actor(n, fixUrlNull(img)), role)
        }
    }

    private fun siteTags(doc: Document): List<String> {
        val row = doc.select(".meta-row").firstOrNull {
            it.selectFirst(".mr-label")?.text()?.trim() == "Türler"
        }
        return row?.select("a.chip")?.map { it.text().trim() }?.filter { it.isNotBlank() } ?: emptyList()
    }

    private fun siteTrailer(doc: Document): String? {
        val id = doc.selectFirst("[data-trailer-modal-open]")?.attr("data-trailer-modal-open")
        return if (id.isNullOrBlank()) null else "https://www.youtube.com/watch?v=$id"
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val title = doc.selectFirst("h1.film-title-h1")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim() ?: return null
        val poster = doc.selectFirst(".detail-poster img")?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val backdrop = Regex("""url\(['"]?([^'")]+)""")
            .find(doc.selectFirst(".vp-stage")?.attr("style").orEmpty())?.groupValues?.get(1)
        val plot = doc.selectFirst(".detail-synopsis")?.text()?.trim()
        val year = doc.selectFirst(".fact-chip[href^=/yil/]")?.text()?.trim()?.toIntOrNull()
        val duration = doc.select(".fact-chip").map { it.text() }
            .firstOrNull { it.contains("dakika") }
            ?.let { Regex("""\d+""").find(it)?.value?.toIntOrNull() }
        val tags = siteTags(doc)
        val actors = siteCast(doc)
        val trailer = siteTrailer(doc)
        val recs = doc.select(".carousel article.movie-card").mapNotNull { it.toSearch() }
            .distinctBy { it.url }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = fixUrlNull(poster)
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

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1") ?: return null
        val title = h1.ownText().trim().ifBlank { h1.text().trim() }
        val year = h1.selectFirst(".ph-sub")?.text()?.let { Regex("""\d{4}""").find(it)?.value?.toIntOrNull() }
        val sitePoster = doc.selectFirst(".detail-poster img")?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst(".detail-synopsis")?.text()?.trim()
        val siteTags = siteTags(doc)
        val siteActors = siteCast(doc)
        val siteTrailer = siteTrailer(doc)

        // Sitedeki bölümler (sadece bunlar listelenir)
        data class Ep(val s: Int, val e: Int, val url: String, val title: String)

        val siteEps = ArrayList<Ep>()
        doc.select("a.episode-box").forEach { a ->
            val href = a.attr("href")
            val m = Regex("""sezon-(\d+)/bolum-(\d+)""").find(href) ?: return@forEach
            siteEps.add(
                Ep(
                    m.groupValues[1].toInt(), m.groupValues[2].toInt(), fixUrl(href),
                    a.selectFirst(".eb-title")?.text()?.trim().orEmpty()
                )
            )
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
            val t = seasonMap[ep.s]?.get(ep.e)
            newEpisode(ep.url) {
                this.name = t?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: ep.title.ifBlank { "${ep.e}. Bölüm" }
                this.season = ep.s
                this.episode = ep.e
                this.description = t?.optString("overview")?.takeIf { it.isNotBlank() }
                this.posterUrl = t?.optString("still_path")?.takeIf { it.isNotBlank() && it != "null" }
                    ?.let { tmdbStill + it }
            }
        }

        var poster = sitePoster
        var backdrop: String? = null
        var plot = sitePlot
        var tags = siteTags
        var actors: List<Pair<Actor, String?>> = siteActors
        var trailer = siteTrailer
        var yr = year

        if (detail != null) {
            detail.optString("poster_path").takeIf { it.isNotBlank() && it != "null" }?.let { poster = tmdbImg + it }
            detail.optString("backdrop_path").takeIf { it.isNotBlank() && it != "null" }?.let { backdrop = tmdbBack + it }
            detail.optString("overview").takeIf { it.isNotBlank() }?.let { plot = it }
            detail.optString("first_air_date").take(4).toIntOrNull()?.let { yr = it }
            val g = detail.optJSONArray("genres")
            if (g != null && g.length() > 0) {
                tags = (0 until g.length()).mapNotNull { g.optJSONObject(it)?.optString("name") }
                    .filter { it.isNotBlank() }
            }
            val cast = detail.optJSONObject("credits")?.optJSONArray("cast")
            if (cast != null && cast.length() > 0) {
                actors = (0 until minOf(cast.length(), 30)).mapNotNull { i ->
                    val c = cast.optJSONObject(i) ?: return@mapNotNull null
                    val n = c.optString("name")
                    if (n.isBlank()) return@mapNotNull null
                    val pp = c.optString("profile_path").takeIf { it.isNotBlank() && it != "null" }
                    Pair(
                        Actor(n, pp?.let { tmdbImg + it }),
                        c.optString("character").takeIf { it.isNotBlank() }
                    )
                }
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

        val btn = doc.selectFirst("button.vp-face[data-src-id]")
        if (btn != null) {
            val type = btn.attr("data-src-type")
            val id = btn.attr("data-src-id")
            val key = btn.attr("data-src-token")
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
                j.optString("embed").takeIf { it.startsWith("http") }?.let { embeds.add(it) }
                val pr = j.optJSONArray("pr")
                if (pr != null) {
                    for (i in 0 until pr.length()) {
                        val any = pr.opt(i)
                        val u = when (any) {
                            is String -> any
                            is JSONObject -> any.optString("embed").ifBlank {
                                any.optString("url").ifBlank { any.optString("src") }
                            }
                            else -> ""
                        }
                        if (u.startsWith("http")) embeds.add(u)
                    }
                }
            } catch (e: Exception) {
            }
        }

        // Sayfada doğrudan iframe varsa onu da dene
        doc.select(".player-wrap iframe[src]").forEach { f ->
            val s = f.attr("src")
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
