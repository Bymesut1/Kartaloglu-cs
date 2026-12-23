package com.bymesut1

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** NewPipeExtractor'ın ağ isteklerini yapan basit indirici (ek kütüphane gerektirmez). */
class YtDownloader : Downloader() {
    override fun execute(request: Request): Response {
        val conn = URL(request.url()).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.requestMethod = request.httpMethod()
            conn.setRequestProperty("User-Agent", WEB_UA)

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
            if (code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            }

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

    companion object {
        const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
    }
}

class YouTubeOriginal : MainAPI() {
    override var mainUrl = "https://www.youtube.com"
    override var name = "YouTube Original"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Others, TvType.Live)

    companion object {
        @Volatile
        private var initialized = false

        private const val IOS_UA =
            "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        private const val ANDROID_UA =
            "com.google.android.youtube/20.10.38 (Linux; U; Android 11) gzip"

        private const val VR_VERSION = "1.62.27"
        private const val VR_UA =
            "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

        fun ensureInit() {
            if (!initialized) {
                synchronized(this) {
                    if (!initialized) {
                        NewPipe.init(YtDownloader(), Localization("tr", "TR"), ContentCountry("TR"))
                        initialized = true
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- yardımcılar

    private fun videoId(url: String): String? =
        Regex("""(?:v=|youtu\.be/|shorts/|live/)([\w-]{11})""").find(url)?.groupValues?.get(1)

    private fun thumb(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

    private fun heightOf(res: String?): Int =
        Regex("""(\d{3,4})p""").find(res ?: "")?.groupValues?.get(1)?.toIntOrNull() ?: 0

    private fun streamHeaders(url: String): Map<String, String> {
        val ua = when {
            url.contains("c=ANDROID_VR") -> VR_UA
            url.contains("c=IOS") -> IOS_UA
            url.contains("c=ANDROID") -> ANDROID_UA
            else -> YtDownloader.WEB_UA
        }
        return mapOf("User-Agent" to ua)
    }

    private fun toSearch(item: StreamInfoItem): SearchResponse? {
        val id = videoId(item.url) ?: return null
        val live = item.streamType == StreamType.LIVE_STREAM ||
                item.streamType == StreamType.AUDIO_LIVE_STREAM
        val title = if (live) "🔴 ${item.name}" else item.name
        return newMovieSearchResponse(
            title,
            "https://www.youtube.com/watch?v=$id",
            if (live) TvType.Live else TvType.Others
        ) {
            this.posterUrl = thumb(id)
        }
    }

    private fun searchStreams(query: String): List<SearchResponse> {
        val extractor = ServiceList.YouTube.getSearchExtractor(query)
        extractor.fetchPage()
        return extractor.initialPage.items
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { toSearch(it) }
    }

    // ---------------------------------------------------------------- ana sayfa

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        ensureInit()
        val lists = ArrayList<HomePageList>()

        // NewPipe'taki "Canlı", "Trend" vb. sekmeler (kiosk'lar)
        val kioskList = ServiceList.YouTube.kioskList
        for (id in kioskList.availableKiosks.take(6)) {
            try {
                val extractor = kioskList.getExtractorById(id, null)
                extractor.fetchPage()
                val items = extractor.initialPage.items
                    .filterIsInstance<StreamInfoItem>()
                    .mapNotNull { toSearch(it) }
                if (items.isNotEmpty()) {
                    lists.add(HomePageList(extractor.name ?: id, items, true))
                }
            } catch (e: Exception) {
                logError(e)
            }
        }

        // Kiosk'lar boş dönerse arama ile doldur
        if (lists.isEmpty()) {
            for (q in listOf("canlı yayın", "haber", "müzik")) {
                try {
                    val items = searchStreams(q)
                    if (items.isNotEmpty()) lists.add(HomePageList(q, items, true))
                } catch (e: Exception) {
                    logError(e)
                }
            }
        }

        return newHomePageResponse(lists, false)
    }

    // ---------------------------------------------------------------- arama

    override suspend fun search(query: String): List<SearchResponse>? {
        ensureInit()
        return searchStreams(query)
    }

    // ---------------------------------------------------------------- içerik sayfası

    override suspend fun load(url: String): LoadResponse? {
        ensureInit()
        // YouTube "bot" engeli verirse sayfa (ve ana sayfadaki arama üst alanı) yine açılsın
        val info = try {
            StreamInfo.getInfo(url)
        } catch (e: Exception) {
            logError(e)
            return basicLoad(url)
        }
        val id = info.id
        val live = info.streamType == StreamType.LIVE_STREAM ||
                info.streamType == StreamType.AUDIO_LIVE_STREAM
        val watchUrl = "https://www.youtube.com/watch?v=$id"
        val title = (if (live) "🔴 " else "") + info.name

        return newMovieLoadResponse(
            title,
            watchUrl,
            if (live) TvType.Live else TvType.Others,
            watchUrl
        ) {
            this.posterUrl = thumb(id)
            this.plot = buildString {
                val uploader = info.uploaderName
                if (!uploader.isNullOrBlank()) appendLine("📺 $uploader\n")
                append(info.description?.content ?: "")
            }
            this.duration = if (info.duration > 0) (info.duration / 60).toInt() else null
        }
    }

    /** NewPipe bilgi alamazsa YouTube oEmbed ile temel bilgiler. */
    private suspend fun basicLoad(url: String): LoadResponse? {
        val id = videoId(url) ?: return null
        val watchUrl = "https://www.youtube.com/watch?v=$id"
        val meta = try {
            val api = "https://www.youtube.com/oembed?format=json&url=" +
                    URLEncoder.encode(watchUrl, "UTF-8")
            JSONObject(YtDownloader().execute(Request.newBuilder().get(api).build()).responseBody())
        } catch (e: Exception) {
            logError(e)
            null
        }
        val title = meta?.optString("title").orEmpty().ifBlank { "YouTube Video" }
        val uploader = meta?.optString("author_name").orEmpty()

        return newMovieLoadResponse(title, watchUrl, TvType.Others, watchUrl) {
            this.posterUrl = thumb(id)
            this.plot = if (uploader.isBlank()) "" else "📺 $uploader"
        }
    }

    // ---------------------------------------------------------------- video bağlantıları

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        ensureInit()
        // İki kez dene (engel bazen geçici), olmazsa yedek istemciye geç
        var result: StreamInfo? = null
        for (attempt in 1..2) {
            try {
                result = StreamInfo.getInfo(data)
                break
            } catch (e: Exception) {
                logError(e)
            }
        }
        val info = result ?: return loadFallback(data, callback)
        val live = info.streamType == StreamType.LIVE_STREAM ||
                info.streamType == StreamType.AUDIO_LIVE_STREAM
        var found = false

        // 1) HLS (canlı yayınlar + tüm kaliteler, ses dahil)
        val hls = info.hlsUrl
        if (!hls.isNullOrBlank()) {
            callback(
                newExtractorLink(this.name, "${this.name} HLS", hls, ExtractorLinkType.M3U8) {
                    this.quality = Qualities.Unknown.value
                    this.headers = if (live) mapOf("User-Agent" to YtDownloader.WEB_UA)
                    else mapOf("User-Agent" to IOS_UA)
                }
            )
            found = true
        }

        // 2) Ses+görüntü birleşik düz (progressive) akışlar
        info.videoStreams
            .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedByDescending { heightOf(it.resolution) }
            .forEach { s ->
                val link = s.content
                if (!link.isNullOrBlank()) {
                    val h = heightOf(s.resolution)
                    callback(
                        newExtractorLink(
                            this.name,
                            "${this.name} ${s.resolution}",
                            link,
                            ExtractorLinkType.VIDEO
                        ) {
                            this.quality = if (h > 0) h else Qualities.Unknown.value
                            this.headers = streamHeaders(link)
                        }
                    )
                    found = true
                }
            }

        return if (found) true else loadFallback(data, callback)
    }

    /** YouTube'dan anonim ziyaretçi kimliği alır (yoksa engel daha sık gelebiliyor). */
    private fun visitorData(client: JSONObject): String? = try {
        val body = JSONObject().put("context", JSONObject().put("client", client)).toString()
        val request = Request.newBuilder()
            .post(
                "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false",
                body.toByteArray(Charsets.UTF_8)
            )
            .headers(
                mapOf(
                    "Content-Type" to listOf("application/json"),
                    "User-Agent" to listOf(VR_UA)
                )
            )
            .build()
        JSONObject(YtDownloader().execute(request).responseBody())
            .optJSONObject("responseContext")
            ?.optString("visitorData")
            ?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        logError(e)
        null
    }

    /** Yedek: YouTube'un VR istemcisiyle doğrudan bağlantı al. */
    private suspend fun loadFallback(data: String, callback: (ExtractorLink) -> Unit): Boolean {
        val id = videoId(data) ?: return false
        val streaming = try {
            val client = JSONObject()
                .put("clientName", "ANDROID_VR")
                .put("clientVersion", VR_VERSION)
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32)
                .put("osName", "Android")
                .put("osVersion", "12L")
                .put("hl", "tr")
                .put("gl", "TR")
            visitorData(client)?.let { client.put("visitorData", it) }
            val body = JSONObject()
                .put("context", JSONObject().put("client", client))
                .put("videoId", id)
                .put("contentCheckOk", true)
                .put("racyCheckOk", true)
            val request = Request.newBuilder()
                .post(
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                    body.toString().toByteArray(Charsets.UTF_8)
                )
                .headers(
                    mapOf(
                        "Content-Type" to listOf("application/json"),
                        "User-Agent" to listOf(VR_UA),
                        "X-Youtube-Client-Name" to listOf("28"),
                        "X-Youtube-Client-Version" to listOf(VR_VERSION)
                    )
                )
                .build()
            // İndirici varsayılan User-Agent'i, istekteki başlıkla değiştirir
            val json = JSONObject(YtDownloader().execute(request).responseBody())
            val status = json.optJSONObject("playabilityStatus")
            android.util.Log.d(
                "YTOriginal",
                "Yedek: ${status?.optString("status")} - ${status?.optString("reason")}, " +
                        "streamingData=${json.has("streamingData")}"
            )
            json.optJSONObject("streamingData")
        } catch (e: Exception) {
            logError(e)
            null
        } ?: return false

        var found = false
        val hls = streaming.optString("hlsManifestUrl")
        if (hls.isNotBlank()) {
            callback(
                newExtractorLink(this.name, "${this.name} Yedek HLS", hls, ExtractorLinkType.M3U8) {
                    this.quality = Qualities.Unknown.value
                    this.headers = mapOf("User-Agent" to VR_UA)
                }
            )
            found = true
        }

        val formats = streaming.optJSONArray("formats")
        for (i in 0 until (formats?.length() ?: 0)) {
            val f = formats?.optJSONObject(i) ?: continue
            val link = f.optString("url")
            if (link.isBlank()) continue
            val h = f.optInt("height")
            callback(
                newExtractorLink(this.name, "${this.name} Yedek ${h}p", link, ExtractorLinkType.VIDEO) {
                    this.quality = if (h > 0) h else Qualities.Unknown.value
                    this.headers = mapOf("User-Agent" to VR_UA)
                }
            )
            found = true
        }
        return found
    }
}
