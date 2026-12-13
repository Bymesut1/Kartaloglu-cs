package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale

/** NewPipeExtractor ağ istekleri (YouTubeOriginal'deki ile aynı mantık). */
class TvYtDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = URL(request.url()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.requestMethod = request.httpMethod()
            conn.setRequestProperty("User-Agent", TvYt.WEB_UA)

            for ((key, values) in request.headers()) {
                if (key.equals("Accept-Encoding", ignoreCase = true)) continue
                values.forEachIndexed { i, v ->
                    if (i == 0) conn.setRequestProperty(key, v) else conn.addRequestProperty(key, v)
                }
            }

            val body = request.dataToSend()
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
            }

            val code = conn.responseCode
            if (code == 429) throw ReCaptchaException("reCaptcha Challenge requested", request.url())

            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            val headers = HashMap<String, List<String>>()
            for ((k, v) in conn.headerFields) {
                if (k != null && v != null) headers[k] = v
            }
            return Response(code, conn.responseMessage, headers, text, conn.url.toString())
        } finally {
            conn.disconnect()
        }
    }
}

object TvYt {
    const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
    const val IOS_UA = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    const val ANDROID_UA = "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip"

    @Volatile
    private var ready = false

    fun init() {
        if (!ready) {
            synchronized(this) {
                if (!ready) {
                    NewPipe.init(TvYtDownloader(), Localization("tr", "TR"), ContentCountry("TR"))
                    ready = true
                }
            }
        }
    }
}

class TvDizilerProvider : MainAPI() {
    override var mainUrl = DomainAyar.url("TvDizilerTv", "https://tvdiziler.tv")
    override var name = "TvDiziler"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p"

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.92 Mobile Safari/537.36"
    private val hdr = mapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9")

    private val turler = listOf(
        "aile" to "Aile",
        "aksiyon" to "Aksiyon",
        "aksiyon-macera" to "Aksiyon & Macera",
        "animasyon" to "Animasyon",
        "belgesel" to "Belgesel",
        "bilim-kurgu" to "Bilim Kurgu",
        "bilim-kurgu-fantazi" to "Bilim Kurgu & Fantazi",
        "cocuklar" to "Çocuklar",
        "dram" to "Dram",
        "fantastik" to "Fantastik",
        "gerceklik" to "Gerçeklik",
        "gerilim" to "Gerilim",
        "gizem" to "Gizem",
        "haber" to "Haber",
        "komedi" to "Komedi",
        "korku" to "Korku",
        "macera" to "Macera",
        "muzik" to "Müzik",
        "pembe-dizi" to "Pembe Dizi",
        "romantik" to "Romantik",
        "savas" to "Savaş",
        "savas-politik" to "Savaş & Politik",
        "suc" to "Suç",
        "talk" to "Talk",
        "tarih" to "Tarih",
        "tv-film" to "TV Film",
        "vahsi-bati" to "Vahşi Batı",
        "yarisma" to "Yarışma"
    )

    private val mainPairs: List<Pair<String, String>> = listOf(
        "$mainUrl/#featured" to "Öne Çıkan Diziler",
        "$mainUrl/#latest" to "Son Bölümler",
        "$mainUrl/dizi-izle" to "Tüm Diziler (A-Z)",
        "$mainUrl/film-izle" to "Tüm Filmler"
    ) + turler.map { "$mainUrl/dizi/tur/${it.first}" to "Dizi • ${it.second}" } +
        turler.map { "$mainUrl/film/tur/${it.first}" to "Film • ${it.second}" }

    override val mainPage = mainPageOf(*mainPairs.toTypedArray())

