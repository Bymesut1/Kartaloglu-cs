package com.bymesut1

import com.bymesut1.common.DomainAyar
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder

class HDFilmDelisi : MainAPI() {
    override var mainUrl = DomainAyar.url("HDFilmDelisi", "https://hdfilmdelisi1.com")
    override var name = "HDFilmDelisi"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val oynatici = "https://pl.vixolity.com"
    private val tmdb = "https://api.themoviedb.org/3"
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbResim = "https://image.tmdb.org/t/p"

    override val mainPage = mainPageOf(
        "/" to "Yeni Eklenen Filmler",
        "/diziler" to "Diziler",
        "/populer" to "En Çok İzlenen Filmler",
        "/imdb-top-250" to "IMDb Top 250",
        "/tur/aile" to "Aile",
        "/tur/aksiyon" to "Aksiyon",
        "/tur/animasyon" to "Animasyon",
        "/tur/belgeseller" to "Belgesel",
        "/tur/bilim-kurgu" to "Bilim Kurgu",
        "/tur/dram" to "Dram",
        "/tur/fantastik" to "Fantastik",
        "/tur/gerilim" to "Gerilim",
        "/tur/gizem" to "Gizem",
        "/tur/hint" to "Hint",
        "/tur/komedi" to "Komedi",
        "/tur/korku" to "Korku",
        "/tur/macera" to "Macera",
        "/tur/muzikal" to "Müzikal",
        "/tur/psikolojik" to "Psikolojik",
        "/tur/romantik" to "Romantik",
        "/tur/savas" to "Savaş",
        "/tur/suc" to "Suç",
        "/tur/tarih" to "Tarih",
        "/tur/western" to "Western",
        "/tur/yerli" to "Yerli",
        "/tur/cizgi" to "Çizgi",
        "/tur/dram/dizi" to "Dram Dizileri",
        "/tur/bilim-kurgu/dizi" to "Bilim Kurgu Dizileri",
        "/tur/aksiyon/dizi" to "Aksiyon Dizileri",
        "/tur/gizem/dizi" to "Gizem Dizileri",
        "/tur/suc/dizi" to "Suç Dizileri",
        "/tur/komedi/dizi" to "Komedi Dizileri",
        "/tur/cizgi/dizi" to "Çizgi Diziler",
        "/tur/animasyon/dizi" to "Animasyon Dizileri",
        "/tur/savas/dizi" to "Savaş Dizileri",
        "/tur/western/dizi" to "Western Dizileri",
        "/tur/yerli/dizi" to "Yerli Diziler"
    )

    // ---------- Listeler ----------

    private fun yol(url: String) = url.replace(Regex("^https?://[^/]+"), "")

    // Alan adı değişse de eski kayıtlar çalışsın
    private fun guncel(url: String) = mainUrl.trimEnd('/') + yol(url)

    private fun resim(url: String?): String? = url?.takeIf { it.isNotBlank() }?.let { fixUrl(it) }

    private fun Element.kart(): SearchResponse? {
        val path = yol(attr("href"))
        if (!Regex("^/(film|dizi)/[^/?#]+$").matches(path)) return null
        val img = selectFirst("img")
        val baslik = attr("title").ifBlank { img?.attr("alt").orEmpty() }
            .removeSuffix(" izle").removeSuffix(" afişi").trim()
        if (baslik.isBlank()) return null
        val poster = resim(img?.attr("src")?.ifBlank { img.attr("data-src") })
        val puan = Regex("★\\s*([\\d.]+)").find(text())?.groupValues?.get(1)
        val yil = Regex("•\\s*((?:19|20)\\d{2})").find(text())?.groupValues?.get(1)?.toIntOrNull()

        return if (path.startsWith("/dizi/")) {
            newTvSeriesSearchResponse(baslik, mainUrl + path, TvType.TvSeries) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
        } else {
            newMovieSearchResponse(baslik, mainUrl + path, TvType.Movie) {
                posterUrl = poster
                year = yil
                score = Score.from10(puan)
            }
        }
    }

