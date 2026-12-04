package com.kartaloglu

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

// vidmixi / dosyaload aynı "BEpeak" oynatıcı sistemi. Yapılandırma AES ile
// şifreli olduğu için sayfa WebView'de açılıp /list/... (m3u8) isteği yakalanır.
open class BePeakExtractor : ExtractorApi() {
    override var name = "BePeak"
    override var mainUrl = "https://vidmixi.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val resolver = WebViewResolver(
            interceptUrl = Regex("""/list/[A-Za-z0-9+/=_\-]{20,}"""),
            additionalUrls = listOf(Regex("""\.vtt""")),
            timeout = 30_000L
        )
        val (req, extra) = resolver.resolveUsingWebView(url, referer ?: "https://filmizleyim.com/")
        val m3u8 = req?.url?.toString() ?: return

        extra.map { it.url.toString() }
            .filter { it.contains(".vtt") }
            .distinct()
            .forEach { subtitleCallback(SubtitleFile("Türkçe", it)) }

        callback(
            newExtractorLink(name, name, m3u8, ExtractorLinkType.M3U8) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("Referer" to "$mainUrl/", "Origin" to mainUrl)
            }
        )
    }
}

class Vidmixi : BePeakExtractor() {
    override var name = "Vidmixi"
    override var mainUrl = "https://vidmixi.com"
}

class Dosyaload : BePeakExtractor() {
    override var name = "Dosyaload"
    override var mainUrl = "https://dosyaload.com"
}
