@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
// ! https://github.com/recloudstream/extensions/blob/master/InvidiousProvider/src/main/kotlin/recloudstream/InvidiousProvider.kt

package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.StringUtils.encodeUri
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class YouTube : MainAPI() {
    override var mainUrl              = DomainAyar.url("YouTube", "https://eu.yt.chocolatemoo53.com")
    override var name                 = "YouTube"
    override val hasMainPage          = true
    override var lang                 = "tr"
    override val supportedTypes       = setOf(TvType.Others)

    // Tum kaynaklar (API, DASH, HLS canli yayin, MP4, companion/HTML sayfa) tek sunucudan gelir.
    // Adres "Alan Adi & Ayarlar" ekranindan degistirilebilir (varsayilan: eu.yt.chocolatemoo53.com).
    // get() kullanildigi icin degisiklik uygulamayi yeniden baslatmadan gecerli olur.
    private val instances: List<String>
        get() = listOf(DomainAyar.host("YouTube", "https://eu.yt.chocolatemoo53.com"))

    private fun isJson(body: String) = body.startsWith("[") || body.startsWith("{")

    private suspend fun apiText(path: String): String? {
        for (host in instances) {
            try {
                val res  = app.get("https://$host$path")
                val body = res.text
                if (res.code == 200 && isJson(body)) return body
            } catch (_: Exception) { }
        }
        return null
    }

    // Duz DASH manifest (baslik / cerez / local=true yok). Sadece son yedek olarak kullanilir:
    // oynarken parca isteginde 403 verebiliyor.
    private suspend fun dashManifest(videoId: String): String? {
        val path = "/api/manifest/dash/id/$videoId"
        for (host in instances) {
            try {
                val res = app.get("https://$host$path")
                val t   = res.text
                if (res.code == 200 && t.contains("<MPD") && !t.contains("NaN")) return "https://$host$path"
            } catch (_: Exception) { }
        }
        return null
    }

    // local=true: parcalar googlevideo yerine instance uzerinden gelir (IP kilidi 403'unu onler)
    private fun dashWithLocal(u: String): String {
        var r = u
        if (!r.contains("local=true"))   r += (if (r.contains("?")) "&" else "?") + "local=true"
        if (!r.contains("unique_res=1")) r += "&unique_res=1"
        return r
    }

    // Manifest gecerli mi? (canli yayinda "PTNaNS" suresi uretiliyor -> ExoPlayer cokuyor)
    private suspend fun checkDash(host: String, url: String): String? = try {
        val res = app.get(url, headers = playHeaders(host))
        val t   = res.text
        if (res.code == 200 && t.contains("<MPD") && t.contains("<AdaptationSet") && !t.contains("NaN")) url else null
    } catch (_: Exception) { null }

    // Tarayicinin kullandigi "companion" manifest: check= imzasi her sayfa acilisinda degisir,
    // o yuzden watch sayfasindan okunur.
    private suspend fun companionDashUrl(host: String, videoId: String): String? = try {
        val res  = app.get("https://$host/watch?v=$videoId", headers = playHeaders(host))
        val html = res.text.replace("&amp;", "&").replace("\\u0026", "&").replace("\\/", "/")
        val rx   = Regex("""(https?://[A-Za-z0-9.\-]+)?(/companion/api/manifest/dash/id/$videoId\?[^"'<>\s\\]+)""")
        val m    = rx.find(html)
        if (m == null) null else m.groupValues[1].ifBlank { "https://$host" } + m.groupValues[2]
    } catch (_: Exception) { null }

    private suspend fun validDash(host: String, videoId: String, apiDashUrl: String?): String? {
        val base = if (!apiDashUrl.isNullOrBlank()) absUrl(host, apiDashUrl)
                   else "https://$host/api/manifest/dash/id/$videoId"
        return checkDash(host, dashWithLocal(base))
    }

    // Once tarayicinin manifesti, olmazsa sunucunun local=true manifesti
    private suspend fun bestDash(host: String, videoId: String): String? =
        companionDashUrl(host, videoId)?.let { checkDash(host, it) } ?: validDash(host, videoId, null)

    // Ara sunucu icin ayni secimin coroutine kullanmayan (normal thread'de calisan) hali
    private fun proxyDash(host: String, videoId: String): String? {
        val headers = playHeaders(host)
        fun valid(t: String?) = t != null && t.contains("<MPD") && t.contains("<AdaptationSet") && !t.contains("NaN")

        val html = YtProxy.text("https://$host/watch?v=$videoId", headers)
            ?.replace("&amp;", "&")?.replace("\\u0026", "&")?.replace("\\/", "/")
        if (html != null) {
            val m = Regex("""(https?://[A-Za-z0-9.\-]+)?(/companion/api/manifest/dash/id/$videoId\?[^"'<>\s\\]+)""").find(html)
            if (m != null) {
                val url = m.groupValues[1].ifBlank { "https://$host" } + m.groupValues[2]
                if (valid(YtProxy.text(url, headers))) return url
            }
        }
        val plain = dashWithLocal("https://$host/api/manifest/dash/id/$videoId")
        return if (valid(YtProxy.text(plain, headers))) plain else null
    }

    private val browserUa = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36"

    // Sunucu videoplayback isteklerini "captcha_verified" cerezi olmadan 403 ile reddediyor.
    // DIKKAT: 1794810006 = 16 Kasim 2026, yani bu cerezin suresi DOLMUS. Tarayicida siteyi ac,
    // DevTools > Ag > istek basliklari > Cookie icindeki yeni captcha_verified=... degerini yapistir.
    private val captchaCookie =
        "captcha_verified=1794810006.full..b45f6030ddcb2c5d2dac0b1b41dbad2a926141a6f2d36125971c1c75edfb59a0"

    private fun playHeaders(host: String): Map<String, String> {
        val h = mutableMapOf(
            "User-Agent" to browserUa,
            "Referer"    to "https://$host/",
            "Origin"     to "https://$host",
        )
        if (captchaCookie.isNotBlank() && host.endsWith("chocolatemoo53.com")) h["Cookie"] = captchaCookie
        return h
    }

    private fun absUrl(host: String, u: String): String = when {
        u.startsWith("http") -> u
        u.startsWith("//")   -> "https:$u"
        u.startsWith("/")    -> "https://$host$u"
        else                 -> "https://$host/$u"
    }

    private fun withLocal(u: String): String =
        if (u.contains("local=true")) u else u + (if (u.contains("?")) "&" else "?") + "local=true"

    fun thumb(videoId: String, size: String) = "https://i.ytimg.com/vi/$videoId/$size.jpg"

    private suspend fun entries(path: String): List<SearchEntry> {
        val body = apiText(path) ?: return emptyList()
        return tryParseJson<List<SearchEntry>>(body) ?: emptyList()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val region = lang.uppercase()
        val fields = "fields=videoId,title"

        // Bazi Invidious surumleri trending "type" parametresini yok sayip her kategoride
        // ayni listeyi donduruyor. Ayni liste gelirse o bolumu arama sonucuyla dolduruyoruz.
        val trend = entries("/api/v1/trending?region=$region&type=news&$fields")
        val lists = mutableListOf(HomePageList("Trend", trend.map { it.toSearchResponse(this) }, true))

        val extra = listOf(
            Triple("Müzik", "music", "müzik klip"),
            Triple("Film", "movies", "film fragman"),
            Triple("Oyun", "gaming", "oyun gameplay"),
        )
        for ((name, type, query) in extra) {
            var items = entries("/api/v1/trending?region=$region&type=$type&$fields")
            val same = items.take(5).map { it.videoId } == trend.take(5).map { it.videoId }
            if (items.isEmpty() || same) {
                items = entries("/api/v1/search?q=${query.encodeUri()}&region=$region&page=1&type=video&$fields")
            }
            lists.add(HomePageList(name, items.map { it.toSearchResponse(this) }, true))
        }

        return newHomePageResponse(lists, false)
    }

    // this function gets called when you search for something
    override suspend fun search(query: String): List<SearchResponse> {
        val body = apiText(
            "/api/v1/search?q=${query.encodeUri()}&region=${lang.uppercase()}&page=1&type=video&fields=videoId,title"
        ) ?: return emptyList()

        return tryParseJson<List<SearchEntry>>(body)?.map { it.toSearchResponse(this) } ?: emptyList()
    }

    override suspend fun load(url: String): LoadResponse? {
        val videoId = Regex("watch\\?v=([a-zA-Z0-9_-]+)").find(url)?.groupValues?.get(1) ?: return null
        val body    = apiText(
            "/api/v1/videos/$videoId?region=${lang.uppercase()}&fields=videoId,title,description,recommendedVideos,author,authorThumbnails,formatStreams"
        ) ?: return null

        return tryParseJson<VideoEntry>(body)?.toLoadResponse(this)
    }

    private data class SearchEntry(val title: String = "", val videoId: String = "") {
        fun toSearchResponse(provider: YouTube): SearchResponse {
            return provider.newMovieSearchResponse(
                title,
                "${provider.mainUrl}/watch?v=${videoId}",
                TvType.Others
            ) {
                this.posterUrl = provider.thumb(videoId, "mqdefault")
            }
        }
    }

    private data class VideoEntry(
        val title: String = "",
        val description: String? = null,
        val videoId: String = "",
        val recommendedVideos: List<SearchEntry>? = null,
        val author: String? = null,
        val authorThumbnails: List<Thumbnail>? = null
    ) {
        suspend fun toLoadResponse(provider: YouTube): LoadResponse {
            return provider.newMovieLoadResponse(
                title,
                "${provider.mainUrl}/watch?v=${videoId}",
                TvType.Others,
                videoId
            ) {
                plot            = description
                posterUrl       = provider.thumb(videoId, "hqdefault")
                recommendations = recommendedVideos?.map { it.toSearchResponse(provider) }
                actors          = listOf(ActorData(Actor(
                    author ?: "",
                    authorThumbnails?.lastOrNull()?.url ?: ""
                )))
            }
        }
    }

    private data class Thumbnail(val url: String = "")

    private data class FormatStream(
        val url: String? = null,
        val itag: String? = null,
        val qualityLabel: String? = null,
        val quality: String? = null
    )

    private data class LinkInfo(
        val liveNow: Boolean? = null,
        val hlsUrl: String? = null,
        val dashUrl: String? = null,
        val formatStreams: List<FormatStream>? = null
    )

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        var found = false

        // 1) ANA KAYNAK: 127.0.0.1 ara sunucu. Canli yayinda manifest "NaN" oldugu icin null doner.
        // Yayinlama (cast) sirasinda TV telefonun 127.0.0.1 adresine erisemez, o yuzden atlanir.
        if (!isCasting) {
            for (host in instances) {
                val local = YtProxy.register(playHeaders(host)) { proxyDash(host, data) } ?: continue
                callback(
                    ExtractorLink("YouTube", "YouTube", local, "", Qualities.P1080.value, false, mapOf(), null, true)
                )
                found = true
                break
            }
        }

        // 2) YEDEK KAYNAKLAR
        for (host in instances) {
            val body = try {
                val res = app.get(headers = playHeaders(host), url = "https://$host/api/v1/videos/$data?local=true&region=${lang.uppercase()}&fields=liveNow,hlsUrl,dashUrl,formatStreams")
                if (res.code == 200 && isJson(res.text)) res.text else null
            } catch (_: Exception) { null } ?: continue

            val info   = tryParseJson<LinkInfo>(body) ?: continue
            // Invidious normal videolarda da hlsUrl dondurur (ama bu HLS 3001 hatasi verir).
            // Bu yuzden canli yayin tespiti sadece liveNow / yt_live_broadcast ile yapilir.
            val isLive = info.liveNow == true || info.hlsUrl?.contains("yt_live_broadcast") == true

            // --- CANLI YAYIN: HLS ---
            if (isLive && !info.hlsUrl.isNullOrBlank()) {
                callback(
                    ExtractorLink(
                        "YouTube", "YouTube Canli", withLocal(absUrl(host, info.hlsUrl)),
                        "", Qualities.Unknown.value, true, mapOf(), null, false
                    )
                )
                found = true
            }

            if (!isLive) {
                // --- YEDEK 1: dogrudan DASH ---
                val dash = bestDash(host, data)
                if (dash != null) {
                    callback(
                        ExtractorLink(
                            "YouTube", "YouTube Yedek DASH", dash,
                            "https://$host/", Qualities.P720.value, false, playHeaders(host), null, true
                        )
                    )
                    found = true
                }

                // --- YEDEK 2: duz mp4 (video+ses birlikte, 360p/720p) ---
                info.formatStreams.orEmpty()
                    .filter { !it.url.isNullOrBlank() }
                    .forEach { f ->
                        val label = f.qualityLabel ?: f.quality ?: ""
                        val q     = Regex("(\\d{3,4})").find(label)?.groupValues?.get(1)?.toIntOrNull()
                            ?: Qualities.Unknown.value
                        callback(
                            ExtractorLink(
                                "YouTube", "YouTube MP4", absUrl(host, f.url!!),
                                "https://$host/", q, false, playHeaders(host), null, false
                            )
                        )
                        found = true
                    }
            }

            if (found && isLive) break
        }

        // 3) Hicbiri yoksa duz DASH
        if (!found) {
            dashManifest(data)?.let {
                callback(
                    ExtractorLink("YouTube", "YouTube Direkt", it, "", Qualities.Unknown.value, false, mapOf(), null, true)
                )
                found = true
            }
        }

        return found
    }

}

