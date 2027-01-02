package com.bymesut1

import android.util.Base64
import android.webkit.CookieManager
import com.bymesut1.common.DomainAyar
import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import okhttp3.Interceptor
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class FilmDiziIzle : MainAPI() {
    override var mainUrl = DomainAyar.url("FilmDiziIzle", "https://www.hdfilmdiziizle.com")
    override var name = "FilmDiziIzle"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbImg = "https://image.tmdb.org/t/p"
    private val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    override val mainPage = mainPageOf(
        "/film/" to "Filmler",
        "/dizi/" to "Diziler",
        "/turkce-dublaj-filmler/" to "Türkçe Dublaj",
        "/turkce-altyazili-filmler/" to "Türkçe Altyazılı",
        "/imdb-en-iyiler/" to "IMDb En İyiler",
        "/en-cok-izlenen-filmler/" to "En Çok İzlenen",
        "/populer-filmler/" to "Popüler",
        "/seri-boxset-filmler/" to "Seri Filmler",
        "/film-tur/aile/" to "Aile",
        "/film-tur/aksiyon/" to "Aksiyon",
        "/film-tur/animasyon/" to "Animasyon",
        "/film-tur/bilim-kurgu/" to "Bilim Kurgu",
        "/film-tur/biyografi/" to "Biyografi",
        "/film-tur/dram/" to "Dram",
        "/film-tur/fantastik/" to "Fantastik",
        "/film-tur/gerilim/" to "Gerilim",
        "/film-tur/gizem/" to "Gizem",
        "/film-tur/komedi/" to "Komedi",
        "/film-tur/korku/" to "Korku",
        "/film-tur/macera/" to "Macera",
        "/film-tur/muzik/" to "Müzik",
        "/film-tur/psikolojik/" to "Psikolojik",
        "/film-tur/romantik/" to "Romantik",
        "/film-tur/savas/" to "Savaş",
        "/film-tur/spor/" to "Spor",
        "/film-tur/suc/" to "Suç",
        "/film-tur/tarih/" to "Tarih",
        "/film-tur/western/" to "Western",
        "/dizi-tur/aile-dizileri/" to "Aile Dizileri",
        "/dizi-tur/aksiyon-dizileri/" to "Aksiyon Dizileri",
        "/dizi-tur/belgesel/" to "Belgesel Dizileri",
        "/dizi-tur/bilim-kurgu-dizileri/" to "Bilim Kurgu Dizileri",
        "/dizi-tur/dram-dizileri/" to "Dram Dizileri",
        "/dizi-tur/fantastik-diziler/" to "Fantastik Diziler",
        "/dizi-tur/gerilim-dizileri/" to "Gerilim Dizileri",
        "/dizi-tur/gizem-dizileri/" to "Gizem Dizileri",
        "/dizi-tur/komedi-dizileri/" to "Komedi Dizileri",
        "/dizi-tur/korku-dizileri/" to "Korku Dizileri",
        "/dizi-tur/macera-dizileri/" to "Macera Dizileri",
        "/dizi-tur/suc-dizileri/" to "Suç Dizileri"
    )

    // ---------------- Listeler ----------------

    private fun guncel(url: String): String {
        val path = runCatching { URI(url).rawPath }.getOrNull() ?: return url
        return mainUrl + path
    }

    private fun Element.toResult(): SearchResponse? {
        val href = attr("href")
        val title = selectFirst(".phd-card-title")?.text()?.takeIf { it.isNotBlank() } ?: return null
        val img: Element? = selectFirst("img")
        val poster: String? =
            if (img == null) null else img.attr("data-src").ifBlank { img.attr("src") }
        val puan = selectFirst(".phd-card-badge")?.text()
        val yil = Regex("""(19|20)\d{2}""")
            .find(selectFirst(".phd-card-meta")?.text().orEmpty())?.value?.toIntOrNull()
        return when {
            href.contains("/dizi/") -> newTvSeriesSearchResponse(title, guncel(href), TvType.TvSeries) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
            href.contains("/film/") -> newMovieSearchResponse(title, guncel(href), TvType.Movie) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
            else -> null
        }
    }

    private fun Document.results(): List<SearchResponse> =
        select("a.phd-card").mapNotNull { it.toResult() }.distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = mainUrl + request.data + if (page > 1) "page/$page/" else ""
        val doc = app.get(url).document
        val hasNext = doc.select("a.page-numbers").any { it.attr("href").contains("/page/${page + 1}/") }
        return newHomePageResponse(request.name, doc.results(), hasNext = hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        app.get("$mainUrl/?s=${URLEncoder.encode(query, "UTF-8")}").document.results()

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    // ---------------- Detay ----------------

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private suspend fun tmdb(path: String, extra: String = ""): JSONObject? = runCatching {
        JSONObject(app.get("$tmdbApi$path?api_key=$tmdbKey&language=tr-TR$extra").text)
    }.getOrNull()

    private fun siteActors(doc: Document): List<Actor> =
        doc.select("a.phd-cast-card").mapNotNull { a ->
            val actorName = a.selectFirst(".cast-name")?.text()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Actor(actorName, a.selectFirst("img")?.attr("src"))
        }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = guncel(url)
        val doc = app.get(pageUrl).document

        val title = doc.selectFirst("h1.phd-single-title, h1.phd-hero-title, h1")?.text()
            ?.removeSuffix(" izle")?.replace(Regex("""\s*\((19|20)\d{2}\)$"""), "")?.trim()
            ?: return null
        val poster = doc.selectFirst(".phd-hero-poster img")?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("#movie-summary p, .phd-hero-desc p")?.text()
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")
        val meta = doc.select(".phd-single-meta, .phd-hero-meta").text()
        val siteYear = Regex("""\b(19|20)\d{2}\b""").find(meta)?.value?.toIntOrNull()
        val siteScore = Regex("""IMDb\s*([\d.]+)""").find(meta)?.groupValues?.get(1)
        val siteTags = doc.select(".phd-meta-genres .phd-genre-tag, .phd-hero-genre-list .phd-genre-tag")
            .map { it.text() }
        val trailer = doc.selectFirst(".phd-trigger-trailer[data-url]")?.attr("data-url")
        val related = doc.results().filter { it.url != pageUrl }

        if (!pageUrl.contains("/dizi/")) {
            return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
                posterUrl = poster
                plot = sitePlot
                year = siteYear
                tags = siteTags
                score = Score.from10(siteScore)
                duration = Regex("""(\d+)\s*dk""").find(meta)?.groupValues?.get(1)?.toIntOrNull()
                recommendations = related
                addActors(siteActors(doc))
                if (!trailer.isNullOrBlank()) addTrailer(trailer)
            }
        }

        val regex = Regex("""-(\d+)-sezon-(\d+)-bolum""")
        val siteEpisodes = doc.select("a.phd-episode-card[href*=/bolum/]").mapNotNull { a ->
            val m = regex.find(a.attr("href")) ?: return@mapNotNull null
            Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), a)
        }.distinctBy { it.first to it.second }

        val q = URLEncoder.encode(title, "UTF-8")
        val yearFilter = siteYear?.let { "&first_air_date_year=$it" }.orEmpty()
        val first = tmdb("/search/tv", "&query=$q$yearFilter")?.optJSONArray("results")?.optJSONObject(0)
            ?: tmdb("/search/tv", "&query=$q")?.optJSONArray("results")?.optJSONObject(0)
        val id = first?.optInt("id")?.takeIf { it > 0 }
        val show = id?.let { tmdb("/tv/$it", "&append_to_response=aggregate_credits") }

        val seasons = if (id == null) emptyMap() else {
            siteEpisodes.map { it.first }.distinct().amap { s ->
                val list = tmdb("/tv/$id/season/$s")?.optJSONArray("episodes") ?: JSONArray()
                s to (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                    .associateBy { it.optInt("episode_number") }
            }.toMap()
        }

        val episodes = siteEpisodes.map { (s, e, a) ->
            val info = seasons[s]?.get(e)
            newEpisode(guncel(a.attr("href"))) {
                season = s
                episode = e
                name = info?.str("name") ?: "$e. Bölüm"
                description = info?.str("overview")
                posterUrl = info?.str("still_path")?.let { "$tmdbImg/w500$it" }
                runTime = info?.optInt("runtime")?.takeIf { it > 0 }
                score = Score.from10(info?.optDouble("vote_average")?.takeIf { it > 0 }?.toString())
                addDate(info?.str("air_date"))
            }
        }.sortedWith(compareBy({ it.season }, { it.episode }))

        val cast = show?.optJSONObject("aggregate_credits")?.optJSONArray("cast")
        val actors = (0 until minOf(cast?.length() ?: 0, 30)).mapNotNull { i ->
            val p = cast?.optJSONObject(i) ?: return@mapNotNull null
            val actorName = p.str("name") ?: return@mapNotNull null
            Actor(actorName, p.str("profile_path")?.let { "$tmdbImg/w185$it" }) to
                p.optJSONArray("roles")?.optJSONObject(0)?.str("character")
        }

        return newTvSeriesLoadResponse(title, pageUrl, TvType.TvSeries, episodes) {
            posterUrl = show?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: poster
            backgroundPosterUrl = show?.str("backdrop_path")?.let { "$tmdbImg/w1280$it" }
            plot = show?.str("overview") ?: sitePlot
            year = show?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
            tags = siteTags
            score = Score.from10(
                show?.optDouble("vote_average")?.takeIf { it > 0 }?.toString() ?: siteScore
            )
            recommendations = related
            if (actors.isNotEmpty()) addActors(actors) else addActors(siteActors(doc))
            if (!trailer.isNullOrBlank()) addTrailer(trailer)
        }
    }

    // ---------------- Kaynaklar ----------------

    /** Roket sunucusu oynatıcının varsayılan ağ katmanında yanıtsız kaldığı için OkHttp kullanılır. */
    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? {
        if (!extractorLink.url.contains("playturka")) return null
        return Interceptor { chain ->
            val request = chain.request()
            try {
                val response = chain.proceed(request)
                Log.d("FilmDiziIzle", "Roket yanıtı: ${response.code} ${request.url}")
                response
            } catch (e: java.io.IOException) {
                Log.d("FilmDiziIzle", "Roket yanıt yok: ${e.message} ${request.url}")
                throw e
            }
        }
    }

    private class Cikti(
        val sub: (SubtitleFile) -> Unit,
        val link: (ExtractorLink) -> Unit
    ) {
        val found = AtomicBoolean(false)
        val seen: MutableSet<String> = ConcurrentHashMap.newKeySet<String>()
    }

    private suspend fun ver(
        out: Cikti, url: String, label: String, head: Map<String, String>,
        type: ExtractorLinkType, kalite: Int = Qualities.Unknown.value
    ) {
        if (!out.seen.add(url)) return
        Log.d("FilmDiziIzle", "bulundu: $label -> $url")
        out.link(newExtractorLink(name, label, url, type) {
            referer = head["Referer"] ?: head["referer"].orEmpty()
            headers = head
            quality = kalite
        })
        out.found.set(true)
    }

    private suspend fun altyazi(out: Cikti, url: String, label: String, head: Map<String, String>) {
        if (out.seen.add(url)) out.sub(newSubtitleFile(label, url) { headers = head })
    }

    private fun basliklar(referer: String): Map<String, String> {
        val u = URI(referer)
        return mapOf(
            "Referer" to referer,
            "Origin" to "${u.scheme}://${u.authority}",
            "User-Agent" to ua
        )
    }

    private fun mutlak(base: String, path: String): String =
        if (path.startsWith("http")) path else URI(base).resolve(path).toString()

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pageUrl = guncel(data)
        val html = app.get(pageUrl).text
        // Sitenin bazı kodları base64 olarak gömülü
        val all = html + Regex("""data:text/javascript;base64,([A-Za-z0-9+/=]+)""")
            .findAll(html).joinToString("\n") {
                runCatching { String(Base64.decode(it.groupValues[1], Base64.DEFAULT)) }.getOrDefault("")
            }
        val doc = org.jsoup.Jsoup.parse(html)

        val postId = Regex("""['"]post_id['"]\s*:\s*['"](\d+)['"]""").find(all)?.groupValues?.get(1)
            ?: doc.selectFirst("[data-jet-post-id]")?.attr("data-jet-post-id")
            ?: return false
        val key = Regex("""aesKey\s*=\s*CryptoJS\.enc\.Utf8\.parse\('([^']+)'\)""")
            .find(all)?.groupValues?.get(1) ?: "0123456789abcdef0123456789abcdef"
        val iv = Regex("""aesIv\s*=\s*CryptoJS\.enc\.Utf8\.parse\('([^']+)'\)""")
            .find(all)?.groupValues?.get(1) ?: "abcdef9876543210"

        val sources = LinkedHashMap<String, String>()
        doc.select(".playhd-btn[data-source]").forEach {
            sources[it.attr("data-source")] = it.text().trim()
        }
        val ajax = "$mainUrl/wp-admin/admin-ajax.php"
        runCatching {
            val json = JSONObject(
                app.post(
                    ajax, referer = pageUrl,
                    data = mapOf("action" to "get_jet_sources", "post_id" to postId)
                ).text
            ).optJSONObject("data")
            json?.keys()?.forEach { k -> sources[k] = json.optString(k) }
        }
        sources.remove("fragman_url")

        val out = Cikti(subtitleCallback, callback)
        // Tüm kaynaklar aynı anda
        sources.entries.toList().amap { (source, label) ->
            runCatching {
                val enc = app.post(
                    ajax, referer = pageUrl,
                    data = mapOf("action" to "get_source_url", "post_id" to postId, "source" to source)
                ).text.trim()
                if (enc.isBlank() || enc == "0" || enc == "error") return@runCatching
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(key.toByteArray(), "AES"),
                    IvParameterSpec(iv.toByteArray())
                )
                val target = String(cipher.doFinal(Base64.decode(enc, Base64.DEFAULT))).trim()
                Log.d("FilmDiziIzle", "kaynak: $source -> $target")
                coz(out, target, pageUrl, label.ifBlank { source })
            }.onFailure { Log.d("FilmDiziIzle", "kaynak hatası: $source ${it.message}") }
        }
        return out.found.get()
    }

    private suspend fun coz(out: Cikti, url: String, referer: String, label: String) {
        when {
            url.contains(".m3u8") -> ver(out, url, label, basliklar(referer), ExtractorLinkType.M3U8)
            url.contains(".mp4") -> ver(out, url, label, basliklar(referer), ExtractorLinkType.VIDEO)
            else -> {
                val ok = runCatching {
                    when {
                        url.contains("jetbolum-stream") -> jetbolum(out, url, referer, label)
                        url.contains("stream-dizibox") -> dizibox(out, url, referer, label)
                        url.contains("jet-stream") -> jetStream(out, url, referer, label)
                        url.contains("/oplayer/") -> videoData(
                            out, app.get(url, referer = referer).text, url, label
                        )
                        url.contains("/jetembed/") -> jetEmbed(out, url, referer, label)
                        url.contains("iframe.php") -> {
                            val src = app.get(url, referer = referer).document
                                .selectFirst("iframe[src]")?.attr("src")
                            if (src != null) coz(out, mutlak(url, src), "$mainUrl/", label)
                            src != null
                        }
                        url.contains("jetizle-stream") -> {
                            val href = app.get(url, referer = referer).document
                                .selectFirst("a.roket-play[href]")?.attr("href")
                            if (href != null) coz(out, href, url, label)
                            href != null
                        }
                        url.contains("playturka") -> playturka(out, url, label)
                        url.contains("vidmoly") -> vidmoly(out, url, referer, label)
                        else -> false
                    }
                }.onFailure { Log.d("FilmDiziIzle", "doğrudan olmadı: $label ${it.message}") }
                    .getOrDefault(false)
                if (!ok) web(out, url, referer, label)
            }
        }
    }

    private suspend fun playturka(out: Cikti, url: String, label: String): Boolean {
        val u = URI(url)
        val origin = "${u.scheme}://${u.authority}"
        val id = u.rawFragment ?: return false
        val text = app.get(
            "$origin/api/video-url?id=$id&parent_domain=${URI(mainUrl).host}",
            referer = "$origin/"
        ).text
        Log.d("FilmDiziIzle", "playturka yanıtı: ${text.take(500)}")
        val video = Regex("""https?://[^"'\s]+?\.(?:m3u8|mp4)[^"'\s]*""")
            .find(text.replace("\\/", "/").replace("\\u0026", "&"))?.value ?: return false
        val type = if (video.contains(".mp4")) ExtractorLinkType.VIDEO else ExtractorLinkType.M3U8
        ver(out, video, label, basliklar("$origin/"), type)
        return true
    }

    private suspend fun jetbolum(out: Cikti, url: String, referer: String, label: String): Boolean {
        val html = app.get(url, referer = referer).text
        val json = Regex("""const initial=(\{.*\}),\s*autoNext""").find(html)?.groupValues?.get(1)
            ?: return false
        val initial = JSONObject(json)

        suspend fun isle(obj: JSONObject, ek: String): Boolean {
            var ok = false
            val head = basliklar("$mainUrl/")
            val list = obj.optJSONArray("sources") ?: JSONArray()
            for (i in 0 until list.length()) {
                val file = list.optJSONObject(i)?.str("file") ?: continue
                ver(out, file, "$label $ek".trim(), head, ExtractorLinkType.M3U8)
                ok = true
            }
            val tracks = obj.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracks.length()) {
                val t = tracks.optJSONObject(i) ?: continue
                altyazi(out, t.str("file") ?: continue, t.str("label") ?: "Altyazı", head)
            }
            return ok
        }

        val ok = isle(initial, if (initial.optString("lang") == "dub") "Dublaj" else "Altyazı")
        if (initial.optBoolean("has_dub") && initial.optString("lang") != "dub") runCatching {
            val endpoint = Regex("""endpoint=location\.href\.split\("\?"\)\[0\]\+"([^"]+)"""")
                .find(html)?.groupValues?.get(1) ?: "?proxy="
            val api = "https://videopark.top/you/api.php?action=stream&v=" +
                "${initial.optString("code")}&lang=dub"
            val b64 = Base64.encodeToString(
                api.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
            )
            val old = URI(url).rawQuery.orEmpty().split("&")
                .filter { it.startsWith("token=") || it.startsWith("r=") }.joinToString("&")
            val text = app.get("${url.substringBefore("?")}$endpoint$b64&$old", referer = url).text
            isle(JSONObject(text), "Dublaj")
        }
        return ok
    }

    private suspend fun dizibox(out: Cikti, url: String, referer: String, label: String): Boolean {
        var html = app.get(url, referer = referer).text
        val regex = Regex("""file\s*:\s*['"]([^'"]*(?:playlist\.m3u8|\.m3u8)[^'"]*)['"]""")
        if (!regex.containsMatchIn(html)) {
            // Vidmoly ara onay adımı
            val hash = Regex("""\d{6,}-\d+-\d+-\d{9,}-[a-f0-9]{32}""").find(html)?.value ?: return false
            val user = Regex("""\buser\b\W{1,4}(\d+)""").find(html)?.groupValues?.get(1) ?: "177"
            html = app.post(
                url, referer = url,
                headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
                data = mapOf("user" to user, "hash" to hash, "block" to "1")
            ).text
        }
        val file = regex.find(html)?.groupValues?.get(1) ?: return false
        val head = basliklar(url)
        ver(out, mutlak(url, file), label, head, ExtractorLinkType.M3U8)
        Regex("""\{[^{}]*\}""").findAll(html).map { it.value }
            .filter { it.contains("captions") || it.contains("subtitles") }
            .toList().forEach { block ->
                val f = Regex("""file\s*:\s*['"]([^'"]+)['"]""").find(block)?.groupValues?.get(1)
                val l = Regex("""label\s*:\s*['"]([^'"]+)['"]""").find(block)?.groupValues?.get(1)
                if (f != null) altyazi(out, mutlak(url, f), l ?: "Altyazı", head)
            }
        return true
    }

    private suspend fun vidmoly(out: Cikti, url: String, referer: String, label: String): Boolean {
        val list = listOf(url, url.replace("vidmoly.net", "vidmoly.biz")).distinct()
        for (u in list) {
            val html = runCatching { app.get(u, referer = referer).text }.getOrNull() ?: continue
            val file = Regex("""file\s*:\s*['"](https?://[^'"]+\.m3u8[^'"]*)['"]""")
                .find(html)?.groupValues?.get(1) ?: continue
            ver(out, file, label, basliklar(u), ExtractorLinkType.M3U8)
            return true
        }
        return false
    }

    private suspend fun jetStream(out: Cikti, url: String, referer: String, label: String): Boolean {
        val page = app.get(url, referer = referer)
        val html = page.text
        fun deger(n: String) = Regex("""const\s+$n\s*=\s*["']([^"']*)["']""")
            .find(html)?.groupValues?.get(1).orEmpty()
        val worker = deger("WORKER_URL")
        val pub = deger("PUB_ID")
        val video = deger("VIDEO_ID")
        if (worker.isEmpty() || (pub.isEmpty() && video.isEmpty())) return false
        val api = if (pub.isNotEmpty()) {
            "$worker/api/stream?pubId=$pub&title=${deger("VIDEO_TITLE").ifEmpty { video }}" +
                "&publisherId=${deger("PUBLISHER_ID")}"
        } else "$worker/api/video?id=$video"
        val endpoint = Regex("""endpoint=location\.href\.split\("\?"\)\[0\]\+"([^"]+)"""")
            .find(html)?.groupValues?.get(1)
        val request = if (endpoint == null) api else url.substringBefore("?") + endpoint +
            Base64.encodeToString(
                api.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
            )
        val text = app.get(request, referer = url, cookies = page.cookies).text
        Log.d("FilmDiziIzle", "jet yanıtı: ${text.take(300)}")
        return kaynaklar(out, JSONObject(text), url, label)
    }

    private suspend fun videoData(out: Cikti, html: String, url: String, label: String): Boolean {
        val json = Regex("""VIDEO_DATA\s*=\s*(\{.*\});""").find(html)?.groupValues?.get(1)
            ?: return false
        return kaynaklar(out, JSONObject(json), url, label)
    }

    private suspend fun kaynaklar(out: Cikti, json: JSONObject, page: String, label: String): Boolean {
        var ok = false
        val head = basliklar(page)
        json.optJSONObject("hlsSource")?.str("file")?.let {
            ver(out, mutlak(page, it), "$label HLS", head, ExtractorLinkType.M3U8)
            ok = true
        }
        val mp4 = json.optJSONArray("mp4Sources") ?: JSONArray()
        for (i in 0 until mp4.length()) {
            val s = mp4.optJSONObject(i) ?: continue
            val file = s.str("file") ?: continue
            val q = s.str("label").orEmpty()
            ver(
                out, mutlak(page, file), "$label $q", head,
                ExtractorLinkType.VIDEO, getQualityFromName(q)
            )
            ok = true
        }
        return ok
    }

    private suspend fun jetEmbed(out: Cikti, url: String, referer: String, label: String): Boolean {
        val html = app.get(url, referer = referer).text
        val init = Regex("""player\.init\(\s*'(tt\d+)'\s*,\s*'(\w+)'\s*,\s*(\w+)\s*,\s*(\w+)""")
            .find(html) ?: return false
        val (imdb, type, season, episode) = init.destructured
        val tv = if (type == "movie") "" else "&type=$type&season=$season&episode=$episode"
        val api = mutlak(url, "/jetembed/backend/api_sources.php?imdb=$imdb$tv")
        val list = JSONObject(app.get(api, referer = url).text).optJSONArray("sources") ?: return false
        // Cihaz zorlanmasın diye dörderli gruplar
        (0 until list.length()).mapNotNull { list.optJSONObject(it) }.chunked(4).forEach { grup ->
            grup.amap { s ->
                val u = s.str("url")
                if (u != null) runCatching { web(out, u, url, "$label ${s.optString("name")}") }
            }
        }
        return list.length() > 0
    }

    /** Oynatıcıyı WebView içinde açıp istediği video adresini yakalar. */
    private suspend fun web(out: Cikti, url: String, referer: String, label: String): Boolean {
        // proxy=aHR0...: uzantısız UHD ana listesi (base64 ile hotstream.club/m3u/)
        val hedef = Regex(
            """\.m3u8|/m3u/|\.mp4\?""" +
                """|proxy=aHR0cHM6Ly9ob3RzdHJlYW0uY2x1Yi9tM3Uv""" +
                """|/__ols_playhd_worker__/m/|/__ols_playhd_hls__/hls/""" +
                """|/plp/[^/?]+\?token="""
        )
        val resolver = WebViewResolver(
            interceptUrl = hedef,
            additionalUrls = listOf(
                Regex("""\.(vtt|srt)(\?|$)"""),
                Regex("""proxy=aHR0cHM6Ly9ob3RzdHJlYW0uY2x1Yi91cGxvYWQvc3Vi""")
            ),
            // Cihazın kendi tarayıcı kimliği kullanılır
            userAgent = null,
            useOkhttp = false,
            script = """
                (function(){
                  if (window.__kur) return;
                  window.__kur = setInterval(function(){
                    var v = document.querySelector('video');
                    if (v && !v.paused) return;
                    var b = document.querySelector('.jw-icon-display,.jw-display-icon-container,.vjs-big-play-button,.video-preload-container,.play-button,#play,[aria-label="Play"]');
                    if (b) b.click();
                    if (v) { v.muted = true; var p = v.play(); if (p && p.catch) p.catch(function(){}); }
                  }, 1500);
                })();
            """.trimIndent(),
            timeout = 30_000L
        )
        val (main, others) = resolver.resolveUsingWebView(url, referer = referer)
        // Bazı oynatıcılar adresin sonuna fazladan tırnak ekliyor
        val video = main?.url?.toString()?.removeSuffix("%22")
        if (main == null || video == null || !hedef.containsMatchIn(video)) {
            Log.d("FilmDiziIzle", "WebView bulamadı: $label $url")
            return false
        }

        // Tarayıcının kullandığı başlıklar ve çerez aynen aktarılır
        val head = mutableMapOf<String, String>()
        for (i in 0 until main.headers.size) {
            val ad = main.headers.name(i)
            if (ad.lowercase() !in listOf("range", "host", "accept-encoding")) {
                head[ad] = main.headers.value(i)
            }
        }
        if (head.keys.none { it.equals("referer", true) }) head["Referer"] = url
        if (head.keys.none { it.equals("user-agent", true) }) head["User-Agent"] = ua
        CookieManager.getInstance().getCookie(video)?.let { head["Cookie"] = it }

        val type = if (video.contains(".mp4")) ExtractorLinkType.VIDEO else ExtractorLinkType.M3U8
        ver(out, video, label, head, type)
        others.map { it.url.toString() }.filterNot { it.contains("thumb") || it.contains("sprite") }
            .forEach { sub ->
                val ad = if (sub.contains("proxy=")) "Türkçe"
                else sub.substringBefore("?").substringAfterLast("/")
                altyazi(out, sub, ad, head)
            }
        return true
    }
}
