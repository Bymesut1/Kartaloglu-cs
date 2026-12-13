package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
import com.lagradost.cloudstream3.utils.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.nodes.Element
import java.math.BigInteger
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class Dizci : MainAPI() {
    override var mainUrl = DomainAyar.url("Dizci", "https://dizci.net")
    override var name = "Dızcı"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // ---------------------------------------------------------------- KATALOGLAR
    override val mainPage = mainPageOf(
        "$mainUrl/filmler/?sirala=latest" to "Yeni Eklenen Filmler",
        "$mainUrl/filmler/?sirala=popular" to "Popüler Filmler",
        "$mainUrl/filmler/?sirala=imdb" to "IMDb Puanı Yüksek Filmler",
        "$mainUrl/diziler/?sirala=latest" to "Yeni Diziler",
        "$mainUrl/diziler/?sirala=popular" to "Popüler Diziler",
        "$mainUrl/diziler/?durum=1" to "Devam Eden Diziler",
        "$mainUrl/turkce-dublaj/" to "Türkçe Dublajlı Filmler",
        "$mainUrl/altyazili-filmler/" to "Türkçe Altyazılı Filmler",
        "$mainUrl/tur/aksiyon/" to "Aksiyon",
        "$mainUrl/tur/animasyon/" to "Animasyon",
        "$mainUrl/tur/aile/" to "Aile",
        "$mainUrl/tur/belgesel/" to "Belgesel",
        "$mainUrl/tur/bilim-kurgu/" to "Bilim Kurgu",
        "$mainUrl/tur/dram/" to "Dram",
        "$mainUrl/tur/fantastik/" to "Fantastik",
        "$mainUrl/tur/gerilim/" to "Gerilim",
        "$mainUrl/tur/gizem/" to "Gizem",
        "$mainUrl/tur/komedi/" to "Komedi",
        "$mainUrl/tur/korku/" to "Korku",
        "$mainUrl/tur/macera/" to "Macera",
        "$mainUrl/tur/romantik/" to "Romantik",
        "$mainUrl/tur/suc/" to "Suç",
        "$mainUrl/tur/savas/" to "Savaş",
        "$mainUrl/tur/tarih/" to "Tarih"
    )

    private fun pageUrl(base: String, page: Int): String {
        if (page <= 1) return base
        return base + (if ("?" in base) "&" else "?") + "page=$page"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(pageUrl(request.data, page)).document
        val items = doc.select("article.movie-card")
            .mapNotNull { it.toSearchResult() }
            .distinctBy { it.url }
        val hasNext = doc.selectFirst("nav.pagination a[aria-label^=Sonraki]") != null
        return newHomePageResponse(request.name, items, hasNext)
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val a = selectFirst("a.movie-card-link") ?: return null
        val href = fixUrl(a.attr("href"))
        val title = selectFirst(".movie-card-title")?.text()?.trim()
        if (title.isNullOrBlank()) return null
        val poster = fixUrlNull(selectFirst("img")?.attr("src"))
        return if ("/dizi/" in href) {
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) { this.posterUrl = poster }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) { this.posterUrl = poster }
        }
    }

    // ---------------------------------------------------------------------- ARAMA
    override suspend fun search(query: String): List<SearchResponse> {
        val text = app.get(
            "$mainUrl/api/search/?q=${java.net.URLEncoder.encode(query, "UTF-8")}",
            headers = mapOf("Accept" to "application/json"),
            referer = "$mainUrl/ara/"
        ).text

        val json = JSONObject(text)
        val out = ArrayList<SearchResponse>()

        val movies = json.optJSONArray("movies")
        if (movies != null) {
            for (i in 0 until movies.length()) {
                val o = movies.optJSONObject(i) ?: continue
                val href = o.optString("href")
                val title = o.optString("title")
                if (href.isBlank() || title.isBlank()) continue
                val poster = o.optString("poster")
                out.add(newMovieSearchResponse(title, fixUrl(href), TvType.Movie) {
                    this.posterUrl = fixUrlNull(poster.ifBlank { null })
                })
            }
        }

        val series = json.optJSONArray("series")
        if (series != null) {
            for (i in 0 until series.length()) {
                val o = series.optJSONObject(i) ?: continue
                val href = o.optString("href")
                val title = o.optString("title")
                if (href.isBlank() || title.isBlank()) continue
                val poster = o.optString("poster")
                out.add(newTvSeriesSearchResponse(title, fixUrl(href), TvType.TvSeries) {
                    this.posterUrl = fixUrlNull(poster.ifBlank { null })
                })
            }
        }
        return out
    }

    // ----------------------------------------------------------------------- LOAD
    private fun org.jsoup.nodes.Document.creditChips(label: String) =
        select(".credit-block").firstOrNull { it.selectFirst("strong")?.text()?.trim() == label }
            ?.select(".chip-list > *")

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
        val isSeries = "/dizi/" in url
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null

        val poster = fixUrlNull(
            doc.selectFirst(if (isSeries) ".series-hero-poster img" else ".detail-poster img")
                ?.attr("src")
        )
        val plot = if (isSeries) doc.selectFirst(".series-description p")?.text()
        else doc.selectFirst("p.detail-lead")?.text()
        val tags = doc.creditChips("Türler")?.map { it.text() }
        val actors = doc.creditChips("Oyuncular")?.map { it.ownText().ifBlank { it.text() } }
            ?.filter { it.isNotBlank() }

        if (!isSeries) {
            val facts = doc.select("dl.movie-facts div")
            fun fact(k: String) = facts.firstOrNull { it.selectFirst("dt")?.text()?.trim() == k }
                ?.selectFirst("dd")?.text()?.trim()

            val year = fact("Yıl")?.toIntOrNull()
            val dur = fact("Süre")
            val minutes = dur?.let {
                val h = Regex("(\\d+)\\s*sa").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val m = Regex("(\\d+)\\s*dk").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                (h * 60 + m).takeIf { total -> total > 0 }
            }
            val imdb = doc.selectFirst(".imdb-fact")?.text()?.trim()

            return newMovieLoadResponse(title, url, TvType.Movie, url) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
                this.tags = tags
                this.duration = minutes
                this.score = Score.from10(imdb)
                addActors(actors)
            }
        }

        // ---- DİZİ
        val factsText = doc.selectFirst(".series-hero-facts")?.text().orEmpty()
        val imdb = Regex("IMDb\\s*([\\d.]+)").find(factsText)?.groupValues?.get(1)
        val year = doc.select(".series-hero-facts span").map { it.text().trim() }
            .firstOrNull { Regex("^\\d{4}").containsMatchIn(it) }?.take(4)?.toIntOrNull()

        val seasonUrls = doc.select(".season-strip a[href]").map { fixUrl(it.attr("href")) }
            .ifEmpty { listOf(fixUrl(url.trimEnd('/') + "/sezon/1/")) }

        val episodes = seasonUrls.amap { seasonUrl -> fetchSeasonEpisodes(seasonUrl) }
            .flatten()
            .distinctBy { it.data }
            .sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
            this.tags = tags
            this.score = Score.from10(imdb)
            addActors(actors)
        }
    }

    private suspend fun fetchSeasonEpisodes(seasonUrl: String): List<Episode> {
        val list = ArrayList<Episode>()
        var next: String? = seasonUrl
        var guard = 0
        val seen = HashSet<String>()
        while (next != null && seen.add(next) && guard++ < 80) {
            val d = app.get(next).document
            d.select("article.episode-card a[href*=/bolum/]").forEach { a ->
                val href = fixUrl(a.attr("href"))
                val m = Regex("/sezon/(\\d+)/bolum/(\\d+)").find(href)
                val s = m?.groupValues?.get(1)?.toIntOrNull()
                val e = m?.groupValues?.get(2)?.toIntOrNull()
                val epName = a.selectFirst(".episode-copy > strong")?.text()?.trim()
                list.add(newEpisode(href) {
                    this.name = epName
                    this.season = s
                    this.episode = e
                })
            }
            next = d.selectFirst("nav.pagination a[aria-label^=Sonraki]")
                ?.attr("href")?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }
        }
        return list
    }

    // ------------------------------------------------------------ VİDEO KAYNAKLARI
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val raw = app.get(data, referer = "$mainUrl/").text
        // Next.js (RSC) verisi içine kaçışlı gömülü: \"embedUrl\":\"...\"
        val text = raw.replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/")

        val versionRe = Regex("\"language\":\"(dub|sub)\",\"sources\":\\[(.*?)\\]")
        val objRe = Regex("\\{[^{}]*\\}")
        fun field(obj: String, key: String) =
            Regex("\"$key\":\"(.*?)\"").find(obj)?.groupValues?.get(1)

        val done = HashSet<String>()
        var found = false

        for (v in versionRe.findAll(text)) {
            val langLabel = if (v.groupValues[1] == "dub") "Dublaj" else "Altyazı"
            for (o in objRe.findAll(v.groupValues[2])) {
                val obj = o.value
                val embed = field(obj, "embedUrl") ?: continue
                if (!done.add("$langLabel|$embed")) continue
                val edition = field(obj, "edition")?.let { " $it" } ?: ""
                val label = "$langLabel$edition"
                val host = embed.lowercase()
                found = true
                try {
                    when {
                        "vidmoly" in host ->
                            jwHls(embed, "$label VidMoly", callback)

                        "rubyvidhub" in host || "streamruby" in host || "nuvorel" in host ->
                            jwHls(embed, "$label StreamRuby", callback)

                        "://ok.ru" in host || "odnoklassniki.ru" in host || ".ok.ru" in host ->
                            okRu(embed, label, callback)

                        "dzen.ru" in host ->
                            dzen(embed, label, callback)

                        "byse" in host || "filemoon" in host -> {
                            val ok = try {
                                byse(embed, label, callback)
                            } catch (_: Throwable) {
                                false
                            }
                            if (!ok) loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
                        }

                        // Sibnet, Netu vb.
                        else -> loadExtractor(embed, "$mainUrl/", subtitleCallback, callback)
                    }
                } catch (_: Throwable) {
                }
            }
        }
        return found
    }

    // ------------------------------------------------- VidMoly / StreamRuby (JWPlayer)
    private suspend fun jwHls(embedUrl: String, label: String, callback: (ExtractorLink) -> Unit) {
        val res = app.get(embedUrl, referer = "$mainUrl/")
        val fileRe = Regex("""file\s*:\s*["']([^"']+\.m3u8[^"']*)["']""")
        var m3u8 = fileRe.find(res.text)?.groupValues?.get(1)
        if (m3u8 == null && res.text.contains("eval(function(p,a,c,k,e,d)")) {
            m3u8 = fileRe.find(getAndUnpack(res.text))?.groupValues?.get(1)
        }
        if (m3u8 == null) return
        m3u8 = m3u8.replace("\\/", "/").replace("&amp;", "&")

        val base = Regex("^(https?://[^/]+)").find(res.url)?.value
            ?: Regex("^(https?://[^/]+)").find(embedUrl)?.value ?: mainUrl
        for (link in M3u8Helper.generateM3u8(
            source = label,
            streamUrl = m3u8,
            referer = "$base/",
            headers = mapOf("Origin" to base)
        )) {
            callback(link)
        }
    }

    // ------------------------------------------------------------------------ OK.ru
    private fun okQuality(name: String): Int = when (name) {
        "mobile" -> 144
        "lowest" -> 240
        "low" -> 360
        "sd" -> 480
        "hd" -> 720
        "full" -> 1080
        "quad" -> 1440
        "ultra" -> 2160
        else -> Qualities.Unknown.value
    }

    private suspend fun okRu(embedUrl: String, label: String, callback: (ExtractorLink) -> Unit) {
        val id = Regex("videoembed/(\\d+)").find(embedUrl)?.groupValues?.get(1) ?: return
        val doc = app.get("https://ok.ru/videoembed/$id", referer = "$mainUrl/").document

        val opt = doc.select("[data-options]").map { it.attr("data-options") }
            .firstOrNull { "flashvars" in it } ?: return
        val flash = JSONObject(opt).optJSONObject("flashvars") ?: return

        val metaAny = flash.opt("metadata")
        val meta: JSONObject = when (metaAny) {
            is JSONObject -> metaAny
            is String -> JSONObject(metaAny)
            else -> return
        }

        val videos = meta.optJSONArray("videos")
        if (videos != null) {
            for (i in 0 until videos.length()) {
                val v = videos.optJSONObject(i) ?: continue
                val qName = v.optString("name")
                val vUrl = v.optString("url")
                if (vUrl.isBlank() || v.optBoolean("disallowed", false)) continue
                val q = okQuality(qName)
                callback(
                    newExtractorLink(
                        "OK.ru",
                        "$label OK.ru ${qName.uppercase()}",
                        vUrl,
                        ExtractorLinkType.VIDEO
                    ) {
                        this.referer = "https://ok.ru/"
                        this.quality = q
                    }
                )
            }
        }

        val hls = meta.optString("hlsManifestUrl")
        if (hls.isNotBlank()) {
            for (link in M3u8Helper.generateM3u8(
                source = "$label OK.ru HLS",
                streamUrl = hls,
                referer = "https://ok.ru/"
            )) {
                callback(link)
            }
        }
    }

    // ------------------------------------------------------------------------- Dzen
    private suspend fun dzen(embedUrl: String, label: String, callback: (ExtractorLink) -> Unit) {
        val id = Regex("/embed/([A-Za-z0-9_-]+)").find(embedUrl)?.groupValues?.get(1) ?: return
        val text = app.get(
            "https://dzen.ru/embed/$id.json?from=zen",
            referer = "https://dzen.ru/embed/$id",
            headers = mapOf("Accept" to "application/json")
        ).text

        val urlRe = Regex("\"url\"\\s*:\\s*\"(https?:[^\"]+)\"")
        val seen = HashSet<String>()
        for (m in urlRe.findAll(text)) {
            val u = m.groupValues[1]
                .replace("\\u0026", "&")
                .replace("\\u003d", "=")
                .replace("\\/", "/")
            val low = u.lowercase()
            if (!seen.add(u)) continue

            when {
                ".m3u8" in low -> {
                    for (link in M3u8Helper.generateM3u8(
                        source = "$label Dzen HLS",
                        streamUrl = u,
                        referer = "https://dzen.ru/"
                    )) {
                        callback(link)
                    }
                }

                "dzen_dash" in low || ".mpd" in low -> {
                    callback(
                        newExtractorLink("Dzen", "$label Dzen", u, ExtractorLinkType.DASH) {
                            this.referer = "https://dzen.ru/"
                            this.quality = Qualities.Unknown.value
                        }
                    )
                }

                ".mp4" in low -> {
                    callback(
                        newExtractorLink("Dzen", "$label Dzen MP4", u, ExtractorLinkType.VIDEO) {
                            this.referer = "https://dzen.ru/"
                            this.quality = Qualities.Unknown.value
                        }
                    )
                }
            }
        }
    }

    // ============================================================ FileMoon (Byse)
    // Akış: details -> challenge -> attest(ECDSA) -> captcha(PoW) -> verify -> playback(AES-GCM)

    private val byseUa =
        "Mozilla/5.0 (Linux; Android 13; 21081111RG Build/TP1A.220624.014; wv) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.46 Mobile Safari/537.36"

    private fun b64u(bytes: ByteArray): String =
        android.util.Base64.encodeToString(
            bytes,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )

    private fun b64uDecode(s: String): ByteArray {
        val padded = s + "=".repeat((4 - s.length % 4) % 4)
        return android.util.Base64.decode(padded, android.util.Base64.URL_SAFE)
    }

    private fun u32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    private fun derToRaw(der: ByteArray): ByteArray {
        var i = 2
        if ((der[1].toInt() and 0x80) != 0) i = 2 + (der[1].toInt() and 0x7f)
        val rLen = der[i + 1].toInt() and 0xff
        val r = der.copyOfRange(i + 2, i + 2 + rLen)
        i = i + 2 + rLen
        val sLen = der[i + 1].toInt() and 0xff
        val s = der.copyOfRange(i + 2, i + 2 + sLen)
        return u32(BigInteger(1, r)) + u32(BigInteger(1, s))
    }

    // ---- PoW: Byse'nin özel ARX hash'i (pow-*.js'den birebir)
    private fun rotl(x: Int, n: Int): Int = (x shl n) or (x ushr (32 - n))

    private fun quarter(t: IntArray) {
        t[0] += t[1]; t[3] = rotl(t[3] xor t[0], 16)
        t[2] += t[3]; t[1] = rotl(t[1] xor t[2], 12)
        t[0] += t[1]; t[3] = rotl(t[3] xor t[0], 8)
        t[2] += t[3]; t[1] = rotl(t[1] xor t[2], 7)
    }

    private fun powHash(input: ByteArray): IntArray {
        val lr = -1640531535   // 2654435761
        val hr = -2048144777   // 2246822519
        val e = intArrayOf(1779033703, 3144134277L.toInt(), 1013904242, 2773480762L.toInt())
        for (b in input) {
            e[0] += (b.toInt() and 255)
            e[0] = rotl(e[0], 7)
            quarter(e)
        }
        for (i in 0 until 8) quarter(e)
        val r = IntArray(512)
        for (i in 0 until 512) {
            quarter(e)
            r[i] = e[0] xor e[2]
        }
        for (round in 0 until 2) {
            for (s in 0 until 512) {
                val a = r[s] and 511
                var c = r[s] + r[a]
                c = rotl(c, 13)
                c = c xor (r[(s + 1) and 511] * lr)
                r[s] = c
                e[0] = e[0] xor c
                quarter(e)
            }
        }
        val n = IntArray(8)
        for (i in 0 until 8) {
            quarter(e)
            var s = e[0]
            val a = i * 64
            for (c in 0 until 64) {
                val d = r[a + c]
                s += d
                s = rotl(s, 5)
                s = s xor (d * hr)
            }
            n[i] = s xor e[2]
        }
        return n
    }

    private fun leadingZeroBits(n: IntArray): Int {
        var total = 0
        for (w in n) {
            if (w == 0) {
                total += 32
                continue
            }
            return total + Integer.numberOfLeadingZeros(w)
        }
        return total
    }

    private fun solvePow(nonce: String, difficulty: Int): String? {
        if (difficulty <= 0) return "0"
        val prefix = "$nonce:"
        val deadline = System.currentTimeMillis() + 25_000
        var s = 0
        while (true) {
            val h = powHash((prefix + s).toByteArray(Charsets.ISO_8859_1))
            if (leadingZeroBits(h) >= difficulty) return s.toString()
            s++
            if (s % 256 == 0 && System.currentTimeMillis() > deadline) return null
        }
    }

    // ---- playback şifre çözme
    private fun byseDecrypt(pb: JSONObject): JSONObject? {
        val partsArr = pb.optJSONArray("key_parts") ?: return null
        val parts = ArrayList<String>()
        for (i in 0 until partsArr.length()) parts.add(partsArr.optString(i))

        var chosen: List<String> = parts
        val v = pb.optString("version").trim().toIntOrNull()
        if (v != null && v in 1..20) {
            val a = v
            val b = 31 - v
            if (a in 1..parts.size && b in 1..parts.size) {
                val sel = listOf(parts[a - 1], parts[b - 1]).filter { it.isNotEmpty() }
                if (sel.isNotEmpty()) chosen = sel
            }
        }

        var key = ByteArray(0)
        for (p in chosen) {
            if (p.isNotEmpty()) key += b64uDecode(p)
        }
        val iv = b64uDecode(pb.optString("iv"))
        val payload = b64uDecode(pb.optString("payload"))

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val plain = cipher.doFinal(payload)
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    private fun jsonBody(s: String) = s.toRequestBody("application/json".toMediaTypeOrNull())

    private suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>,
        referer: String,
        jar: MutableMap<String, String>
    ): String {
        val res = app.post(
            url,
            headers = headers,
            referer = referer,
            cookies = jar,
            requestBody = jsonBody(body)
        )
        jar.putAll(res.cookies)
        return res.text
    }

    private fun byseClient(): JSONObject {
        val c = JSONObject()
        c.put("user_agent", byseUa)
        c.put("architecture", "")
        c.put("bitness", "")
        c.put("platform", "Android")
        c.put("platform_version", "13.0.0")
        c.put("model", "21081111RG")
        c.put("ua_full_version", "158.0.8127.46")
        val brands = org.json.JSONArray()
        brands.put(JSONObject().put("brand", "Chromium").put("version", "158.0.8127.46"))
        brands.put(JSONObject().put("brand", "Not.A/Brand").put("version", "24.0.0.0"))
        brands.put(JSONObject().put("brand", "Android WebView").put("version", "158.0.8127.46"))
        c.put("brand_full_versions", brands)
        c.put("pixel_ratio", 2.75)
        c.put("screen_width", 393)
        c.put("screen_height", 873)
        c.put("color_depth", 24)
        c.put("languages", org.json.JSONArray().put("tr-TR").put("en-US"))
        c.put("timezone", "Europe/Istanbul")
        c.put("hardware_concurrency", 8)
        c.put("device_memory", 8)
        c.put("touch_points", 5)
        c.put("webgl_vendor", "ARM")
        c.put("webgl_renderer", "Mali-G77 MC9")
        c.put("canvas_hash", "0yrcEe2vqNhXrKZadzNRiq-JLR86i5bQYdu7KCkGfrw")
        c.put("audio_hash", "VoVtTDggNNjHMPbAIc8fUAZc73LS1fn4h3lY2vLQuD8")
        c.put("webgl_params_hash", "MzvmYFYyoeGRieggTd2kDXqYa6vgkkAFYPcyO4JO0fs")
        c.put("fonts_hash", "S9FsjOcxFOl6a7Q4aEqwwZBB4safB_0AFCl71Fgssas")
        c.put("codecs_hash", "qJye5DfMLC0co_nw835Vyx_VcUOEnA01Coov9OtwHZs")
        c.put("media_devices", "ai1ao1vi1")
        c.put("pointer_type", "coarse,touch")
        c.put(
            "extra",
            JSONObject().put("vendor", "Google Inc.").put("appVersion", byseUa.removePrefix("Mozilla/"))
        )
        return c
    }

    private suspend fun byse(
        embedUrl: String,
        label: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val code = Regex("/(?:e|d)/([A-Za-z0-9]+)").find(embedUrl)?.groupValues?.get(1)
            ?: embedUrl.trimEnd('/').substringAfterLast('/').substringBefore('?')
        if (code.isBlank()) return false
        val origin = Regex("^(https?://[^/]+)").find(embedUrl)?.value ?: return false

        val jar = HashMap<String, String>()
        val parentHost = mainUrl.substringAfter("://")
        val embedHeaders = mapOf(
            "User-Agent" to byseUa,
            "Accept" to "application/json",
            "X-Embed-Origin" to parentHost,
            "X-Embed-Referer" to "$mainUrl/",
            "X-Embed-Parent" to embedUrl
        )

        // 1) details -> iframe adresi
        val details = app.get(
            "$origin/api/videos/$code/embed/details",
            headers = embedHeaders,
            referer = embedUrl,
            cookies = jar
        )
        jar.putAll(details.cookies)
        val frameUrl = JSONObject(details.text).optString("embed_frame_url").trim()
        val frameOrigin = Regex("^(https?://[^/]+)").find(frameUrl)?.value ?: origin
        val pageUrl = if (frameUrl.isNotBlank()) frameUrl else embedUrl

        // iframe sayfası (cookie almak için, hata önemsiz)
        try {
            val page = app.get(pageUrl, headers = mapOf("User-Agent" to byseUa), referer = embedUrl, cookies = jar)
            jar.putAll(page.cookies)
        } catch (_: Throwable) {
        }

        val postHeaders = embedHeaders + mapOf("Origin" to frameOrigin, "Content-Type" to "application/json")

        // 2) settings
        val settings = app.get(
            "$frameOrigin/api/videos/$code/embed/settings",
            headers = embedHeaders,
            referer = pageUrl,
            cookies = jar
        )
        jar.putAll(settings.cookies)
        val captchaRequired = JSONObject(settings.text).optBoolean("captcha_required", false)

        // 3) challenge
        val chText = postJson(
            "$frameOrigin/api/videos/access/challenge",
            "",
            postHeaders,
            pageUrl,
            jar
        )
        val ch = JSONObject(chText)
        val challengeId = ch.optString("challenge_id")
        val nonce = ch.optString("nonce")
        if (challengeId.isBlank() || nonce.isBlank()) return false

        // 4) attest (ECDSA P-256, imza = nonce metni üzerinde)
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pub = kp.public as java.security.interfaces.ECPublicKey
        val sig = java.security.Signature.getInstance("SHA256withECDSA")
        sig.initSign(kp.private)
        sig.update(nonce.toByteArray(Charsets.UTF_8))
        val signature = b64u(derToRaw(sig.sign()))

        val jwk = JSONObject()
        jwk.put("crv", "P-256")
        jwk.put("ext", true)
        jwk.put("key_ops", org.json.JSONArray().put("verify"))
        jwk.put("kty", "EC")
        jwk.put("x", b64u(u32(pub.w.affineX)))
        jwk.put("y", b64u(u32(pub.w.affineY)))

        val attestBody = JSONObject()
        attestBody.put("viewer_id", "")
        attestBody.put("device_id", "")
        attestBody.put("challenge_id", challengeId)
        attestBody.put("nonce", nonce)
        attestBody.put("signature", signature)
        attestBody.put("public_key", jwk)
        attestBody.put("client", byseClient())
        attestBody.put("storage", JSONObject())
        attestBody.put("attributes", JSONObject().put("entropy", "high"))

        val at = JSONObject(
            postJson(
                "$frameOrigin/api/videos/access/attest",
                attestBody.toString(),
                postHeaders,
                pageUrl,
                jar
            )
        )
        val attToken = at.optString("token")
        if (attToken.isBlank()) return false

        val fp = JSONObject()
        fp.put("token", attToken)
        fp.put("viewer_id", at.optString("viewer_id"))
        fp.put("device_id", at.optString("device_id"))
        fp.put("confidence", at.optDouble("confidence", 0.5))

        // 5) captcha (PoW) -> verify
        var captchaToken = ""
        if (captchaRequired) {
            val cap = JSONObject(
                postJson(
                    "$frameOrigin/api/videos/$code/embed/captcha",
                    JSONObject().put("fingerprint", fp).toString(),
                    postHeaders,
                    pageUrl,
                    jar
                )
            )
            val powNonce = cap.optString("pow_nonce")
            val powDiff = cap.optInt("pow_difficulty", 0)
            val powToken = cap.optString("pow_token")
            if (powNonce.isBlank() || powToken.isBlank()) return false

            val solution = solvePow(powNonce, powDiff) ?: return false

            val verifyBody = JSONObject()
            verifyBody.put("pow_token", powToken)
            verifyBody.put("solution", solution)
            verifyBody.put("fingerprint", fp)
            val ver = JSONObject(
                postJson(
                    "$frameOrigin/api/videos/$code/embed/captcha/verify",
                    verifyBody.toString(),
                    postHeaders,
                    pageUrl,
                    jar
                )
            )
            if (ver.optString("status") != "ok") return false
            captchaToken = ver.optString("token")
        }

        // 6) playback
        val pbHeaders = if (captchaToken.isNotBlank()) postHeaders + ("X-Captcha-Token" to captchaToken)
        else postHeaders
        val pbRes = JSONObject(
            postJson(
                "$frameOrigin/api/videos/$code/embed/playback",
                JSONObject().put("fingerprint", fp).toString(),
                pbHeaders,
                pageUrl,
                jar
            )
        )
        val pb = pbRes.optJSONObject("playback") ?: return false
        val plain = byseDecrypt(pb) ?: return false

        val sources = plain.optJSONArray("sources") ?: return false
        var any = false
        for (i in 0 until sources.length()) {
            val s = sources.optJSONObject(i) ?: continue
            val url = s.optString("url")
            if (url.isBlank()) continue
            val mime = s.optString("mime_type").lowercase()
            val q = s.optInt("height", 0)
            val qLabel = s.optString("label")

            if ("mpegurl" in mime || ".m3u8" in url) {
                for (link in M3u8Helper.generateM3u8(
                    source = "$label FileMoon",
                    streamUrl = url,
                    referer = "$frameOrigin/",
                    headers = mapOf("Origin" to frameOrigin)
                )) {
                    callback(link)
                    any = true
                }
            } else {
                callback(
                    newExtractorLink(
                        "FileMoon",
                        "$label FileMoon $qLabel",
                        url,
                        ExtractorLinkType.VIDEO
                    ) {
                        this.referer = "$frameOrigin/"
                        this.quality = if (q > 0) q else Qualities.Unknown.value
                        this.headers = mapOf("Origin" to frameOrigin)
                    }
                )
                any = true
            }
        }
        return any
    }
}
