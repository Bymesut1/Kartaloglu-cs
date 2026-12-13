package com.kartaloglu

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

// vidmixi / dosyaload aynı "BEpeak" oynatıcı sistemi (JW Player). Yapılandırma AES ile
// şifreli olduğu için sayfa WebView'de açılır, oynatıcı otomatik başlatılır ve
// /list/... (master m3u8) isteği yakalanır.
open class BePeakExtractor : ExtractorApi() {
    override var name = "BePeak"
    override var mainUrl = "https://vidmixi.com"
    override val requiresReferer = true

    // Oynatıcı kendiliğinden başlamadığı için play'i tekrar tekrar tetikler
    private val autoPlayScript = """
        (function() {
            var n = 0;
            var t = setInterval(function() {
                n++;
                try {
                    if (window.jwplayer) {
                        var p = jwplayer();
                        if (p && p.play) {
                            try { p.setMute(true); } catch (e) {}
                            p.play(true);
                        }
                    }
                } catch (e) {}
                try {
                    var sels = ['.jw-icon-display', '.jw-display-icon-container', '.jw-video', '#player', 'video'];
                    for (var i = 0; i < sels.length; i++) {
                        var el = document.querySelector(sels[i]);
                        if (el) {
                            el.click();
                            el.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true}));
                        }
                    }
                } catch (e) {}
                try {
                    var v = document.querySelector('video');
                    if (v) { v.muted = true; v.play(); }
                } catch (e) {}
                if (n > 35) clearInterval(t);
            }, 1000);
        })();
    """.trimIndent()

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val resolver = WebViewResolver(
            interceptUrl = Regex("""/list/[A-Za-z0-9+/=_\-]{20,}"""),
            additionalUrls = listOf(Regex("""\.vtt""")),
            useOkhttp = false,
            script = autoPlayScript,
            scriptCallback = { },
            timeout = 40_000L
        )
        val (req, extra) = resolver.resolveUsingWebView(url, referer ?: "${DomainAyar.url("FilmIzleyim", "https://filmizleyim.com")}/")
        val m3u8 = req?.url?.toString() ?: return

        extra.map { it.url.toString() }
            .filter { it.contains(".vtt") }
            .distinct()
            .forEach { sub ->
                val label = when {
                    sub.contains("_tur", true) -> "Türkçe"
                    sub.contains("_eng", true) -> "English"
                    else -> "Orijinal"
                }
                subtitleCallback(SubtitleFile(label, sub))
            }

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