    // Verilen başlığın bulunduğu bölümdeki kartlar; başlık yoksa tüm sayfa
    private fun Document.kartlar(baslik: String?): List<SearchResponse> {
        var alan: Element? = baslik?.let { b ->
            select("h2").firstOrNull { it.text().startsWith(b) }
        }
        while (alan != null && alan.select("a[href*=/film/], a[href*=/dizi/]").isEmpty()) {
            alan = alan.parent()
        }
        return (alan ?: this).select("a[href]").mapNotNull { it.kart() }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val tekSayfa = request.data == "/" || request.data == "/diziler"
        if (tekSayfa && page > 1) {
            return newHomePageResponse(request.name, emptyList<SearchResponse>(), false)
        }

        val adres = if (page == 1) mainUrl + request.data else "$mainUrl${request.data}/sayfa/$page"
        val doc = app.get(adres).document
        val baslik = when {
            request.data == "/" -> "Yeni Eklenen Filmler"
            request.data == "/diziler" || request.data.startsWith("/tur/") -> "Tüm"
            else -> null
        }
        val sonraki = !tekSayfa && doc.select("a[href$=${request.data}/sayfa/${page + 1}]").isNotEmpty()

        return newHomePageResponse(request.name, doc.kartlar(baslik), sonraki)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val jeton = app.get("$mainUrl/api/arama/jeton", referer = "$mainUrl/")
            .parsedSafe<Jeton>()
        val basliklar = if (jeton?.j != null) {
            mapOf("X-Hdfd-J" to jeton.j, "X-Hdfd-S" to jeton.s.toString())
        } else emptyMap()

        val sonuc = app.get(
            "$mainUrl/api/search?q=${URLEncoder.encode(query, "UTF-8")}",
            headers = basliklar,
            referer = "$mainUrl/"
        ).parsedSafe<AramaYaniti>() ?: return emptyList()

        val filmler = sonuc.filmler.orEmpty().map { f ->
            newMovieSearchResponse(f.baslik, "$mainUrl/film/${f.slug}", TvType.Movie) {
                posterUrl = resim(f.afis)
                year = f.yayinYili
                score = Score.from10(f.imdbPuani)
            }
        }
        val diziler = sonuc.diziler.orEmpty().map { d ->
            newTvSeriesSearchResponse(d.baslik, "$mainUrl/dizi/${d.slug}", TvType.TvSeries) {
                posterUrl = resim(d.afis)
                year = d.yayinYili
                score = Score.from10(d.imdbPuani)
            }
        }
        return filmler + diziler
    }

    // ---------- Detay ----------

    override suspend fun load(url: String): LoadResponse? {
        val adres = guncel(url)
        return if (yol(adres).startsWith("/dizi/")) diziYukle(adres) else filmYukle(adres)
    }

    private suspend fun filmYukle(url: String): LoadResponse? {
        val slug = yol(url).removePrefix("/film/").substringBefore("/")
        val veri = LinkVerisi(url).toJson()
        val f = app.get("$mainUrl/api/film/$slug", referer = url).parsedSafe<Film>()

        if (f?.baslik == null) {
            val doc = app.get(url).document
            val baslik = doc.selectFirst("h1")?.text() ?: return null
            return newMovieLoadResponse(baslik, url, TvType.Movie, veri) {
                posterUrl = doc.selectFirst("meta[property=og:image]")?.attr("content")
                plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
                    ?.replace(Regex("<[^>]+>"), "")
            }
        }

        return newMovieLoadResponse(f.baslik, url, TvType.Movie, veri) {
            posterUrl = resim(f.afis)
            backgroundPosterUrl = resim(f.arkaplan?.buyuk)
            year = f.yayinYili
            duration = f.sure
            score = Score.from10(f.imdbPuani)
            plot = f.aciklama?.replace(Regex("<[^>]+>"), "")
            tags = f.kategoriler?.mapNotNull { it.ad }
            actors = f.oyuncular?.map { o ->
                ActorData(Actor(o.ad, resim(o.foto)), roleString = o.karakter)
            }
            recommendations = f.benzer?.map { b ->
                newMovieSearchResponse(b.baslik, "$mainUrl/film/${b.slug}", TvType.Movie) {
                    posterUrl = resim(b.afis)
                }
            }
            f.trailerYoutubeId?.let { addTrailer("https://www.youtube.com/watch?v=$it") }
        }
    }