// ---------------------------------------------------------------------------------------------
// 127.0.0.1 ARA SUNUCU
// Oynatici sadece telefondaki bu sunucuya baglanir. Sunucu her istege cerez/baslik ekler,
// 403 alinirsa manifesti yeniden cekip yeni adresle, baglanti koparsa kaldigi bayttan devam eder.
// ---------------------------------------------------------------------------------------------
private object YtProxy {
    private class Track(val key: String, val url: String)

    private class Session(val headers: Map<String, String>, val source: () -> String?) {
        @Volatile var tracks: List<Track> = emptyList()
        var manifest = ""
        var refreshedAt = 0L
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "yt-proxy").apply { isDaemon = true } }
    private var server: ServerSocket? = null

    private val trackRx = Regex(
        """(<Representation\b[^>]*?\bid=["']([^"']+)["'][^>]*>.*?<BaseURL>)(.*?)(</BaseURL>)""",
        RegexOption.DOT_MATCHES_ALL
    )

    @Synchronized
    private fun port(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                try {
                    val client = s.accept()
                    pool.execute { handle(client) }
                } catch (_: Exception) { }
            }
        }
        return s.localPort
    }

    // Ag istekleri ana thread'e denk gelmesin diye havuzda calistirilir
    fun register(headers: Map<String, String>, source: () -> String?): String? = try {
        pool.submit(Callable<String?> {
            val id = UUID.randomUUID().toString().replace("-", "")
            val session = Session(headers, source)
            val p = port()
            if (load(session, id, p)) {
                if (sessions.size > 20) sessions.clear()
                sessions[id] = session
                "http://127.0.0.1:$p/m/$id.mpd"
            } else null
        }).get()
    } catch (_: Exception) { null }

    fun text(url: String, headers: Map<String, String>): String? = try {
        val c = open(url, headers, null)
        if (c.responseCode == 200) c.inputStream.bufferedReader().use { it.readText() } else null
    } catch (_: Exception) { null }

    // Ayni kalite/dil parcasini yeni manifestte bulabilmek icin anahtar
    private fun keyOf(repId: String, url: String) =
        repId + "|" + (Regex("[?&]xtags=([^&]+)").find(url)?.groupValues?.get(1) ?: "")

    private fun load(s: Session, id: String, port: Int): Boolean {
        val manifestUrl = s.source() ?: return false
        val conn = open(manifestUrl, s.headers, null)
        if (conn.responseCode != 200) return false
        val xml = conn.inputStream.bufferedReader().use { it.readText() }
        val tracks = mutableListOf<Track>()
        val out = trackRx.replace(xml) { m ->
            val raw = m.groupValues[3].trim().replace("&amp;", "&")
            val abs = URL(conn.url, raw).toString()
            tracks.add(Track(keyOf(m.groupValues[2], abs), abs))
            m.groupValues[1] + "http://127.0.0.1:$port/v/$id/${tracks.size - 1}" + m.groupValues[4]
        }
        if (tracks.isEmpty()) return false
        // Parca numaralari ilk manifeste gore sabit kalir; tazelemede sadece adresler degisir
        s.tracks = if (s.tracks.isEmpty()) tracks else s.tracks.map { old ->
            tracks.firstOrNull { it.key == old.key } ?: old
        }
        if (s.manifest.isEmpty()) s.manifest = out
        s.refreshedAt = System.currentTimeMillis()
        return true
    }

    private fun refresh(s: Session, id: String) {
        synchronized(s) {
            if (System.currentTimeMillis() - s.refreshedAt < 3000) return
            try { load(s, id, port()) } catch (_: Exception) { }
        }
    }

    // Yonlendirmeler elle takip edilir ki cerez ve basliklar kaybolmasin
    private fun open(url: String, headers: Map<String, String>, range: String?): HttpURLConnection {
        var current = URL(url)
        var hops = 0
        while (true) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15000
            c.readTimeout = 20000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.setRequestProperty("Accept-Encoding", "identity")
            if (range != null) c.setRequestProperty("Range", range)
            val location = c.getHeaderField("Location")
            if (c.responseCode !in 300..399 || location == null || hops++ >= 5) return c
            c.disconnect()
            current = URL(current, location)
        }
    }

    private fun handle(client: Socket) {
        try {
            client.use { sock ->
                val reader = sock.getInputStream().bufferedReader()
                val path = reader.readLine()?.split(" ")?.getOrNull(1) ?: return
                var range: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(":").trim()
                }
                val out = sock.getOutputStream()
                val parts = path.trim('/').split("/")
                val id = parts.getOrNull(1)?.removeSuffix(".mpd") ?: return
                val session = sessions[id] ?: return head(out, "404 Not Found", 0)

                if (parts[0] == "m") {
                    val bytes = session.manifest.toByteArray()
                    head(out, "200 OK", bytes.size.toLong(), "Content-Type: application/dash+xml")
                    out.write(bytes)
                } else {
                    val index = parts.getOrNull(2)?.toIntOrNull() ?: return
                    stream(out, session, id, index, range)
                }
                out.flush()
            }
        } catch (_: Exception) { } // oynatici baglantiyi kapatti (ileri sarma vb.)
    }

    private fun head(out: OutputStream, status: String, length: Long?, vararg extra: String) {
        val sb = StringBuilder("HTTP/1.1 $status\r\nConnection: close\r\nAccept-Ranges: bytes\r\n")
        if (length != null) sb.append("Content-Length: $length\r\n")
        extra.forEach { sb.append(it).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray())
    }

    private fun stream(out: OutputStream, s: Session, id: String, index: Int, range: String?) {
        val m = range?.let { Regex("""bytes=(\d+)-(\d*)""").find(it) }
        val start = m?.groupValues?.get(1)?.toLong() ?: 0L
        val end = m?.groupValues?.get(2)?.toLongOrNull()
        var sent = 0L
        var expected: Long? = null
        var headSent = false
        var failures = 0
        var lastCode = 502
        val buffer = ByteArray(64 * 1024)

        while (failures < 5) {
            var conn: HttpURLConnection? = null
            var clientError = false
            try {
                val track = s.tracks.getOrNull(index) ?: break
                val from = start + sent
                val wanted = if (from > 0 || end != null) "bytes=$from-${end ?: ""}" else null
                conn = open(track.url, s.headers, wanted)
                lastCode = conn.responseCode
                if (lastCode == 206 || (lastCode == 200 && from == 0L)) {
                    if (!headSent) {
                        expected = conn.getHeaderField("Content-Length")?.toLongOrNull()
                        val contentRange = conn.getHeaderField("Content-Range")
                        val extra = mutableListOf("Content-Type: ${conn.contentType ?: "application/octet-stream"}")
                        if (contentRange != null) extra.add("Content-Range: $contentRange")
                        clientError = true
                        head(out, if (lastCode == 206) "206 Partial Content" else "200 OK", expected, *extra.toTypedArray())
                        clientError = false
                        headSent = true
                    }
                    val input = conn.inputStream
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        clientError = true
                        out.write(buffer, 0, n)
                        clientError = false
                        sent += n
                        failures = 0
                    }
                    val total = expected
                    if (total == null || sent >= total) return
                    failures++ // yarida kesildi: kaldigi yerden tekrar iste
                } else {
                    failures++
                    refresh(s, id) // 403 vb.: yeni adres al
                    Thread.sleep(500L * failures)
                }
            } catch (e: Exception) {
                if (clientError) return
                failures++
                Thread.sleep(500L * failures)
            } finally {
                conn?.disconnect()
            }
        }
        if (!headSent) head(out, "$lastCode Error", 0)
    }
}