    // ------------------------------------------------------------------ ANA SAYFA

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)

        val key = request.data.substringAfter("#", "")
        val url = request.data.substringBefore("#")
        val doc = app.get(url, headers = hdr, referer = "$mainUrl/").document

        val elements = when (key) {
            "featured" -> doc.select(".poster-media")
            "latest" -> doc.select(".poster-xs")
            else -> doc.select(".poster-md, .movies-list li:has(a[href])")
        }

        var items = elements.mapNotNull { it.toCard() }
        items = if (key == "latest") items.distinctBy { it.name } else items.distinctBy { it.url }

        return newHomePageResponse(HomePageList(request.name, items), false)
    }

    // ------------------------------------------------------------------ ARAMA

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val text = try {
            app.post(
                "$mainUrl/search?qr=$q",
                headers = hdr + mapOf("X-Requested-With" to "XMLHttpRequest"),
                referer = "$mainUrl/"
            ).text
        } catch (e: Exception) {
            return emptyList()
        }

        val html = json(text)?.str("data") ?: return emptyList()
        return Jsoup.parse(html, mainUrl).select(".poster-md")
            .mapNotNull { it.toCard() }
            .distinctBy { it.url }
    }

    // ------------------------------------------------------------------ DETAY

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = hdr, referer = "$mainUrl/").document

        if (isMovieUrl(url)) return loadMovie(url, doc)

        if (!url.contains("/dizi/")) {
            // Bölüm sayfasından dizi sayfasına geç: önce "Dizi sayfasına git" bağlantısı
            val seriesHref = doc.selectFirst(".series-watch-episode-info-name a[href]")?.attr("href")
                ?.takeIf { it.contains("dizi/") }
                ?: doc.select(".breadcrumb a[href]").map { it.attr("href") }
                    .firstOrNull { it.contains("dizi/") && !it.contains("dizi/tur") }
                ?: doc.select("a[href]").map { it.attr("href") }
                    .firstOrNull { h ->
                        h.contains("dizi/") && !h.contains("dizi/tur") && !h.contains("tartisma")
                    }
                ?: return null
            return load(fixUrl(seriesHref))
        }

        return loadSeries(url, doc)
    }

    private suspend fun loadSeries(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1")
        val rawTitle = (h1?.ownText()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("[itemprop=name]")?.text()
            ?: return null).cleanTitle()

        val siteYear = Regex("(\\d{4})").find(h1?.selectFirst("span")?.text().orEmpty())
            ?.value?.toIntOrNull()
            ?: doc.select(".series-profile-info li")
                .firstOrNull { it.selectFirst("span")?.text()?.contains("Yapım") == true }
                ?.selectFirst("p")?.text()?.trim()?.toIntOrNull()

        val sitePoster = doc.selectFirst(".series-profile-image img")?.imgUrl()
        val sitePlot = doc.selectFirst("[itemprop=description]")?.text()?.trim()
        val siteTags = doc.select(".series-profile-type a").map { it.text().trim() }
        val siteTrailer = doc.selectFirst("[data-yt]")?.attr("data-yt")?.takeIf { it.isNotBlank() }

        // Sitedeki bölümler (sadece bunlar listelenir)
        val epLinks = doc.select(".series-profile-episode-buttons a[href]")
            .map { fixUrl(it.attr("href")) }
            .ifEmpty { doc.select("a[href*=-bolum]").map { fixUrl(it.attr("href")) } }
            .distinct()
            .take(6)

        var siteEps: List<SiteEp> = parseSiteEpisodes(doc)
        if (siteEps.isEmpty()) {
            for (link in epLinks) {
                siteEps = try {
                    parseSiteEpisodes(app.get(link, headers = hdr, referer = url).document)
                } catch (e: Exception) {
                    emptyList()
                }
                if (siteEps.isNotEmpty()) break
            }
        }

        // TMDB
        val tmdbId = findTmdb("tv", rawTitle, siteYear)
        val det = tmdbId?.let {
            json(tmdb("tv/$it", "&append_to_response=credits,videos&include_video_language=tr,en,null"))
        }

        val epMeta = HashMap<Pair<Int, Int>, JSONObject>()
        if (tmdbId != null && siteEps.isNotEmpty()) {
            val tmdbSeasons = det?.optJSONArray("seasons").objs()
                .filter { (it.intOrNull("season_number") ?: 0) > 0 }
                .sortedBy { it.intOrNull("season_number") ?: 0 }
            val siteSeasonNums = siteEps.map { it.season }.distinct()

            // Site tüm bölümleri tek sezonda numaralıyorsa TMDB'nin çok sezonlu yapısına
            // mutlak numarayla eşleştir.
            val firstSeasonCount = tmdbSeasons
                .firstOrNull { it.intOrNull("season_number") == siteSeasonNums[0] }
                ?.intOrNull("episode_count")
            val absolute = siteSeasonNums.size == 1 && tmdbSeasons.size > 1 &&
                siteEps.maxOf { it.number } > (firstSeasonCount ?: Int.MAX_VALUE)

            if (absolute) {
                val flat = ArrayList<JSONObject>()
                for (s in tmdbSeasons) {
                    val sn = s.intOrNull("season_number") ?: continue
                    json(tmdb("tv/$tmdbId/season/$sn"))?.optJSONArray("episodes").objs()
                        .sortedBy { it.intOrNull("episode_number") ?: 0 }
                        .let { flat.addAll(it) }
                }
                siteEps.forEach { e ->
                    flat.getOrNull(e.number - 1)?.let { epMeta[e.season to e.number] = it }
                }
            } else {
                for (sn in siteSeasonNums) {
                    json(tmdb("tv/$tmdbId/season/$sn"))?.optJSONArray("episodes").objs().forEach { t ->
                        t.intOrNull("episode_number")?.let { epMeta[sn to it] = t }
                    }
                }
            }
        }

        val episodes = siteEps.map { e ->
            val m = epMeta[e.season to e.number]
            newEpisode(e.url) {
                this.name = m?.str("name") ?: "${e.number}. Bölüm"
                this.season = e.season
                this.episode = e.number
                this.posterUrl = m?.str("still_path")?.let { "$tmdbImg/w300$it" }
                this.description = m?.str("overview")
                this.runTime = m?.intOrNull("runtime")?.takeIf { it > 0 }
                this.date = parseDate(m?.str("air_date") ?: e.date)
            }
        }

        val siteCast = doc.select(".series-profile-cast li").mapNotNull { li ->
            val n = li.selectFirst("h5")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val img = li.selectFirst("img")?.imgUrl()?.takeIf { !it.contains("avatar") }
            ActorData(Actor(n, img), roleString = li.selectFirst("p")?.text()?.takeIf { it.isNotBlank() })
        }

        val tmdbTags = det?.optJSONArray("genres").objs().mapNotNull { it.str("name") }

        // Fragman: CS'in YouTube extractor'ü yerine NewPipe HLS linki
        val trailerHls = (det?.optJSONObject("videos").youtubeTrailer() ?: siteTrailer)
            ?.let { ytTrailerHls(it) }

        return newTvSeriesLoadResponse(det?.str("name") ?: rawTitle, url, TvType.TvSeries, episodes) {
            this.posterUrl = det?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = det?.str("backdrop_path")?.let { "$tmdbImg/original$it" }
            this.plot = det?.str("overview") ?: sitePlot
            this.year = det?.str("first_air_date")?.take(4)?.toIntOrNull() ?: siteYear
            this.tags = tmdbTags.takeIf { it.isNotEmpty() } ?: siteTags
            this.duration = det?.optJSONArray("episode_run_time")
                ?.let { if (it.length() > 0) it.optInt(0) else null }?.takeIf { it > 0 }
            this.score = det?.dblOrNull("vote_average")?.takeIf { it > 0 }?.let { Score.from10(it) }
            this.actors = det?.optJSONObject("credits").toActors() ?: siteCast.takeIf { it.isNotEmpty() }
            if (trailerHls != null) addTrailer(trailerHls, null, true)
        }
    }

    private suspend fun loadMovie(url: String, doc: Document): LoadResponse? {
        val h1 = doc.selectFirst("h1")
        val rawTitle = (h1?.ownText()?.takeIf { it.isNotBlank() }
            ?: h1?.text()
            ?: doc.selectFirst("[itemprop=name]")?.text()
            ?: return null).cleanTitle()

        val siteYear = Regex("(\\d{4})").find(h1?.selectFirst("span")?.text().orEmpty())
            ?.value?.toIntOrNull()
        val sitePoster = doc.selectFirst("img.lazy-wc")?.imgUrl()
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val sitePlot = doc.selectFirst("[itemprop=description]")?.text()?.trim()
        val siteTags = doc.select("a[href*=film/tur/]").map { it.text().trim() }.distinct()

        val tmdbId = findTmdb("movie", rawTitle, siteYear)
        val det = tmdbId?.let {
            json(tmdb("movie/$it", "&append_to_response=credits,videos&include_video_language=tr,en,null"))
        }
        val tmdbTags = det?.optJSONArray("genres").objs().mapNotNull { it.str("name") }

        val trailerHls = det?.optJSONObject("videos").youtubeTrailer()?.let { ytTrailerHls(it) }

        return newMovieLoadResponse(det?.str("title") ?: rawTitle, url, TvType.Movie, url) {
            this.posterUrl = det?.str("poster_path")?.let { "$tmdbImg/w500$it" } ?: sitePoster
            this.backgroundPosterUrl = det?.str("backdrop_path")?.let { "$tmdbImg/original$it" }
            this.plot = det?.str("overview") ?: sitePlot
            this.year = det?.str("release_date")?.take(4)?.toIntOrNull() ?: siteYear
            this.tags = tmdbTags.takeIf { it.isNotEmpty() } ?: siteTags
            this.duration = det?.intOrNull("runtime")?.takeIf { it > 0 }
            this.score = det?.dblOrNull("vote_average")?.takeIf { it > 0 }?.let { Score.from10(it) }
            this.actors = det?.optJSONObject("credits").toActors()
            if (trailerHls != null) addTrailer(trailerHls, null, true)
        }
    }

    // ------------------------------------------------------------------ VİDEO LİNKLERİ

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = hdr, referer = "$mainUrl/").document
        var found = false
        val seen = HashSet<String>()

        val tabNames = doc.select("ul.tab li[data-number]")
            .associate { it.attr("data-number") to it.text().trim() }

        // Tüm kaynak butonları (Tek Part, 1.Part, 2.Part ...) — sayfadaki sırayla
        val players = LinkedHashMap<String, String>() // yol -> etiket
        for (box in doc.select(".series-watch-alternatives")) {
            val tab = tabNames[box.id()].orEmpty()
            for (btn in box.select("button[data-hhs]")) {
                val hhs = btn.attr("data-hhs")
                if (hhs.isBlank() || hhs.contains("404")) continue
                val btnLabel = btn.attr("title").ifBlank { btn.text() }.trim()
                players.putIfAbsent(hhs, listOf(tab, btnLabel).filter { it.isNotBlank() }.joinToString(" - "))
            }
        }
        // Kutu dışında kalan butonlar
        for (btn in doc.select("button[data-hhs]")) {
            val hhs = btn.attr("data-hhs")
            if (hhs.isBlank() || hhs.contains("404")) continue
            players.putIfAbsent(hhs, btn.attr("title").ifBlank { btn.text() }.trim())
        }

        for ((path, label) in players) {
            val playerUrl = fixUrl(path)
            val html = try {
                app.get(playerUrl, headers = hdr, referer = data).text
            } catch (e: Exception) {
                continue
            }
            if (emitFromPlayer(html, playerUrl, data, label, subtitleCallback, callback, seen)) found = true
        }

        if (!found) {
            for (f in doc.select("iframe[src]")) {
                val src = fixUrl(f.attr("src"))
                if (isAdFrame(src)) continue
                if (isYoutube(src)) {
                    // YouTube: sadece NewPipe
                    val id = ytRegex.find(src)?.groupValues?.get(1)
                    if (id != null && emitYoutube(id, "", callback, seen)) found = true
                    continue
                }
                if (loadExtractor(src, data, subtitleCallback, callback)) found = true
            }
        }
        return found
    }

    private val ytRegex = Regex(
        """(?:youtube(?:-nocookie)?\.com/(?:embed/|watch\?(?:[^"'\s]*&)?v=|v/|shorts/|live/)|youtu\.be/)([\w-]{11})"""
    )
    private val fileRegex = Regex(
        """["']?file["']?\s*:\s*["']([^"']+)["'](?:\s*,\s*["']?label["']?\s*:\s*["']([^"']*)["'])?"""
    )
    private val mediaRegex = Regex(
        """https?://[^\s"'<>\\]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s"'<>\\]*)?"""
    )
    private val notVideoRegex = Regex("""(?i)\.(swf|js|css|png|jpe?g|gif|webp|vtt|srt|ico|svg)(\?|$)""")

    /** YouTube bağlantısı mı? (bu bağlantılar sadece NewPipe ile açılır) */
    private fun isYoutube(url: String): Boolean {
        val u = url.lowercase(Locale.US)
        return u.contains("youtube.com") || u.contains("youtube-nocookie.com") ||
            u.contains("youtu.be") || u.contains("googlevideo.com")
    }

    private fun isAdFrame(src: String) =
        src.isBlank() || src.contains("recaptcha") || src.contains("404") ||
            src.contains("imasdk") || src.contains("doubleclick") || src.contains("googlesyndication")

    /** Oynatıcı sayfasından tüm kaynakları (HLS/MP4/YouTube/iframe) çıkarır. */
    private suspend fun emitFromPlayer(
        html: String,
        playerUrl: String,
        pageUrl: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        seen: HashSet<String>
    ): Boolean {
        var found = false
        val clean = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")

        val ytIds = LinkedHashSet<String>()
        ytRegex.findAll(clean).forEach { ytIds.add(it.groupValues[1]) }

        val files = LinkedHashMap<String, String>() // link -> kalite etiketi
        for (m in fileRegex.findAll(clean)) {
            var link = m.groupValues[1].trim()
            val q = m.groupValues.getOrNull(2).orEmpty()
            if (link.startsWith("//")) link = "https:$link"
            when {
                link.startsWith("http") -> {
                    if (notVideoRegex.containsMatchIn(link)) continue
                    if (isYoutube(link)) {
                        val yt = ytRegex.find(link)
                        if (yt != null) ytIds.add(yt.groupValues[1])
                        continue
                    }
                    files.putIfAbsent(link, q)
                }
                Regex("^[\\w-]{11}$").matches(link) && clean.contains("youtube", ignoreCase = true) ->
                    ytIds.add(link)
                link.contains(".m3u8") || link.contains(".mp4") || link.contains(".mpd") ->
                    files.putIfAbsent(fixUrl(link), q)
            }
        }
        for (m in mediaRegex.findAll(clean)) {
            if (!isYoutube(m.value)) files.putIfAbsent(m.value, "")
        }

        for ((link, q) in files) {
            if (emitVideo(link, label, q, pageUrl, callback, seen)) found = true
        }
        for (id in ytIds) {
            if (emitYoutube(id, label, callback, seen)) found = true
        }

        // Hiçbir şey bulunamadıysa iframe'lere bak (YouTube iframe'leri asla loadExtractor'a gitmez)
        if (!found && ytIds.isEmpty()) {
            for (f in Jsoup.parse(html, playerUrl).select("iframe[src]")) {
                val src = fixUrl(f.attr("src"))
                if (isAdFrame(src) || isYoutube(src)) continue
                if (loadExtractor(src, pageUrl, subtitleCallback, callback)) found = true
            }
        }
        return found
    }

    private suspend fun emitVideo(
        link: String,
        label: String,
        quality: String,
        pageUrl: String,
        callback: (ExtractorLink) -> Unit,
        seen: HashSet<String>
    ): Boolean {
        if (!seen.add(link)) return false
        val lower = link.lowercase(Locale.US)
        val type = when {
            lower.contains(".m3u8") -> ExtractorLinkType.M3U8
            lower.contains(".mpd") -> ExtractorLinkType.DASH
            else -> ExtractorLinkType.VIDEO
        }
        // twimg, Referer gelirse 403 veriyor (tarayıcı sadece Origin gönderiyor)
        val noReferer = lower.contains("twimg.com")

        callback(
            newExtractorLink(
                source = name,
                name = if (label.isNotBlank()) "$name $label" else name,
                url = link,
                type = type
            ) {
                this.referer = if (noReferer) "" else pageUrl
                this.quality = getQualityFromName(quality)
                this.headers = mapOf("Origin" to mainUrl, "User-Agent" to ua)
            }
        )
        return true
    }

    /** YouTube bölümleri: sadece NewPipe (YouTubeOriginal ile aynı mantık). Hata olursa 1 kez daha dener. */
    private suspend fun emitYoutube(
        id: String,
        label: String,
        callback: (ExtractorLink) -> Unit,
        seen: HashSet<String>
    ): Boolean {
        if (!seen.add("yt:$id")) return false
        val tag = if (label.isNotBlank()) "$label - YouTube" else "YouTube"

        var info: StreamInfo? = null
        for (attempt in 1..2) {
            try {
                TvYt.init()
                info = StreamInfo.getInfo("https://www.youtube.com/watch?v=$id")
                break
            } catch (e: Exception) {
                if (attempt == 2) logError(e)
            }
        }
        val si = info ?: return false

        val live = si.streamType == StreamType.LIVE_STREAM ||
            si.streamType == StreamType.AUDIO_LIVE_STREAM
        var ok = false

        val hls = si.hlsUrl
        if (!hls.isNullOrBlank()) {
            callback(
                newExtractorLink(name, "$name $tag HLS", hls, ExtractorLinkType.M3U8) {
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf("User-Agent" to if (live) TvYt.WEB_UA else TvYt.IOS_UA)
                }
            )
            ok = true
        }

        val progressive = si.videoStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedByDescending { ytHeight(it.resolution) }
        for (s in progressive) {
            val link = s.content
            if (link.isNullOrBlank()) continue
            val h = ytHeight(s.resolution)
            callback(
                newExtractorLink(name, "$name $tag ${s.resolution}", link, ExtractorLinkType.VIDEO) {
                    this.quality = if (h > 0) h else Qualities.Unknown.value
                    this.headers = mapOf(
                        "User-Agent" to when {
                            link.contains("c=IOS") -> TvYt.IOS_UA
                            link.contains("c=ANDROID") -> TvYt.ANDROID_UA
                            else -> TvYt.WEB_UA
                        }
                    )
                }
            )
            ok = true
        }
        return ok
    }

    /** Fragman için NewPipe HLS linki (yoksa null → fragman eklenmez). */
    private fun ytTrailerHls(id: String): String? = try {
        TvYt.init()
        StreamInfo.getInfo("https://www.youtube.com/watch?v=$id").hlsUrl?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        logError(e)
        null
    }

    private fun ytHeight(res: String?): Int =
        Regex("""(\d{3,4})p""").find(res ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: 0

    // ------------------------------------------------------------------ YARDIMCILAR

    private data class SiteEp(val season: Int, val number: Int, val url: String, val date: String?)

    private fun parseSiteEpisodes(doc: Document): List<SiteEp> =
        doc.select(".swiper-slide[data-season]").mapNotNull { s ->
            val a = s.selectFirst("a[href]") ?: return@mapNotNull null
            val season = s.attr("data-season").toIntOrNull() ?: 1
            val num = s.selectFirst("[itemprop=episodeNumber]")?.text()?.trim()?.toIntOrNull()
                ?: Regex("(\\d+)").find(a.selectFirst("h3")?.text().orEmpty())?.value?.toIntOrNull()
                ?: return@mapNotNull null
            SiteEp(
                season, num, fixUrl(a.attr("href")),
                s.selectFirst("meta[itemprop=datePublished]")?.attr("content")
            )
        }.distinctBy { it.url }.sortedWith(compareBy({ it.season }, { it.number }))

    private fun isMovieUrl(url: String) = url.contains("/film/") && !url.contains("/film/tur/")

    private fun Element.imgUrl(): String? {
        val raw = attr("data-src").ifBlank { attr("src") }
        return if (raw.isBlank()) null else fixUrl(raw)
    }

    private fun Element.toCard(): SearchResponse? {
        val a = (if (tagName() == "a") this else selectFirst("a[href]")) ?: return null
        val href = a.attr("href")
        if (href.isBlank() || href.startsWith("javascript") || href == "#") return null

        val title = (selectFirst("h3, h2, h4")?.text()?.takeIf { it.isNotBlank() }
            ?: a.selectFirst("img")?.attr("alt")?.takeIf { it.isNotBlank() }
            ?: return null).cleanTitle()
        val poster = a.selectFirst("img")?.imgUrl()
        val url = fixUrl(href)

        return if (isMovieUrl(url)) {
            newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster }
        } else {
            newTvSeriesSearchResponse(title, url, TvType.TvSeries) { this.posterUrl = poster }
        }
    }

    private fun String.cleanTitle(): String {
        var t = this.replace("&amp;", "&").trim()
        val re = Regex("(?i)\\s+(izle|full|hd)$")
        while (re.containsMatchIn(t)) t = t.replace(re, "").trim()
        return t
    }

    private fun norm(s: String?): String =
        Normalizer.normalize((s ?: "").lowercase(Locale.forLanguageTag("tr")), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('ı', 'i')
            .replace(Regex("[^a-z0-9]"), "")

    private fun parseDate(s: String?): Long? = try {
        s?.takeIf { it.length >= 10 }
            ?.let { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(it.take(10))?.time }
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------------ JSON YARDIMCILARI (org.json)

    private fun json(s: String?): JSONObject? = try {
        if (s.isNullOrBlank()) null else JSONObject(s)
    } catch (e: Exception) {
        null
    }

    private fun JSONObject.str(k: String): String? =
        if (!has(k) || isNull(k)) null else optString(k).trim().takeIf { it.isNotEmpty() }

    private fun JSONObject.intOrNull(k: String): Int? =
        if (!has(k) || isNull(k)) null else optInt(k)

    private fun JSONObject.dblOrNull(k: String): Double? =
        if (!has(k) || isNull(k)) null else optDouble(k)

    private fun JSONArray?.objs(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    // ------------------------------------------------------------------ TMDB

    private suspend fun tmdb(path: String, extra: String = ""): String? = try {
        app.get("$tmdbApi/$path?api_key=$tmdbKey&language=tr-TR$extra").text
    } catch (e: Exception) {
        null
    }

    private suspend fun findTmdb(kind: String, title: String, year: Int?): Int? {
        val q = URLEncoder.encode(title, "UTF-8")
        val yearParam = when {
            year == null -> ""
            kind == "tv" -> "&first_air_date_year=$year"
            else -> "&year=$year"
        }
        var list = json(tmdb("search/$kind", "&query=$q$yearParam"))?.optJSONArray("results").objs()
        if (list.isEmpty() && year != null) {
            list = json(tmdb("search/$kind", "&query=$q"))?.optJSONArray("results").objs()
        }
        if (list.isEmpty()) return null

        val n = norm(title)
        val exact = list.filter {
            norm(it.str("name") ?: it.str("title")) == n ||
                norm(it.str("original_name") ?: it.str("original_title")) == n
        }
        val tr = exact.firstOrNull { o ->
            o.optJSONArray("origin_country")?.let { a ->
                (0 until a.length()).any { i -> a.optString(i) == "TR" }
            } == true
        }
        return (tr ?: exact.firstOrNull() ?: list.firstOrNull())?.intOrNull("id")
    }

    private fun JSONObject?.toActors(): List<ActorData>? =
        this?.optJSONArray("cast").objs()
            .filter { it.str("name") != null }
            .take(25)
            .map {
                ActorData(
                    Actor(it.str("name")!!, it.str("profile_path")?.let { p -> "$tmdbImg/w185$p" }),
                    roleString = it.str("character")
                )
            }.takeIf { it.isNotEmpty() }

    private fun JSONObject?.youtubeTrailer(): String? {
        val vids = this?.optJSONArray("results").objs().filter { it.str("site") == "YouTube" }
        return (vids.firstOrNull { it.str("type") == "Trailer" } ?: vids.firstOrNull())?.str("key")
    }
}