    private suspend fun diziYukle(url: String): LoadResponse? {
        val cevap = app.get(url)
        val doc = cevap.document
        val html = cevap.text
        val baslik = doc.selectFirst("h1")?.text()?.trim() ?: return null
        val slug = yol(url).removePrefix("/dizi/").substringBefore("/")

        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val siteOzet = doc.selectFirst("meta[property=og:description]")?.attr("content")
            ?.replace(Regex("<[^>]+>"), "")
        val yil = Regex("\\((\\d{4})").find(doc.title())?.groupValues?.get(1)?.toIntOrNull()
        val orijinal = Regex("""alternateName\\*"\s*:\s*\\*"([^"\\]+)""")
            .find(html)?.groupValues?.get(1)
        var imdb = Regex("""imdb\.com/title/(tt\d+)""").find(html)?.groupValues?.get(1)

        // Yalnızca sitede bulunan sezon ve bölümler
        val bolumRegex = Regex("^/dizi/${Regex.escape(slug)}/sezon-(\\d+)/bolum-(\\d+)$")
        val siteBolumleri = doc.select("a[href]").mapNotNull { a ->
            val m = bolumRegex.find(yol(a.attr("href"))) ?: return@mapNotNull null
            Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), a)
        }
            // "İzlemeye başla" düğmesi yerine görselli bölüm kartı seçilsin
            .sortedByDescending { it.third.selectFirst("img") != null }
            .distinctBy { it.first to it.second }
            .sortedWith(compareBy({ it.first }, { it.second }))

        val tmdbId = tmdbBul(imdb, orijinal, baslik, yil)
        val detay = tmdbId?.let {
            app.get("$tmdb/tv/$it?api_key=$tmdbKey&language=tr-TR&append_to_response=credits,external_ids")
                .parsedSafe<TmdbDizi>()
        }
        if (imdb == null) imdb = detay?.externalIds?.imdbId

        val sezonlar = if (tmdbId == null) emptyMap() else {
            siteBolumleri.map { it.first }.distinct().amap { no ->
                no to app.get("$tmdb/tv/$tmdbId/season/$no?api_key=$tmdbKey&language=tr-TR")
                    .parsedSafe<TmdbSezon>()?.episodes.orEmpty().associateBy { it.episodeNumber }
            }.toMap()
        }

        val bolumler = siteBolumleri.map { (s, b, a) ->
            val t = sezonlar[s]?.get(b)
            val bolumUrl = "$mainUrl/dizi/$slug/sezon-$s/bolum-$b"
            newEpisode(LinkVerisi(bolumUrl, imdb, s, b).toJson()) {
                season = s
                episode = b
                name = t?.name?.takeIf { it.isNotBlank() }
                    ?: a.selectFirst("h3, h4")?.text() ?: "$b. Bölüm"
                posterUrl = t?.stillPath?.let { "$tmdbResim/w500$it" }
                    ?: resim(a.selectFirst("img")?.attr("src"))
                description = t?.overview?.takeIf { it.isNotBlank() }
                    ?: a.selectFirst("p")?.text()
                score = Score.from10(t?.voteAverage?.takeIf { it > 0 })
                runTime = t?.runtime
                addDate(t?.airDate)
            }
        }

        // TMDB bulunamazsa sitedeki oyuncular kullanılır
        val oyuncular = detay?.credits?.cast?.take(25)?.map { o ->
            ActorData(
                Actor(o.name, o.profilePath?.let { "$tmdbResim/w185$it" }),
                roleString = o.character
            )
        }?.takeIf { it.isNotEmpty() }
            ?: doc.select("a[href*=/oyuncu-yonetmen/]:has(img)").mapNotNull { a ->
                val ad = a.selectFirst("b, strong")?.text() ?: return@mapNotNull null
                ActorData(
                    Actor(ad, resim(a.selectFirst("img")?.attr("src"))),
                    roleString = a.text().removePrefix(ad).trim()
                )
            }

        return newTvSeriesLoadResponse(
            detay?.name ?: baslik, url, TvType.TvSeries, bolumler
        ) {
            posterUrl = detay?.posterPath?.let { "$tmdbResim/w500$it" } ?: sitePoster
            backgroundPosterUrl = detay?.backdropPath?.let { "$tmdbResim/w1280$it" }
            year = detay?.firstAirDate?.take(4)?.toIntOrNull() ?: yil
            plot = detay?.overview?.takeIf { it.isNotBlank() } ?: siteOzet
            score = Score.from10(detay?.voteAverage?.takeIf { it > 0 })
            tags = detay?.genres?.mapNotNull { it.name }
            actors = oyuncular
        }
    }

    private fun sade(s: String?) = s.orEmpty().lowercase().filter { it.isLetterOrDigit() }

    private suspend fun tmdbBul(imdb: String?, orijinal: String?, baslik: String, yil: Int?): Int? {
        if (imdb != null) {
            app.get("$tmdb/find/$imdb?api_key=$tmdbKey&external_source=imdb_id")
                .parsedSafe<TmdbBulunan>()?.tvResults?.firstOrNull()?.let { return it.id }
        }
        for (ad in listOfNotNull(orijinal, baslik).distinct()) {
            val liste = app.get(
                "$tmdb/search/tv?api_key=$tmdbKey&language=tr-TR&query=${URLEncoder.encode(ad, "UTF-8")}"
            ).parsedSafe<TmdbArama>()?.results.orEmpty()

            val adaylar = liste.filter {
                sade(it.name) == sade(ad) || sade(it.originalName) == sade(ad)
            }.ifEmpty { liste }

            val secilen = adaylar.firstOrNull { it.firstAirDate?.take(4)?.toIntOrNull() == yil }
                ?: adaylar.firstOrNull()
            if (secilen != null) return secilen.id
        }
        return null
    }

    // ---------- Oynatma ----------

    // Sitedeki yöntem: kimlik üç kez base64 yapılır, sondaki "=" atılır
    private fun oynaticiAdresi(kimlik: String): String {
        var s = kimlik
        repeat(3) { s = base64Encode(s.toByteArray()) }
        return "$oynatici/${s.replace("=", "")}"
    }

    // Oynatıcı sayfası: hex -> ters çevir -> base64 -> anahtar çıkar -> base64 -> JS
    private fun kaynakCoz(html: String): String? {
        val kalip = Regex("""\}\)\('([0-9a-fA-F]{200,})',\s*(\d+)\)""")
        for (m in kalip.findAll(html)) {
            val (hex, anahtar) = m.destructured
            val ters = hex.chunked(2).map { it.toInt(16).toChar() }.joinToString("").reversed()
            val ara = base64DecodeArray(ters)
                .map { ((it.toInt() and 0xFF) - anahtar.toInt()).toChar() }
                .joinToString("")
            val js = String(base64DecodeArray(ara), Charsets.UTF_8)
            Regex(""""kaynak"\s*:\s*"([^"]+)"""").find(js)?.let {
                return it.groupValues[1].replace("\\/", "/")
            }
        }
        return null
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val veri = tryParseJson<LinkVerisi>(data) ?: LinkVerisi(data)
        val sayfaUrl = guncel(veri.url)
        val html = app.get(sayfaUrl, referer = "$mainUrl/").text

        val sayfadaki = Regex("""embedUrl\\*"\s*:\s*\\*"(https?://[^"\\]+)""")
            .findAll(html).map { it.groupValues[1] }
            .firstOrNull { !it.contains("youtu") }
            ?: Regex("""https?://pl\.vixolity\.com/[A-Za-z0-9+/]{16,}={0,2}""").find(html)?.value

        // Sayfada adres yoksa IMDb kimliğinden üret
        val imdb = veri.imdb
            ?: Regex("""imdb\.com/title/(tt\d+)""").find(html)?.groupValues?.get(1)
        val uretilen = imdb?.let {
            if (veri.sezon != null && veri.bolum != null) {
                oynaticiAdresi("$it/s${veri.sezon}/e${veri.bolum.toString().padStart(2, '0')}")
            } else if (!yol(sayfaUrl).startsWith("/dizi/")) {
                oynaticiAdresi(it)
            } else null
        }

        for (adres in listOfNotNull(sayfadaki, uretilen).distinct()) {
            val kaynak = kaynakCoz(app.get(adres, referer = "$mainUrl/").text) ?: continue
            val kok = Regex("^https?://[^/]+").find(adres)?.value ?: oynatici
            callback(
                newExtractorLink(name, name, kaynak, ExtractorLinkType.M3U8) {
                    referer = "$kok/"
                    headers = mapOf("Origin" to kok)
                    quality = Qualities.Unknown.value
                }
            )
            return true
        }
        return false
    }

    // ---------- Veri sınıfları ----------

    data class LinkVerisi(
        @JsonProperty("url") val url: String,
        @JsonProperty("imdb") val imdb: String? = null,
        @JsonProperty("sezon") val sezon: Int? = null,
        @JsonProperty("bolum") val bolum: Int? = null
    )

    data class Jeton(
        @JsonProperty("j") val j: String? = null,
        @JsonProperty("s") val s: Long? = null
    )

    data class AramaYaniti(
        @JsonProperty("filmler") val filmler: List<Oge>? = null,
        @JsonProperty("diziler") val diziler: List<Oge>? = null
    )

    data class Oge(
        @JsonProperty("slug") val slug: String,
        @JsonProperty("baslik") val baslik: String,
        @JsonProperty("afis") val afis: String? = null,
        @JsonProperty("yayinYili") val yayinYili: Int? = null,
        @JsonProperty("imdbPuani") val imdbPuani: Double? = null
    )

    data class Film(
        @JsonProperty("baslik") val baslik: String? = null,
        @JsonProperty("yayinYili") val yayinYili: Int? = null,
        @JsonProperty("sure") val sure: Int? = null,
        @JsonProperty("imdbPuani") val imdbPuani: Double? = null,
        @JsonProperty("afis") val afis: String? = null,
        @JsonProperty("arkaplan") val arkaplan: Arkaplan? = null,
        @JsonProperty("aciklama") val aciklama: String? = null,
        @JsonProperty("trailerYoutubeId") val trailerYoutubeId: String? = null,
        @JsonProperty("kategoriler") val kategoriler: List<Kategori>? = null,
        @JsonProperty("oyuncular") val oyuncular: List<Oyuncu>? = null,
        @JsonProperty("benzer") val benzer: List<Oge>? = null
    )

    data class Arkaplan(@JsonProperty("buyuk") val buyuk: String? = null)
    data class Kategori(@JsonProperty("ad") val ad: String? = null)
    data class Oyuncu(
        @JsonProperty("ad") val ad: String,
        @JsonProperty("foto") val foto: String? = null,
        @JsonProperty("karakter") val karakter: String? = null
    )

    data class TmdbBulunan(@JsonProperty("tv_results") val tvResults: List<TmdbSonuc>? = null)
    data class TmdbArama(@JsonProperty("results") val results: List<TmdbSonuc>? = null)
    data class TmdbSonuc(
        @JsonProperty("id") val id: Int,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("original_name") val originalName: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null
    )

    data class TmdbDizi(
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("poster_path") val posterPath: String? = null,
        @JsonProperty("backdrop_path") val backdropPath: String? = null,
        @JsonProperty("first_air_date") val firstAirDate: String? = null,
        @JsonProperty("vote_average") val voteAverage: Double? = null,
        @JsonProperty("genres") val genres: List<TmdbTur>? = null,
        @JsonProperty("credits") val credits: TmdbKadro? = null,
        @JsonProperty("external_ids") val externalIds: TmdbKimlik? = null
    )

    data class TmdbTur(@JsonProperty("name") val name: String? = null)
    data class TmdbKimlik(@JsonProperty("imdb_id") val imdbId: String? = null)
    data class TmdbKadro(@JsonProperty("cast") val cast: List<TmdbOyuncu>? = null)
    data class TmdbOyuncu(
        @JsonProperty("name") val name: String,
        @JsonProperty("character") val character: String? = null,
        @JsonProperty("profile_path") val profilePath: String? = null
    )

    data class TmdbSezon(@JsonProperty("episodes") val episodes: List<TmdbBolum>? = null)
    data class TmdbBolum(
        @JsonProperty("episode_number") val episodeNumber: Int,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("overview") val overview: String? = null,
        @JsonProperty("still_path") val stillPath: String? = null,
        @JsonProperty("vote_average") val voteAverage: Double? = null,
        @JsonProperty("runtime") val runtime: Int? = null,
        @JsonProperty("air_date") val airDate: String? = null
    )
}
