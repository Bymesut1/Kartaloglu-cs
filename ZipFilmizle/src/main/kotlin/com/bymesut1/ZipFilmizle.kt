package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

// DEBUG: logcat'e "ZipFilmizle" etiketiyle kayıt düşer (sorun çözülünce false yap).
private const val DEBUG = true
// true yaparsan hiç kaynak bulunamayınca listede "🐞" hata satırları görünür.
private const val SHOW_DEBUG_LINKS = false
private const val TAG = "ZipFilmizle"

// LoadVid m3u8'i adres olarak değil, POST cevabında METİN olarak veriyor; parçalar da ".png" gibi
// gizlenmiş. Oynatıcı bunu açabilsin diye telefonda küçük bir yerel sunucu çalışır:
// listeyi sunar, parçaları indirir ve baştaki sahte PNG verisini atar.
private object LocalHls {
    private class Item(val url: String, val text: String?, val headers: Map<String, String>)

    private val items = ConcurrentHashMap<String, Item>()
    private val counter = java.util.concurrent.atomic.AtomicInteger()
    private var server: ServerSocket? = null

    @Synchronized
    private fun port(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = s
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) { serve(c) }
            }
        }
        return s.localPort
    }

    private fun add(item: Item, ext: String): String {
        val id = "${counter.incrementAndGet()}.$ext"
        items[id] = item
        return "http://127.0.0.1:${port()}/$id"
    }

    fun playlist(text: String, base: String, headers: Map<String, String>): String =
        add(Item(base, rewrite(text, base, headers), headers), "m3u8")

    private fun rewrite(text: String, base: String, headers: Map<String, String>): String {
        fun abs(u: String) = runCatching { URI(base).resolve(u).toString() }.getOrDefault(u)
        var variant = false
        return text.lines().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> line
                line.startsWith("#") -> {
                    if (line.startsWith("#EXT-X-STREAM-INF")) variant = true
                    Regex("URI=\"([^\"]+)\"").replace(line) { "URI=\"${abs(it.groupValues[1])}\"" }
                }
                else -> {
                    val ext = if (variant) "m3u8" else "ts"
                    variant = false
                    add(Item(abs(line), null, headers), ext)
                }
            }
        }
    }

    private fun tsOffset(b: ByteArray): Int {
        val sync = 0x47.toByte()
        var i = 0
        while (i + 564 < b.size) {
            if (b[i] == sync && b[i + 188] == sync && b[i + 376] == sync && b[i + 564] == sync) return i
            i++
        }
        return 0
    }

    private fun serve(socket: Socket) {
        try {
            socket.use { c ->
                val reader = c.getInputStream().bufferedReader()
                val first = reader.readLine() ?: return
                while (!reader.readLine().isNullOrEmpty()) { /* başlıkları geç */ }
                val method = first.substringBefore(" ")
                val id = first.substringAfter(" /").substringBefore(" ").substringBefore("?")
                val item = items[id]
                var type = "application/vnd.apple.mpegurl"
                var body = ByteArray(0)
                var status = "200 OK"
                try {
                    if (item == null) {
                        status = "404 Not Found"
                    } else if (item.text != null) {
                        body = item.text.toByteArray()
                    } else {
                        val request = okhttp3.Request.Builder().url(item.url)
                        item.headers.forEach { (k, v) -> request.header(k, v) }
                        app.baseClient.newCall(request.build()).execute().use { res ->
                            val responseBody = res.body
                            if (!res.isSuccessful || responseBody == null) {
                                status = "502 Bad Gateway"
                            } else if (id.endsWith(".m3u8")) {
                                body = rewrite(responseBody.string(), item.url, item.headers).toByteArray()
                            } else {
                                val data = responseBody.bytes()
                                val off = tsOffset(data)
                                body = data.copyOfRange(off, data.size)
                                type = "video/mp2t"
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "yerel sunucu hatası: ${e.message}")
                    status = "502 Bad Gateway"
                }
                val out = c.getOutputStream()
                out.write(
                    "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()
                )
                if (method != "HEAD") out.write(body)
                out.flush()
            }
        } catch (ignored: Exception) {
            // oynatıcı bağlantıyı kapattı
        }
    }
}

class ZipFilmizle : MainAPI() {
    override var mainUrl = DomainAyar.url("ZipFilmizle", "https://www.zipfilmizle.org")
    override var name = "ZipFilmizle"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = false
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Yeni Eklenen Filmler",
        "$mainUrl/en-cok-izlenenler/" to "En Çok İzlenenler",
        "$mainUrl/aile-filmleri/" to "Aile",
        "$mainUrl/aksiyon-filmleri/" to "Aksiyon",
        "$mainUrl/animasyon-filmleri/" to "Animasyon",
        "$mainUrl/belgeseller/" to "Belgesel",
        "$mainUrl/bilim-kurgu-filmleri/" to "Bilim Kurgu",
        "$mainUrl/biyografi-filmleri/" to "Biyografi",
        "$mainUrl/casusluk-filmleri/" to "Casusluk",
        "$mainUrl/dini-filmler/" to "Dini",
        "$mainUrl/dram-filmleri/" to "Dram",
        "$mainUrl/fantastik-filmler/" to "Fantastik",
        "$mainUrl/genclik-filmleri/" to "Gençlik",
        "$mainUrl/gerilim-filmleri/" to "Gerilim",
        "$mainUrl/gizem-filmleri/" to "Gizem",
        "$mainUrl/hint-filmleri/" to "Hint",
        "$mainUrl/komedi-filmleri/" to "Komedi",
        "$mainUrl/korku-filmleri/" to "Korku",
        "$mainUrl/macera-filmleri/" to "Macera",
        "$mainUrl/muzikal-filmler/" to "Müzikal",
        "$mainUrl/polisiye-filmler/" to "Polisiye",
        "$mainUrl/politik-filmler/" to "Politik",
        "$mainUrl/psikolojik-filmler/" to "Psikolojik",
        "$mainUrl/romantik-filmler/" to "Romantik",
        "$mainUrl/savas-filmleri/" to "Savaş",
        "$mainUrl/spor-filmleri/" to "Spor",
        "$mainUrl/suc-filmleri/" to "Suç",
        "$mainUrl/tarihi-filmler/" to "Tarihi",
        "$mainUrl/tavsiye-filmler/" to "Tavsiye",
        "$mainUrl/western-filmler/" to "Western"
    )

    // ---------------------------------------------------------------- Yardımcılar

    private val mediaRegex = Regex(
        """https?://[^\s"'<>\\]+?(?:\.(?:m3u8|mp4|mpd)|/(?:master|playlist|index)\.txt|/hls/[A-Za-z0-9%_=+-]{40,})[^\s"'<>\\]*"""
    )

    // matrudas.com/hls/<base64> : uzantısız ama doğrudan m3u8 döner
    private val hlsPathRegex = Regex("""/hls/[A-Za-z0-9%_=+-]{40,}""")

    private val urlRegex = Regex("""(?:https?:)?//[^\s"'<>\\)]+""")

    private val assetRegex =
        Regex("""(?i)\.(?:js|css|png|jpe?g|gif|svg|webp|ico|woff2?|ttf|otf|map)(?:[?#].*)?$""")

    private val yearRegex = Regex("""\b(?:19|20)\d{2}\b""")

    private val badFrameHosts = listOf(
        "google", "facebook", "doubleclick", "aarems", "wargamings",
        "disqus", "youtube", "twitter", "cloudflare", "jsdelivr", "bootstrapcdn",
        "jquery", "w3.org", "w3c", "fontawesome", "gstatic", "googleapis",
        "schema.org", "cdnjs", "unpkg", "devtools"
    )

    private fun log(msg: String) {
        if (DEBUG) Log.d(TAG, msg)
    }

    // Hata satırları tampona yazılır; sadece HİÇ kaynak bulunamazsa listeye eklenir.
    // (Eskiden her zaman ekleniyordu, oynatıcı sahte "debug.local" linkini açıp
    //  "Source error / ERROR_CODE_IO_NETWORK_CONNECTION_FAILED" veriyordu.)
    private val dbgBuf = java.util.Collections.synchronizedList(mutableListOf<String>())

    // getVideo ile alınan kaynak adresi -> o oturumun çerezleri (master.txt çerezsiz "security error" veriyor)
    private val fireCookies = java.util.concurrent.ConcurrentHashMap<String, String>()
    @Volatile private var vidmolyTried = false
    @Volatile private var vidmolyOk = false
    private val UA_FLOW =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private fun dbg(msg: String) {
        Log.d(TAG, msg)
        if (DEBUG) dbgBuf.add(msg)
    }

    // Uzun sayfa gövdesini logcat'e parça parça yazar (logcat ~4000 karakterde keser)
    private fun dumpBody(tag: String, text: String, limit: Int = 30000) {
        if (!DEBUG) return
        text.take(limit).chunked(3000).forEachIndexed { i, c -> Log.d(TAG, "BODY[$tag#$i] $c") }
    }

    private fun cleanTitle(t: String): String =
        t.replace(Regex("""\s*Anasayfa\s*>.*$"""), "").replace(
            Regex("""(?i)\s*(Full\s*HD\s*Film|Full\s*Film\s*HD|HD\s*Full\s*Film|Full\s*Film|Full\s*HD|HD\s*Film|Türkçe\s*Dublaj|Türkçe\s*Altyazılı)?\s*izle\s*$"""),
            ""
        ).trim()

    private fun originOf(url: String): String =
        runCatching {
            val u = URI(url)
            "${u.scheme}://${u.host}/"
        }.getOrDefault("$mainUrl/")

    private fun sourceName(url: String, label: String): String {
        if (label.isNotBlank() && !label.startsWith("Kaynak")) return label
        val u = url.lowercase()
        return when {
            "matrudas" in u || "vidmoly" in u -> "Vidmoly"
            "drewimplemnt" in u || "hexload" in u || "/bronze/" in u -> "Bronz"
            "loadvid" in u -> "LoadVid"
            "97bf1" in u || "isthefull" in u -> "FASTM"
            else -> runCatching { URI(url).host.removePrefix("www.") }.getOrDefault("ZipFilmizle")
        }
    }

    // ---------------------------------------------------------------- Ana sayfa / arama

    private fun Element.toSearchResult(): SearchResponse? {
        val a = this.selectFirst("div.movief a") ?: this.selectFirst("a") ?: return null
        val href = fixUrlNull(a.attr("href")) ?: return null
        val title = cleanTitle(
            a.text().trim().ifBlank { this.selectFirst("img")?.attr("alt")?.trim() ?: "" }
        )
        if (title.isBlank()) return null

        val img = this.selectFirst("img[data-src]") ?: this.selectFirst("img")
        val poster = img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.startsWith("http") }

        return newMovieSearchResponse(title, href, TvType.Movie) {
            this.posterUrl = fixUrlNull(poster)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page <= 1) request.data else "${request.data}page/$page/"
        val doc = app.get(url, referer = "$mainUrl/").document
        val items = doc.select("div.moviefilm").mapNotNull { it.toSearchResult() }
        log("getMainPage url=$url kart=${items.size}")
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get("$mainUrl/", params = mapOf("s" to query), referer = "$mainUrl/").document
        val items = doc.select("div.moviefilm").mapNotNull { it.toSearchResult() }
        log("search q=$query sonuç=${items.size}")
        return items
    }

    // ---------------------------------------------------------------- Detay

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, referer = "$mainUrl/").document

        val rawTitle = doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: run {
                log("load: başlık bulunamadı url=$url")
                return null
            }
        val title = cleanTitle(rawTitle)

        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("div.filmcontent img[data-src]")?.attr("data-src")
            ?: doc.selectFirst("div.filmcontent img")?.attr("src")

        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?: doc.selectFirst("meta[name=description]")?.attr("content")

        val year = yearRegex.findAll(rawTitle).lastOrNull()?.value?.toIntOrNull()
        val tags = doc.select("a[rel=category tag]").map { it.text().trim() }.filter { it.isNotBlank() }

        log("load: title=$title year=$year poster=$poster iframe=${doc.select("iframe").size}")

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = fixUrlNull(poster)
            this.year = year
            this.plot = plot
            this.tags = tags
        }
    }

    // ---------------------------------------------------------------- Kaynaklar

    private fun extractFrames(doc: Document): List<String> {
        val out = LinkedHashSet<String>()

        doc.select("iframe").forEach { f ->
            listOf("src", "data-src", "data-lazy-src", "data-fpo-src").forEach { attr ->
                val v = f.attr(attr).trim()
                if (v.isNotBlank() && !v.startsWith("data:") && !v.startsWith("about:")) {
                    val full = fixUrl(v.replace("&amp;", "&"))
                    if (badFrameHosts.none { full.contains(it, true) }) out.add(full)
                }
            }
        }

        // Script ile yazılan / gizli kalan oynatıcı adresleri
        val html = doc.html().replace("\\/", "/").replace("&amp;", "&")
        Regex("""https?://[^\s"'<>\\]*(?:oynat\.zipfilmizle|oynat\.buzfilmizle3|matrudas|vidmoly|drewimplemnt)[^\s"'<>\\]*""")
            .findAll(html)
            .forEach { out.add(it.value) }

        return out.toList()
    }

    // \/ \uXXXX \xXX kaçışlarını açar, packed JS'i çözer, base64 içindeki adresleri ortaya çıkarır
    private fun expand(raw: String): String {
        var t = raw.replace("\\/", "/").replace("&amp;", "&")
        t = Regex("""\\u([0-9a-fA-F]{4})""").replace(t) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        t = Regex("""\\x([0-9a-fA-F]{2})""").replace(t) {
            it.groupValues[1].toInt(16).toChar().toString()
        }

        val extra = StringBuilder()

        if (raw.contains("eval(function(p,a,c,k,e,d)")) {
            try {
                extra.append("\n").append(getAndUnpack(raw).replace("\\/", "/"))
                log("packed JS çözüldü")
            } catch (e: Exception) {
                log("unpack hata: ${e.message}")
            }
        }

        // atob("...") ve uzun base64 dizeleri
        val b64 = Regex("""["']([A-Za-z0-9+/_-]{24,}={0,2})["']""")
        b64.findAll(t).take(40).forEach { m ->
            try {
                val s = m.groupValues[1].replace('-', '+').replace('_', '/')
                val dec = String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), Charsets.UTF_8)
                if (dec.contains("http") || dec.contains(".m3u8") || dec.contains(".mp4")) {
                    extra.append("\n").append(dec.replace("\\/", "/"))
                }
            } catch (ignored: Exception) {
            }
        }

        return t + extra.toString()
    }

    private val blockedHosts = listOf(
        "jsdelivr", "bootstrapcdn", "cloudflare", "googleapis", "gstatic", "jquery",
        "w3.org", "schema.org", "fontawesome", "google-analytics", "googletagmanager",
        "devtools", "facebook.com", "twitter.com", "instagram.com"
    )

    private val hostRegex =
        Regex("""^https?://[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?::\d+)?(?:/|$)""")

    private fun candidates(text: String, selfUrl: String): List<String> =
        urlRegex.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', '\\') }
            .map { if (it.startsWith("//")) "https:$it" else it }
            .filter { u ->
                u != selfUrl &&
                    hostRegex.containsMatchIn(u) &&
                    blockedHosts.none { u.contains(it, true) } &&
                    badFrameHosts.none { u.contains(it, true) } &&
                    !assetRegex.containsMatchIn(u) &&
                    !u.contains("/assets/") &&
                    !u.contains(DomainAyar.host("ZipFilmizle", "https://www.zipfilmizle.org"))
            }
            .distinct()
            .sortedByDescending { if (it.contains("player", true) || it.contains("embed", true)) 1 else 0 }
            .toList()

    private suspend fun emitM3u8(
        name: String,
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        headers: Map<String, String> = emptyMap(),
        single: Boolean = false
    ): Boolean {
        val links = if (single) null else try {
            M3u8Helper.generateM3u8(source = name, streamUrl = url, referer = referer, headers = headers)
        } catch (e: Exception) {
            log("generateM3u8 hata: ${e.message} url=$url")
            null
        }

        if (!links.isNullOrEmpty()) {
            log("m3u8 ($name) ${links.size} kalite")
            links.forEach(callback)
        } else {
            log("m3u8 ($name) tek link olarak veriliyor: $url")
            callback(
                newExtractorLink(name, name, url, ExtractorLinkType.M3U8) {
                    this.referer = referer
                    this.headers = headers
                    this.quality = Qualities.Unknown.value
                }
            )
        }
        return true
    }

    private suspend fun emitVideo(
        name: String,
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        log("video ($name): $url")
        callback(
            newExtractorLink(name, name, url, ExtractorLinkType.VIDEO) {
                this.referer = referer
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }

    private suspend fun emitMedia(
        name: String,
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val l = url.lowercase()
        val hls = l.contains(".m3u8") || hlsPathRegex.containsMatchIn(l) ||
            Regex("""/(?:master|playlist|index)\.txt""").containsMatchIn(l)
        if (hls && name.equals("Vidmoly", true)) {
            vidmolyTried = true
            val ck = fireCookies[url]?.takeIf { it.isNotBlank() }
                ?: runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            val refs = listOf(referer, originOf(url), "https://vidmoly.to/").distinct()
            fun mk(r: String, withOrigin: Boolean): Map<String, String> {
                val h = LinkedHashMap<String, String>()
                h["User-Agent"] = UA_FLOW
                if (ck.isNotBlank()) h["Cookie"] = ck
                if (withOrigin) h["Origin"] = originOf(r).trimEnd('/')
                return h
            }
            var goodRef = refs.first()
            var goodHdr: Map<String, String> = mk(goodRef, false)
            var verified = false
            probe@ for (r in refs) {
                for (withOrigin in listOf(false, true)) {
                    val h = mk(r, withOrigin)
                    val head = try {
                        app.get(url, referer = r, headers = h, timeout = 10L).text.take(300)
                    } catch (e: Exception) {
                        "HATA ${e.message}"
                    }
                    val ok = head.contains("#EXTM3U")
                    dbg("vidmoly probe ref=$r origin=$withOrigin cookie=${ck.isNotBlank()} ok=$ok ${if (ok) "" else head.take(60).replace("\n", " ")}")
                    if (ok) {
                        goodRef = r; goodHdr = h; verified = true
                        break@probe
                    }
                }
            }
            vidmolyOk = verified
            dbg("vidmoly medya=$url verified=$verified")
            return emitM3u8(name, url, goodRef, callback, goodHdr, single = true)
        }
        return if (hls) emitM3u8(name, url, referer, callback, emptyMap(), name.contains("bronz", true)) // m3u8 / master.txt / playlist.txt
        else emitVideo(name, url, referer, callback)
    }

    private fun fixUtf8Url(u: String): String {
        var s = u
        if (s.all { it.code <= 0xFF }) {
            val re = String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            if (!re.contains('\uFFFD')) s = re
        }
        if (s.contains('?')) return s
        val idx = s.lastIndexOf('/')
        if (idx < 8) return s
        val name = s.substring(idx + 1)
        val enc = runCatching {
            java.net.URLEncoder.encode(java.net.URLDecoder.decode(name, "UTF-8"), "UTF-8").replace("+", "%20")
        }.getOrDefault(name)
        return s.substring(0, idx + 1) + enc
    }

    // FirePlayer: sayfa videoyu "?do=getVideo" POST isteğiyle veriyor.
    // Cevap {"videoSrc":"https://..."} (bazı oynatıcılarda videoSource / securedLink) döner.
    // Buradan sadece gerçek kaynağın ADRESİ alınır; adresin çözümü handleEmbed'de yapılır.
    private suspend fun fireGetVideo(url: String, referer: String): String? {
        val clean = url.substringBefore("?").substringBefore("#")
        val id = clean.trimEnd('/').substringAfterLast("/")
        val origin = originOf(clean) // sonunda "/" var

        var cookies: Map<String, String> = emptyMap()
        val apis = LinkedHashSet<String>()
        try {
            val page = app.get(clean, referer = referer, headers = mapOf("Sec-Fetch-Dest" to "iframe", "User-Agent" to UA_FLOW), timeout = 15L)
            cookies = page.cookies
            // Bazı filmlerde sayfa doğrudan BRONZ/hexload adresine yönleniyor (302)
            if (page.url.contains("hexload")) return page.url
            val html = page.text.replace("\\/", "/")
            log("fireplayer sayfa kod=${page.code} uzunluk=${html.length}")
            Regex("""["']([^"'\s]*do=getVideo[^"'\s]*)["']""").findAll(html).forEach { m ->
                val g = m.groupValues[1]
                if (!g.contains("+") && !g.startsWith("&")) {
                    runCatching { URI(clean).resolve(g).toString() }.getOrNull()?.let { apis.add(it) }
                }
            }
        } catch (e: Exception) {
            dbg("fireplayer sayfa hatası: ${e.message}")
        }
        apis.add("$clean?do=getVideo")
        apis.add("${origin}player/index.php?data=$id&do=getVideo")

        val refs = listOf(referer, "").distinct()
        for (api in apis) {
            for (r in refs) {
                var postCk: Map<String, String> = emptyMap()
                val body = try {
                    val pr = app.post(
                        api,
                        data = mapOf("hash" to id, "r" to r),
                        headers = mapOf(
                            "X-Requested-With" to "XMLHttpRequest",
                            "Accept" to "*/*",
                            "User-Agent" to UA_FLOW,
                            "Origin" to origin.trimEnd('/')
                        ),
                        referer = clean,
                        cookies = cookies,
                        timeout = 15L
                    )
                    postCk = pr.cookies
                    pr.text
                } catch (e: Exception) {
                    dbg("fireplayer istek hatası: ${e.message}")
                    ""
                }
                log("fireplayer $api r=$r -> ${body.take(400).replace("\n", " ")}")
                val txt = body.replace("\\/", "/").replace("\\u0026", "&")
                val cands = LinkedHashSet<String>()
                listOf("securedLink", "videoSrc", "videoSource").forEach { k ->
                    Regex("\"$k\"\\s*:\\s*\"(https?:[^\"]+)\"").find(txt)?.groupValues?.get(1)
                        ?.takeIf { it.isNotBlank() }?.let { cands.add(it) }
                }
                mediaRegex.findAll(txt).forEach { cands.add(it.value) }
                Regex("""https?://[^\s"'<>\\]*isthefull\.workers\.dev/[^\s"'<>\\]+""").findAll(txt).forEach { cands.add(it.value) }
                // Öncelik: imzalı (md5/expires) -> /hls/ -> imzasız (master.txt)
                val ordered = cands.sortedBy { u ->
                    when {
                        u.contains("md5=") || u.contains("expires=") -> 0
                        hlsPathRegex.containsMatchIn(u) -> 1
                        else -> 2
                    }
                }
                val ckStr = (cookies + postCk).entries.joinToString("; ") { "${it.key}=${it.value}" }
                var src: String? = null
                val probeLog = StringBuilder()
                for (c in ordered) {
                    val h = LinkedHashMap<String, String>()
                    h["User-Agent"] = UA_FLOW
                    if (ckStr.isNotBlank()) h["Cookie"] = ckStr
                    val okc = try {
                        app.get(c, referer = clean, headers = h, timeout = 10L).text.take(300).contains("#EXTM3U")
                    } catch (e: Exception) {
                        false
                    }
                    probeLog.append(if (okc) "OK:" else "X:").append(c.substringAfter("//").take(40)).append(" ")
                    if (okc) { src = c; break }
                }
                dbg("fireplayer aday sırası/sonuç: $probeLog")
                if (src == null) src = ordered.firstOrNull()
                if (src != null) {
                    fireCookies[src] = (cookies + postCk).entries.joinToString("; ") { "${it.key}=${it.value}" }
                    return src
                }
                dbg("fireplayer boş: ${body.take(120).replace("\n", " ")}")
            }
        }
        dbg("fireplayer cevap vermedi: $clean")
        return null
    }

    // BRONZ kaynağı: myplayersvideo.xyz/bronze/index.php?id=https://hexload.com/<id>
    // Hexload sayfasından / indirme isteğinden gerçek video adresi alınmaya çalışılır.
    private suspend fun hexload(
        name: String,
        hexUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val id = hexUrl.trimEnd('/').substringAfterLast("/").removePrefix("embed-").substringBefore(".")
        val origin = originOf(hexUrl).trimEnd('/')
        log("hexload id=$id url=$hexUrl")

        var cookies: Map<String, String> = emptyMap()
        try {
            val page = app.get(hexUrl, referer = referer, timeout = 15L)
            cookies = page.cookies
            log("hexload sayfa kod=${page.code} uzunluk=${page.text.length}")
            dumpBody("hexload", page.text, 8000)
            val txt = expand(page.text)
            val m = mediaRegex.find(txt)?.value
            if (m != null) return emitMedia(name, fixUtf8Url(m), "$origin/", callback)
        } catch (e: Exception) {
            dbg("hexload sayfa hatası: ${e.message}")
        }

        try {
            val body = app.post(
                "$origin/download",
                data = mapOf(
                    "op" to "download3",
                    "id" to id,
                    "ajax" to "1",
                    "method_free" to "1",
                    "dataType" to "json"
                ),
                headers = mapOf(
                    "X-Requested-With" to "XMLHttpRequest",
                    "Origin" to origin
                ),
                referer = hexUrl,
                cookies = cookies,
                timeout = 15L
            ).text
            log("hexload download -> ${body.take(500).replace("\n", " ")}")
            val txt = body.replace("\\/", "/").replace("\\u0026", "&")
            val src = Regex("\"url\"\\s*:\\s*\"(https?:[^\"]+)\"").find(txt)?.groupValues?.get(1)
                ?: mediaRegex.find(txt)?.value
            if (src != null) return emitMedia(name, fixUtf8Url(src), "$origin/", callback)
        } catch (e: Exception) {
            dbg("hexload istek hatası: ${e.message}")
        }

        return viaWebView(name, hexUrl, referer, callback)
    }

    // LoadVid: sayfadaki videoToken + videoHash, /videos/resolve-token adresine POST edilir;
    // cevap doğrudan m3u8 metnidir.
    private suspend fun loadvid(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val origin = originOf(url).trimEnd('/')
            val page = app.get(url, referer = referer, headers = mapOf("User-Agent" to UA_FLOW), timeout = 15L)
            val html = page.text
            fun config(key: String) = Regex("""\b$key\s*:\s*['"]([^'"]*)['"]""").find(html)
                ?.groupValues?.get(1)?.replace("\\/", "/")?.takeIf { it.isNotBlank() }

            val hash = config("videoHash") ?: url.substringBefore("?").trimEnd('/').substringAfterLast("/")
            val token = config("videoToken")
            val headers = mapOf("User-Agent" to UA_FLOW, "Referer" to "$origin/", "Origin" to origin)

            if (token == null) {
                val direct = config("videoUrl") ?: run {
                    dbg("loadvid: videoToken bulunamadı kod=${page.code}")
                    return false
                }
                return emitM3u8("LoadVid", direct, "$origin/", callback, headers, single = true)
            }

            val csrf = page.document.selectFirst("meta[name=csrf-token]")?.attr("content").orEmpty()
            val json = JSONObject().put("token", token).put("hash", hash).toString()
            val res = app.post(
                "$origin/videos/resolve-token",
                headers = mapOf(
                    "User-Agent" to UA_FLOW,
                    "Accept" to "application/vnd.apple.mpegurl,*/*",
                    "X-CSRF-TOKEN" to csrf,
                    "Origin" to origin
                ),
                referer = url,
                cookies = page.cookies,
                requestBody = json.toRequestBody("application/json".toMediaTypeOrNull()),
                timeout = 15L
            )
            val m3u8 = res.text
            if (!m3u8.contains("#EXTM3U")) {
                dbg("loadvid: resolve-token kod=${res.code} ${m3u8.take(120)}")
                return false
            }

            // Altyazı varsa ekle (yoksa / okunamazsa sorun değil)
            runCatching {
                val txt = app.get("$origin/videos/subtitles/$hash", referer = url, timeout = 10L).text
                val list = JSONObject(txt).optJSONArray("subtitles")
                for (i in 0 until (list?.length() ?: 0)) {
                    val o = list?.optJSONObject(i) ?: continue
                    val file = listOf("url", "file", "src").map { o.optString(it) }
                        .firstOrNull { it.isNotBlank() } ?: continue
                    val language = listOf("label", "language", "lang").map { o.optString(it) }
                        .firstOrNull { it.isNotBlank() } ?: "Türkçe"
                    subtitleCallback(SubtitleFile(language, URI(url).resolve(file).toString()))
                }
            }

            val local = LocalHls.playlist(m3u8, url, headers)
            log("loadvid hazır: $local")
            callback(
                newExtractorLink("LoadVid", "LoadVid", local, ExtractorLinkType.M3U8) {
                    this.referer = "$origin/"
                    this.quality = Qualities.Unknown.value
                }
            )
            true
        } catch (e: Exception) {
            dbg("loadvid hatası: ${e.message}")
            false
        }
    }

    // Vidmoly (matrudas): master.txt sunucu tarafında başlık/çerez kontrolü yapıyor ("security error").
    // Link şifreli değil; WebView'in gerçek isteği (UA, Referer, Origin, Sec-*, çerez) birebir yakalanıp
    // oynatıcıya aynen verilir. Hangi başlıkların gerekli olduğu logcat'e yazılır.
    private suspend fun vidmolyViaCapturedRequest(
        name: String,
        playerUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            log("Vidmoly: WebView isteği yakalanıyor: $playerUrl")
            val resolver = WebViewResolver(
                Regex("""(?i)/(?:master|playlist|index)\.txt|\.m3u8"""),
                timeout = 20_000L
            )
            val (req, _) = resolver.resolveUsingWebView(url = playerUrl, referer = referer) { true }
            if (req == null) {
                dbg("Vidmoly: WebView master isteği yakalayamadı")
                return false
            }
            val media = req.url.toString()
            val hdr = LinkedHashMap<String, String>()
            for (i in 0 until req.headers.size) {
                val k = req.headers.name(i)
                val v = req.headers.value(i)
                if (k.equals("Accept-Encoding", true) || k.equals("Host", true) ||
                    k.equals("Connection", true) || k.equals("Range", true) ||
                    k.equals("Content-Length", true)
                ) continue
                hdr[k] = v
            }
            val cm = android.webkit.CookieManager.getInstance()
            val ck = listOf(media, playerUrl).mapNotNull { runCatching { cm.getCookie(it) }.getOrNull() }
                .filter { it.isNotBlank() }.joinToString("; ")
            if (ck.isNotBlank() && hdr.keys.none { it.equals("Cookie", true) }) hdr["Cookie"] = ck

            dbg("Vidmoly yakalanan istek: $media")
            dbg("Vidmoly başlıklar: " + hdr.entries.joinToString(" | ") {
                if (it.key.equals("Cookie", true)) "Cookie=<${it.value.length} karakter>" else "${it.key}=${it.value.take(80)}"
            })

            val ref = hdr.entries.firstOrNull { it.key.equals("Referer", true) }?.value ?: playerUrl
            hdr.keys.removeAll { it.equals("Referer", true) }
            if (hdr.keys.none { it.equals("User-Agent", true) }) hdr["User-Agent"] = UA_FLOW

            // Yakalanan başlıklarla uygulama tarafında doğrulama
            val head = try {
                app.get(media, referer = ref, headers = hdr, timeout = 10L).text.take(300)
            } catch (e: Exception) {
                "HATA ${e.message}"
            }
            val ok = head.contains("#EXTM3U")
            dbg("Vidmoly yakalanan istekle doğrulama ok=$ok ${if (ok) "" else head.take(80).replace("\n", " ")}")
            vidmolyTried = true
            vidmolyOk = ok
            // Doğrulansa da doğrulanmasa da aynı başlıklarla ver (ExoPlayer bazen farklı davranır)
            emitM3u8(name, media, ref, callback, hdr, single = true)
            true
        } catch (e: Exception) {
            dbg("Vidmoly yakalama hatası: ${e.message}")
            false
        }
    }

    // Son çare: gizli WebView (sadece bir kez, kısa süreli)
    private suspend fun viaWebView(
        name: String,
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (name.equals("Vidmoly", true)) {
            if (vidmolyViaCapturedRequest(name, url, referer, callback)) return true
        }
        return try {
            log("WebView deneniyor: $url")
            val resolver = WebViewResolver(
                Regex("""(?i)\.(?:m3u8|mp4|mpd)(?:[?#].*)?$|/(?:master|playlist|index)\.txt"""),
                timeout = 15_000L
            )
            val captured = app.get(url, referer = referer, interceptor = resolver).url
            log("WebView yakaladı: $captured")
            if (mediaRegex.containsMatchIn(captured)) {
                emitMedia(name, captured, if (name.equals("Vidmoly", true)) url else originOf(url), callback)
            } else {
                dbg("WebView medya yakalayamadı ($name)")
                false
            }
        } catch (e: Exception) {
            dbg("WebView hata ($name): ${e.message}")
            false
        }
    }

    // FASTM: https://name.isthefull.workers.dev/<id>/hd  (uzantısız; m3u8 de olabilir, doğrudan mp4 de)
    // Küçük bir Range isteğiyle türü anlaşılır: "#EXTM3U" varsa HLS, yoksa doğrudan video verilir.
    private suspend fun fastm(
        name: String,
        url: String,
        referer: String,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val refs = listOf("https://myplayersvideo.xyz/", referer, "$mainUrl/").distinct()
        val hdr = mapOf("User-Agent" to UA_FLOW)
        var goodRef = refs.first()
        var isHls = false
        var reachable = false
        probe@ for (r in refs) {
            val res = try {
                app.get(url, referer = r, headers = hdr + mapOf("Range" to "bytes=0-1023"), timeout = 10L)
            } catch (e: Exception) {
                dbg("fastm probe hata ref=$r: ${e.message}")
                continue
            }
            val head = res.text.take(300)
            dbg("fastm probe ref=$r kod=${res.code} hls=${head.contains("#EXTM3U")}")
            if (head.contains("#EXTM3U")) {
                goodRef = r; isHls = true; reachable = true
                break@probe
            }
            if (res.code in 200..206 && !head.trimStart().startsWith("<")) {
                goodRef = r; reachable = true
                break@probe
            }
        }
        log("fastm $url hls=$isHls reachable=$reachable")
        return if (isHls) {
            emitM3u8(name, url, goodRef, callback, hdr)
        } else {
            // Doğrulanamasa bile link verilir; oynatıcı referer/UA ile kendisi dener
            callback(
                newExtractorLink(name, name, url, ExtractorLinkType.VIDEO) {
                    this.referer = goodRef
                    this.headers = hdr
                    this.quality = Qualities.P1080.value
                }
            )
            true
        }
    }

    private suspend fun handleEmbed(
        url: String,
        label: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        depth: Int = 0
    ): Boolean {
        val name = sourceName(url, label)
        val lower = url.lowercase()
        log("handleEmbed[$depth] $name -> $url (referer=$referer)")

        if (lower.contains("loadvid") && lower.contains("/videos/play/")) {
            return loadvid(url, referer, subtitleCallback, callback)
        }

        if (lower.contains("isthefull.workers.dev")) {
            return fastm("FASTM", url, referer, callback)
        }

        if (mediaRegex.containsMatchIn(lower) && !lower.contains("/bronze/")) {
            return emitMedia(name, url, referer, callback)
        }

        // matrudas.com/m3/<base64> gibi adresler: son parça base64 ile gerçek adresi saklıyor
        if (lower.contains("/m3/")) {
            val seg = url.substringAfter("/m3/").substringBefore("?").substringBefore("#").trimEnd('/')
            val dec = runCatching {
                var s = seg.replace('-', '+').replace('_', '/')
                while (s.length % 4 != 0) s += "="
                String(android.util.Base64.decode(s, android.util.Base64.DEFAULT), Charsets.UTF_8).trim()
            }.getOrNull()
            if (dec != null && dec.startsWith("http") && dec != url) {
                log("m3 çözüldü: $dec")
                if (handleEmbed(dec, label, referer, subtitleCallback, callback, depth + 1)) return true
            }
        }

        // BRONZ: .../bronze/index.php?id=https://hexload.com/<id>
        val decoded = runCatching { java.net.URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)
        val hexUrl = Regex("""https?://(?:www\.)?hexload\.[a-z]+/[A-Za-z0-9_./-]+""").find(decoded)?.value
        if (hexUrl != null) {
            if (hexload(name, hexUrl, url, callback)) return true
            dbg("hexload çözülemedi ($name): $hexUrl")
            return false
        }

        // FirePlayer: getVideo cevabındaki adres (matrudas / vevocloud / bronze ...) ayrıca çözülür
        var fireTried = false
        if (lower.contains("/fireplayer/video/") || lower.contains("do=getvideo") || (lower.contains("matrudas") && lower.contains("/video/"))) {
            fireTried = true
            val src = fireGetVideo(url, referer)
            if (src != null) {
                log("fireplayer kaynak ($name): $src")
                if (handleEmbed(src, label, url, subtitleCallback, callback, depth + 1)) return true
                dbg("fireplayer kaynağı çözülemedi ($name): $src")
                return false
            }
        }

        if (!lower.contains("oynat.") && !fireTried) {
            val extracted = try {
                loadExtractor(url, referer, subtitleCallback, callback)
            } catch (e: Exception) {
                log("loadExtractor hata: ${e.message}")
                false
            }
            log("loadExtractor sonuç=$extracted url=$url")
            if (extracted) return true
        }

        if (depth > 4) return false

        val res = try {
            app.get(
                url,
                referer = referer,
                headers = mapOf(
                    "Accept" to "text/html,application/xhtml+xml,*/*",
                    "Sec-Fetch-Dest" to "iframe"
                ),
                timeout = 15L
            )
        } catch (e: Exception) {
            dbg("istek hatası ($name): ${e.message}")
            return false
        }

        log("fetch kod=${res.code} final=${res.url}")
        // Asıl oynatıcı sayfaları (matrudas, vevocloud ...) bir sonraki hata ayıklama için loglanır
        if (depth >= 2) dumpBody("$name-d$depth", res.text, 12000)

        val text = expand(res.text)
        val embedReferer = originOf(url)

        // JW Player: var setup = {"sources":[{"file":"https://...workers.dev/<id>/hd","type":"mp4","label":"720p"}, ...]}
        // Adreslerde uzantı olmadığı için mediaRegex bunları yakalayamıyordu.
        val jwSources = Regex("""\{\s*"file"\s*:\s*"(https?:[^"]+)"\s*,\s*"type"\s*:\s*"[^"]*"\s*,\s*"label"\s*:\s*"([^"]*)"""")
            .findAll(res.text.replace("\\/", "/")).toList()
        if (jwSources.isNotEmpty()) {
            val jwRef = originOf(url) // https://myplayersvideo.xyz/ (workers.dev bunu referer olarak bekliyor)
            log("jw sources=${jwSources.size} referer=$jwRef")
            jwSources.forEach { m ->
                val file = m.groupValues[1]
                val lbl = m.groupValues[2]
                val q = Regex("""\d+""").find(lbl)?.value?.toIntOrNull() ?: Qualities.Unknown.value
                callback(
                    newExtractorLink("FASTM", "FASTM $lbl", file, ExtractorLinkType.VIDEO) {
                        this.referer = jwRef
                        this.headers = mapOf("User-Agent" to UA_FLOW)
                        this.quality = q
                    }
                )
            }
            return true
        }

        val medias = mediaRegex.findAll(text).map { it.value }.distinct()
            .sortedByDescending { if (it.contains("master", true)) 1 else 0 }
            .toList()
        log("medya bulundu=${medias.size} $medias")
        // Aynı kaynaktan tek video yeter (listede çift "Vidmoly" görünmesin)
        for (m in medias) {
            if (emitMedia(name, m, embedReferer, callback)) return true
        }

        // Sayfa FirePlayer ise doğrudan sor
        if (!fireTried && text.contains("do=getVideo")) {
            val src = fireGetVideo(url, referer)
            if (src != null && src != url) {
                if (handleEmbed(src, label, url, subtitleCallback, callback, depth + 1)) return true
            }
        }

        // İç iframe / adaylar (en fazla 4, sadece ilk katmanda aday taraması)
        val next = LinkedHashSet<String>()
        res.document.select("iframe").forEach { f ->
            val src = (f.attr("src").ifBlank { f.attr("data-src") }).trim()
            if (src.isNotBlank() && !src.startsWith("data:") && !src.startsWith("about:")) {
                runCatching { URI(url).resolve(src).toString() }.getOrNull()?.let { next.add(it) }
            }
        }
        if (depth == 0) next.addAll(candidates(text, url))

        for (n in next.take(4)) {
            if (badFrameHosts.any { n.contains(it, true) }) continue
            log("aday: $n")
            if (handleEmbed(n, label, url, subtitleCallback, callback, depth + 1)) return true
        }

        // Gerçek oynatıcı sayfasında (matrudas / vevocloud ...) video çıkmadıysa gizli WebView dene.
        // oynat.* ve fireplayer sayfaları tıklama bekleyen kabuklar; onlarda WebView denenmez.
        if (!lower.contains("oynat.") && !lower.contains("/fireplayer/video/")) {
            dbg("statik çıkarım başarısız ($name) kod=${res.code} aday=${next.size} url=$url")
            return viaWebView(name, url, referer, callback)
        }
        return false
    }

    private suspend fun processPage(
        pageUrl: String,
        label: String,
        firstDoc: Document,
        base: String,
        seen: MutableSet<String>,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = if (pageUrl == "$base/") {
            firstDoc
        } else {
            try {
                app.get(pageUrl, referer = "$base/").document
            } catch (e: Exception) {
                dbg("part sayfası açılamadı $pageUrl: ${e.message}")
                return false
            }
        }

        val frames = extractFrames(doc)
        log("[$label] iframe=${frames.size}: ${frames.joinToString(" | ")}")

        var ok = false
        for (frame in frames) {
            if (!seen.add(frame)) continue
            val r = try {
                handleEmbed(frame, label, pageUrl, subtitleCallback, callback)
            } catch (e: Exception) {
                dbg("handleEmbed istisna ($label): ${e.message}")
                false
            }
            if (r) ok = true else dbg("BAŞARISIZ [$label]: $frame")
        }
        return ok
    }

    // Film sayfasındaki kaynak (part) bağlantılarını bulur; bulunamazsa 2 ve 3 numaralı part sayfaları denenir
    private fun partPages(doc: Document, base: String): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        map["$base/"] = "Kaynak 1"
        val defaults = mapOf(2 to "Kaynak 2", 3 to "Kaynak 3")
        val basePath = runCatching { URI(base).path.trimEnd('/') }.getOrDefault("")
        if (basePath.isNotBlank()) {
            val rx = Regex("^" + Regex.escape(basePath) + "/(\\d{1,2})/?$")
            doc.select("a[href]").forEach { a ->
                val abs = fixUrlNull(a.attr("href").trim().substringBefore("#")) ?: return@forEach
                val path = runCatching { URI(abs).path }.getOrNull() ?: return@forEach
                val n = rx.find(path)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
                if (n < 2) return@forEach
                map.putIfAbsent("$base/$n/", "Kaynak $n")
            }
        }
        defaults.forEach { (n, l) -> map.putIfAbsent("$base/$n/", l) }
        return map
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        log("loadLinks data=$data")
        dbgBuf.clear()
        vidmolyTried = false
        vidmolyOk = false

        // Sıra: 1 = Vidmoly, 2 ve 3 = diğer kaynaklar (adı linkten anlaşılır)
        val base = data.trimEnd('/').removeSuffix("/1")
        val firstDoc = try {
            app.get("$base/", referer = "$mainUrl/").document
        } catch (e: Exception) {
            dbg("film sayfası açılamadı: ${e.message}")
            org.jsoup.Jsoup.parse("")
        }

        val pages = partPages(firstDoc, base)
        log("kaynak sayfa=${pages.size}: ${pages.entries.joinToString(" | ") { "${it.value}:${it.key}" }}")

        val seen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        // Üç kaynak AYNI ANDA denenir; linkler kovalarda toplanır, sonra sırayla verilir
        val entries = pages.entries.toList()
        val buckets = entries.map { java.util.Collections.synchronizedList(mutableListOf<ExtractorLink>()) }
        val results = entries.indices.toList().amap { i ->
            try {
                processPage(entries[i].key, entries[i].value, firstDoc, base, seen, subtitleCallback) { buckets[i].add(it) }
            } catch (e: Exception) {
                dbg("kaynak hatası (${entries[i].value}): ${e.message}")
                false
            }
        }
        // Gerçekten link üretip üretmediğine bakılır (bazı çıkarıcılar link vermeden "true" döner)
        val hasLinks = buckets.map { it.isNotEmpty() }
        val found = hasLinks.any { it }

        // Sıra: Vidmoly, FASTM, BRONZ. Aynı link iki kez, BRONZ birden fazla gösterilmez.
        val emitted = HashSet<String>()
        var bronzDone = false
        buckets.forEach { b ->
            b.toList().forEach { link ->
                if (link.name.contains("bronz", true)) {
                    if (bronzDone) return@forEach
                    bronzDone = true
                }
                if (emitted.add(link.name + "|" + link.url)) callback(link)
            }
        }

        if ((!found || (vidmolyTried && !vidmolyOk)) && DEBUG && SHOW_DEBUG_LINKS) {
            dbgBuf.toList().takeLast(6).forEach { msg ->
                callback(
                    newExtractorLink("DEBUG", "🐞 ${msg.take(300)}", "https://debug.local/", ExtractorLinkType.VIDEO) {
                        this.quality = Qualities.Unknown.value
                    }
                )
            }
        }

        log("loadLinks bitti found=$found")
        return found
    }
}
