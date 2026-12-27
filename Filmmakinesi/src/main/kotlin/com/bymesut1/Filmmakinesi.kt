package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.NiceResponse
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap

class Filmmakinesi : MainAPI() {
    override var mainUrl = DomainAyar.url("Filmmakinesi", "https://filmmakinesi.to")
    override var name = "Fimmakinesi"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // Site Cloudflare doğrulaması (403 + küçük HTML) veriyor; WebView ile çözüp çerezi saklar
    @Volatile
    private var cfKiller = CloudflareKiller()
    private val cfLock = Semaphore(1)
    @Volatile
    private var cfWarm = false

    // ---- Kalıcı çerez: eklenti yeniden yüklense / uygulama kapansa da çerez diskte kalır ----
    // Android'de java.io.tmpdir uygulamanın cache klasörüdür; ek izin ya da API gerekmez.
    private val cfFile by lazy {
        java.io.File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp", "filmmakinesi_cf.txt")
    }
    private val cfMaxAgeMs = 12L * 60 * 60 * 1000 // bundan eski kayıt kullanılmaz, yeniden çözülür
    @Volatile
    private var cfSavedSig = ""

    private fun cfRestore() {
        try {
            if (!cfFile.exists()) return
            val lines = cfFile.readLines()
            val ts = lines.firstOrNull()?.trim()?.toLongOrNull() ?: return
            if (System.currentTimeMillis() - ts > cfMaxAgeMs) {
                cfFile.delete()
                return
            }
            var n = 0
            for (ln in lines.drop(1)) {
                val tab = ln.indexOf('\t')
                if (tab <= 0) continue
                val host = ln.substring(0, tab)
                val map = LinkedHashMap<String, String>()
                for (p in ln.substring(tab + 1).split(";")) {
                    val i = p.indexOf('=')
                    if (i > 0) map[p.substring(0, i).trim()] = p.substring(i + 1).trim()
                }
                if (map.isNotEmpty()) {
                    cfKiller.savedCookies[host] = map
                    n++
                }
            }
            if (n > 0) {
                cfWarm = true
                cfSavedSig = lines.drop(1).joinToString("\n")
                log("CF çerez diskten yüklendi host=$n")
            }
        } catch (e: Throwable) {
            log("CF restore hata ${e.message?.take(60)}")
        }
    }

    private fun cfSave() {
        try {
            val entries = cfKiller.savedCookies.entries.toList().filter { it.value.isNotEmpty() }
            if (entries.isEmpty()) return
            val body = entries.joinToString("\n") { en ->
                en.key + "\t" + en.value.entries.joinToString(";") { "${it.key}=${it.value}" }
            }
            if (body == cfSavedSig) return // değişmediyse zaman damgasını yenileme
            cfSavedSig = body
            cfFile.writeText("${System.currentTimeMillis()}\n$body")
            log("CF çerez diske kaydedildi")
        } catch (e: Throwable) {
            log("CF save hata ${e.message?.take(60)}")
        }
    }

    private fun cfClear() {
        try {
            cfSavedSig = ""
            if (cfFile.exists()) cfFile.delete()
        } catch (_: Throwable) {
        }
    }

    init {
        cfRestore()
    }

    // CloudflareKiller çerezi bir kez alınca süresi dolsa bile onu kullanmaya devam eder (yeniden çözmez),
    // bu yüzden bir süre sonra hep 403 gelir. 403 alırsak çözücüyü sıfırlayıp bir kez daha deneriz.
    // İlk çözüm sırasında onlarca istek aynı anda WebView açmasın diye ısınana kadar sıraya alınır.
    private suspend fun cfGet(url: String, headers: Map<String, String>, timeout: Long = 30L): NiceResponse {
        val k = cfKiller
        var r = if (cfWarm) {
            app.get(url, headers = headers, interceptor = k, timeout = timeout)
        } else {
            cfLock.acquire()
            try {
                app.get(url, headers = headers, interceptor = cfKiller, timeout = timeout)
            } finally {
                cfLock.release()
            }
        }
        if (r.code == 403 || r.code == 503) {
            log("CF 403: çözücü sıfırlanıyor ${url.take(70)}")
            cfLock.acquire()
            try {
                if (cfKiller === k) {
                    cfKiller = CloudflareKiller()
                    cfWarm = false
                    cfClear()
                }
                r = app.get(url, headers = headers, interceptor = cfKiller, timeout = timeout)
            } finally {
                cfLock.release()
            }
        }
        if (r.code in 200..299) {
            cfWarm = true
            cfSave()
        }
        return r
    }

    private val androidUA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36"
    private val desktopUA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val pageHeaders
        get() = mapOf(
            "User-Agent" to androidUA,
            "Accept-Language" to "tr-TR,tr;q=0.9",
            "Referer" to "$mainUrl/"
        )

    // ---------------- Site istekleri için ayarlar (HDFilmCehennemi ile aynı) ----------------
    private val IC = RegexOption.IGNORE_CASE
    private val hosts = DomainAyar.host("Filmmakinesi", "https://filmmakinesi.to").let { listOf("https://$it", "https://www.$it") }
    private val uaSiteMobile = "Mozilla/5.0 (Linux; Android 13; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Mobile Safari/537.36"
    private var good: Pair<String, Boolean>? = null   // çalışan adres + UA biçimi

    // ---------------- Kategoriler ----------------

    override val mainPage = mainPageOf(
        "/filmler-1/" to "Son Filmler",
        "/yabanci-dizi-izle-1/" to "Diziler"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // Site HTTP 429 (hız sınırı) veriyor ve Cloudstream tüm satırları aynı anda isteyip toplam 120 sn'de pes ediyor.
        // Bu yüzden burada ASLA uzun beklenmez: taze önbellek -> ağ (yalnızca sınır yoksa) -> bayat önbellek -> boş liste.
        val path = request.data.trimEnd('/') + "/"
        val p = if (page <= 1) path else "${path}sayfa/$page/"
        var html = diskGet(p).orEmpty()
        val fresh = html.isNotBlank()
        if (!fresh && !isRateLimited()) {
            html = try {
                siteGet(p, patient = false)?.text.orEmpty()
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                ""
            }
            if (html.isBlank() && !isRateLimited()) {
                val alt = findCatalogPath(path)
                if (alt != null && alt != path) {
                    log("kategori yolu bulundu: $path -> $alt")
                    val alt2 = alt.trimEnd('/') + "/"
                    val p2 = if (page <= 1) alt2 else "${alt2}sayfa/$page/"
                    html = try {
                        siteGet(p2, patient = false)?.text.orEmpty()
                    } catch (e: java.util.concurrent.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ""
                    }
                }
            }
        }
        var list = try { parseCards(Jsoup.parse(html)) } catch (e: Exception) { emptyList() }
        if (!fresh && list.isNotEmpty()) {
            diskPut(p, html)
        } else if (list.isEmpty()) {
            // Ağ başarısız / hız sınırı: bayat önbellek (24 sa'e kadar) varsa onu göster
            val stale = diskGet(p, catStaleMs).orEmpty()
            if (stale.isNotBlank()) list = try { parseCards(Jsoup.parse(stale)) } catch (e: Exception) { emptyList() }
        }
        log("anasayfa ${request.name} p=$page fresh=$fresh html=${html.length} kart=${list.size} limit=${isRateLimited()}")
        return newHomePageResponse(request.name, list, hasNext = list.isNotEmpty())
    }

    // ---- Katalog sayfaları için kısa süreli disk önbelleği (uygulama yeniden açılınca anında gelsin) ----
    private val catDir by lazy { java.io.File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp") }
    private val catTtlMs = 2L * 60 * 60 * 1000           // taze önbellek (2 saat: uygulamayı tekrar açınca anında gelir)
    private val catStaleMs = 24L * 60 * 60 * 1000   // bayat önbellek (site hız sınırı verirse bunu göster)

    private fun catFile(key: String): java.io.File =
        java.io.File(catDir, "fm_cat_" + key.hashCode().toString().replace('-', 'm') + ".html")

    private fun diskGet(key: String, maxAge: Long = catTtlMs): String? {
        return try {
            val f = catFile(key)
            if (!f.exists()) return null
            val txt = f.readText()
            val nl = txt.indexOf('\n')
            if (nl <= 0) return null
            val ts = txt.substring(0, nl).toLongOrNull() ?: return null
            if (System.currentTimeMillis() - ts > catStaleMs) {
                f.delete()
                return null
            }
            if (System.currentTimeMillis() - ts > maxAge) return null
            txt.substring(nl + 1).takeIf { it.length > 500 }
        } catch (e: Throwable) {
            null
        }
    }

    private fun diskPut(key: String, html: String) {
        try {
            catFile(key).writeText(System.currentTimeMillis().toString() + "\n" + html)
        } catch (e: Throwable) {
        }
    }

    // Ana sayfa HTML'sinden bir kategorinin güncel yolunu bulur (ör. /tur/aksiyon-fm2/film/ -> /tur/aksiyon-fm3/film/):
    // adresteki "-fm.." / "-sayı" sonekli bölümün gövdesi aynı kalır, yalnızca sonek değişir.
    private suspend fun findCatalogPath(path: String): String? {
        val segs = path.trim('/').split('/').filter { it.isNotEmpty() }
        if (segs.isEmpty()) return null
        val sufRe = Regex("-(?:fm\\w*|\\d+)$", IC)
        val idx = segs.indexOfFirst { sufRe.containsMatchIn(it) }
        if (idx < 0) return null // sonek yok -> adres zaten sabit, başka kategoriyle karıştırma
        val stem = segs[idx].replace(sufRe, "")
        if (stem.length < 4) return null
        val home = try {
            siteGet("/", patient = false)?.text.orEmpty()
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            ""
        }
        if (home.isBlank()) return null
        val re = Regex("""href=["'](?:https?://[^/"']+)?(/[^"'#?]*${Regex.escape(stem)}[^"'#?]*)["']""", IC)
        val hits = re.findAll(home).map { it.groupValues[1] }.distinct().toList()
        val sameShape = hits.filter { h ->
            val hs = h.trim('/').split('/')
            hs.size == segs.size && hs.getOrNull(0) == segs[0] && hs.last().replace(sufRe, "") == segs.last().replace(sufRe, "")
        }
        return sameShape.firstOrNull() ?: hits.firstOrNull { it.trim('/').split('/').size == segs.size }
    }

    // ---------------- Arama ----------------

    // Aynı aramayı tekrar yapınca anında gelsin (bellek önbelleği, 10 dk)
    private val searchMem = ConcurrentHashMap<String, Pair<Long, List<SearchResponse>>>()

    override suspend fun search(query: String): List<SearchResponse> {
        val qq = query.trim()
        val key = qq.lowercase(Locale("tr"))
        searchMem[key]?.let { if (System.currentTimeMillis() - it.first < 10 * 60_000L) return it.second }
        val q = URLEncoder.encode(qq, "UTF-8")
        val list = fetchList("/arama/?s=$q", true)
        if (list.isNotEmpty()) searchMem[key] = Pair(System.currentTimeMillis(), list)
        return list
    }

    // Site, gizli (d-none / display:none) SAHTE kartlar ve bölümler koyuyor (ör. "Güneş Evren", "719. Bölüm").
    // Gerçek kullanıcı bunları görmez; biz de görmeyiz.
    private fun hidden(el: org.jsoup.nodes.Element): Boolean {
        var p: org.jsoup.nodes.Element? = el
        while (p != null) {
            if (p.hasClass("d-none")) return true
            val st = p.attr("style").replace(" ", "").lowercase()
            if (st.contains("display:none") || st.contains("visibility:hidden")) return true
            p = p.parent()
        }
        return false
    }

    // Arama listesi: siteGet (düz istek -> Cloudflare görürse WebView) ile alınır
    @Volatile
    private var lastInfo = ""

    private suspend fun fetchList(path: String, isSearch: Boolean = false): List<SearchResponse> {
        if (isSearch) {
            val cached = diskGet("s:$path", 30 * 60_000L)
            if (cached != null) {
                val d = Jsoup.parse(cached)
                val l = searchCards(d)
                if (l.isNotEmpty()) {
                    log("liste önbellek kart=${l.size} ${path.take(80)}")
                    return l
                }
            }
        }
        val r = try {
            siteGet(path, patient = true)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            lastInfo = "hata ${e.message?.take(40)}"
            log("liste hata ${e.message?.take(60)} ${path.take(80)}")
            null
        }
        if (r == null) {
            log("liste alinamadi ${path.take(80)}")
            return emptyList()
        }
        val list = try {
            val d = Jsoup.parse(r.text)
            if (isSearch) searchCards(d) else parseCards(d)
        } catch (e: Exception) { emptyList() }
        if (isSearch && list.isNotEmpty() && r.code in 200..299) diskPut("s:$path", r.text)
        lastInfo = "kod=${r.code} len=${r.text.length}"
        log("liste kod=${r.code} len=${r.text.length} kart=${list.size} ${path.take(80)}")
        return list
    }

    // Arama sonuçları: gizli sahte kartlar atılır; gerçek sonuçlar "kl" sınıflı kartlardır, varsa yalnızca onlar alınır
    private fun searchCards(doc: Document): List<SearchResponse> {
        var list = parseCards(doc)
        val real = doc.select("div.item-relative.kl > a.item")
            .filter { !hidden(it) }
            .map { fixUrl(it.attr("href")) }
            .toSet()
        if (real.isNotEmpty()) {
            val f = list.filter { it.url in real }
            if (f.isNotEmpty()) list = f
        }
        return list
    }

    private val cardHref = Regex("^(?:https?://[^/]+)?/(film|dizi)/[^/]+/?$")

    private fun parseCards(doc: Document): List<SearchResponse> {
        val a = parseCardsMain(doc)
        return if (a.isNotEmpty()) a else parseCardsLoose(doc)
    }

    // Site işaretlemesi değişirse: /film/xxx/ veya /dizi/xxx/ adresine giden, görseli olan her bağlantıyı kart say
    private fun parseCardsLoose(doc: Document): List<SearchResponse> {
        val seen = HashSet<String>()
        val out = ArrayList<SearchResponse>()
        for (el in doc.select("a[href]")) {
            val href = el.attr("href")
            val m = cardHref.find(href) ?: continue
            if (hidden(el)) continue
            val box = el.parent()
            val img = el.selectFirst("img") ?: box?.selectFirst("img") ?: continue
            val url = fixUrl(href)
            if (!seen.add(url)) continue

            val sel = ".item-title, .title, h2, h3"
            val raw = listOf(
                el.attr("data-title"),
                el.attr("title"),
                img.attr("alt"),
                el.selectFirst(sel)?.text().orEmpty(),
                box?.selectFirst(sel)?.text().orEmpty(),
                el.text()
            ).firstOrNull { it.isNotBlank() } ?: continue
            val title = cleanTitle(raw).ifBlank { raw.trim() }

            var poster = ""
            for (k in listOf("src", "data-src", "data-original", "data-lazy-src")) {
                val v = img.attr(k)
                if (v.isNotBlank() && !v.startsWith("data:")) { poster = v; break }
            }
            if (poster.isBlank()) poster = img.attr("srcset").trim().substringBefore(" ")
            val posterUrl = fixUrlNull(poster.ifBlank { null })
            val year = Regex("(19|20)\\d{2}").find(el.text())?.value?.toIntOrNull()

            if (m.groupValues[1] == "dizi") {
                out.add(newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = posterUrl
                    this.year = year
                })
            } else {
                out.add(newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = posterUrl
                    this.year = year
                })
            }
        }
        return out
    }

    private fun parseCardsMain(doc: Document): List<SearchResponse> {
        val seen = HashSet<String>()
        return doc.select("a.item").mapNotNull { el ->
            if (el.hasClass("soon") || el.hasClass("item-ep")) return@mapNotNull null
            if (hidden(el)) return@mapNotNull null
            val href = el.attr("href")
            val m = cardHref.find(href) ?: return@mapNotNull null
            val url = fixUrl(href)
            if (!seen.add(url)) return@mapNotNull null

            val img = el.selectFirst("img")
            val title = el.attr("data-title").ifBlank {
                el.selectFirst(".item-title")?.text()
                    ?: el.selectFirst(".title")?.text()
                    ?: img?.attr("alt") ?: ""
            }.trim()
            if (title.isBlank()) return@mapNotNull null

            var poster = img?.attr("src") ?: ""
            if (poster.isBlank() || poster.startsWith("data:")) poster = img?.attr("data-src") ?: ""
            val posterUrl = fixUrlNull(poster.ifBlank { null })

            val year = Regex("(19|20)\\d{2}")
                .find(el.select("div.info span").text())?.value?.toIntOrNull()

            if (m.groupValues[1] == "dizi") {
                newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                    this.posterUrl = posterUrl
                    this.year = year
                }
            } else {
                newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = posterUrl
                    this.year = year
                }
            }
        }
    }

    // ---------------- Detay sayfası ----------------

    private fun cleanTitle(t: String): String =
        t.replace(
            Regex("\\s+(?:(?:19|20)\\d{2}\\s+)?(?:Filmi\\s+|Dizisi\\s+)?(?:Full\\s+)?(?:HD\\s+)?[iİıI]zle\\b.*$", RegexOption.IGNORE_CASE),
            ""
        ).trim()


    // ---------------- TMDB ----------------

    // https://www.themoviedb.org/settings/api adresinden ücretsiz anahtar al
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"

    data class TmdbSearch(val results: List<TmdbShow>? = null)
    data class TmdbShow(val id: Int? = null)
    data class TmdbDetail(val overview: String? = null)
    data class TmdbSeason(val episodes: List<TmdbEp>? = null)
    data class TmdbEp(
        val episode_number: Int? = null,
        val name: String? = null,
        val overview: String? = null,
        val still_path: String? = null,
        val air_date: String? = null,
        val runtime: Int? = null
    )

    private suspend fun tmdbFindId(title: String, year: Int?, isTv: Boolean = true): Int? {
        if (tmdbKey.startsWith("BURAYA")) return null
        val q = URLEncoder.encode(title, "UTF-8")
        val kind = if (isTv) "tv" else "movie"
        val yearParam = if (isTv) "first_air_date_year" else "year"
        suspend fun search(withYear: Boolean): Int? = try {
            val y = if (withYear && year != null) "&$yearParam=$year" else ""
            app.get("https://api.themoviedb.org/3/search/$kind?api_key=$tmdbKey&language=tr-TR&query=$q$y", timeout = 5L)
                .parsedSafe<TmdbSearch>()?.results?.firstOrNull()?.id
        } catch (e: Exception) { null }
        return search(true) ?: search(false)
    }

    // Dizi / film açıklaması: yalnızca Türkçe (TR). Türkçe yoksa null döner.
    private suspend fun tmdbOverviewTr(id: Int, isTv: Boolean): String? = try {
        val kind = if (isTv) "tv" else "movie"
        app.get("https://api.themoviedb.org/3/$kind/$id?api_key=$tmdbKey&language=tr-TR", timeout = 5L)
            .parsedSafe<TmdbDetail>()?.overview?.trim()?.takeIf { it.isNotBlank() }
    } catch (e: Exception) { null }

    private suspend fun tmdbSeason(id: Int, season: Int): Map<Int, TmdbEp> {
        suspend fun fetch(lang: String): List<TmdbEp> = try {
            app.get("https://api.themoviedb.org/3/tv/$id/season/$season?api_key=$tmdbKey&language=$lang", timeout = 5L)
                .parsedSafe<TmdbSeason>()?.episodes ?: emptyList()
        } catch (e: Exception) { emptyList() }

        val tr = fetch("tr-TR")
        // Açıklama her zaman Türkçe; İngilizce yalnızca eksik görsel ve isim için kullanılır
        val en = if (tr.any { it.still_path == null || it.name.isNullOrBlank() }) fetch("en-US") else emptyList()
        val enMap = en.associateBy { it.episode_number }
        return tr.mapNotNull { t ->
            val n = t.episode_number ?: return@mapNotNull null
            val f = enMap[n]
            n to t.copy(
                overview = t.overview?.takeIf { it.isNotBlank() },
                still_path = t.still_path ?: f?.still_path,
                name = t.name?.takeIf { it.isNotBlank() } ?: f?.name
            )
        }.toMap()
    }

    override suspend fun load(url: String): LoadResponse? {
        val path0 = pathOf(url)
        // Önce taze önbellek (10 dk): posterden içeriğe tıklayınca anında açılır
        var html: String = diskGet("d:$path0", 10 * 60_000L).orEmpty()
        val fromCache = html.isNotBlank()
        if (!fromCache) {
            val resp = try { siteGet(path0, patient = true) } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { null }
            html = if (resp != null && !denied(resp)) resp.text else ""
            if (html.isBlank()) {
                // Ağ başarısız / hız sınırı: bayat önbellek (24 sa) göster
                html = diskGet("d:$path0", catStaleMs).orEmpty()
                if (html.isBlank()) return null
            }
        }
        val doc = Jsoup.parse(html)
        val rawTitle = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: return null
        val title = cleanTitle(rawTitle).ifBlank { rawTitle }
        if (!fromCache) diskPut("d:$path0", html)
        val poster = fixUrlNull(
            doc.selectFirst("meta[property=og:image]")?.attr("content")
                ?: doc.selectFirst(".thumbnail-outer img")?.attr("src")
        )
        val sitePlot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val year = Regex("(19|20)\\d{2}").findAll(url).lastOrNull()?.value?.toIntOrNull()
            ?: Regex("\\((\\d{4})\\)").find(rawTitle)?.groupValues?.get(1)?.toIntOrNull()

        if (url.contains("/dizi/")) {
            val seen = HashSet<String>()
            val found = ArrayList<Triple<String, Int, Int>>() // url, sezon, bölüm
            val epRe = Regex("sezon-(\\d+)/bolum-(\\d+)")
            val epLinks = doc.select("a.item-ep[href]")
            for (a in epLinks) {
                if (hidden(a)) continue // gizli sahte bölümler (ör. 719. Bölüm)
                val href = a.attr("href")
                val m = epRe.find(href) ?: continue
                val sN = m.groupValues[1].toInt()
                val eN = m.groupValues[2].toInt()
                if (seen.add("$sN-$eN")) found.add(Triple(fixUrl(href), sN, eN))
            }
            if (epLinks.isEmpty()) {
                Regex("href=\"([^\"]*?/sezon-(\\d+)/bolum-(\\d+)/?)\"")
                    .findAll(html).forEach { m ->
                        val sN = m.groupValues[2].toInt()
                        val eN = m.groupValues[3].toInt()
                        if (seen.add("$sN-$eN")) found.add(Triple(fixUrl(m.groupValues[1]), sN, eN))
                    }
            }

            // TMDB istekleri paralel (amap) ve kısa zaman aşımlı: bölümleri bekletmez. Siteden gelen bölümler ASLA elenmez.
            var tmdbPlot: String? = null
            val seasonCache = HashMap<Int, Map<Int, TmdbEp>>()
            try {
                val id = tmdbFindId(title, year, true)
                if (id != null) {
                    val jobs = listOf(-1) + found.map { it.second }.distinct()
                    val res = jobs.amap { sn ->
                        val v: Any? = if (sn == -1) tmdbOverviewTr(id, true) else tmdbSeason(id, sn)
                        Pair(sn, v)
                    }
                    for ((sn, v) in res) {
                        if (sn == -1) tmdbPlot = v as? String
                        else {
                            @Suppress("UNCHECKED_CAST")
                            (v as? Map<Int, TmdbEp>)?.let { seasonCache[sn] = it }
                        }
                    }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("TMDB hata ${e.message?.take(60)}")
            }
            val plot = tmdbPlot ?: sitePlot

            val episodes = ArrayList<Episode>()
            for ((epUrl, s, e) in found) {
                val info = seasonCache[s]?.get(e)
                val air = info?.air_date

                episodes.add(newEpisode(epUrl) {
                    this.season = s
                    this.episode = e
                    this.name = info?.name?.takeIf { it.isNotBlank() } ?: "$s. Sezon $e. Bölüm"
                    this.description = info?.overview?.takeIf { it.isNotBlank() }
                    this.posterUrl = info?.still_path?.let { "https://image.tmdb.org/t/p/w500$it" }
                    this.runTime = info?.runtime
                    this.date = air?.let {
                        try { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(it)?.time } catch (_: Exception) { null }
                    }
                })
            }
            episodes.sortWith(compareBy({ it.season }, { it.episode }))
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.plot = plot
                this.year = year
            }
        }

        val moviePlot = try {
            val movieId = tmdbFindId(title, year, false)
            if (movieId != null) tmdbOverviewTr(movieId, false) else null
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val plot = moviePlot ?: sitePlot
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
        }
    }

    // ---------------- Site istekleri ----------------
    private fun siteHeaders(host: String, desktop: Boolean, extra: Map<String, String>): Map<String, String> {
        val h = mutableMapOf(
            "User-Agent" to (if (desktop) desktopUA else uaSiteMobile),
            "Accept" to "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.7",
            "Referer" to "$host/"
        )
        if (!extra.containsKey("X-Requested-With")) {
            // Gerçek mobil Chrome'un gönderdiği başlıklar (uygulama/bot tespiti için)
            val cv = if (desktop) "124" else "146"
            h["sec-ch-ua"] = "\"Chromium\";v=\"$cv\", \"Not-A.Brand\";v=\"24\", \"Google Chrome\";v=\"$cv\""
            h["sec-ch-ua-mobile"] = if (desktop) "?0" else "?1"
            h["sec-ch-ua-platform"] = if (desktop) "\"Windows\"" else "\"Android\""
            h["Upgrade-Insecure-Requests"] = "1"
            h["Sec-Fetch-Dest"] = "document"
            h["Sec-Fetch-Mode"] = "navigate"
            h["Sec-Fetch-Site"] = "same-origin"
            h["Sec-Fetch-User"] = "?1"
        }
        h.putAll(extra)
        return h
    }

    // Site yanıtı (düz istek ya da WebView'den gelen)
    private class SiteResp(val code: Int, val text: String)

    private fun denied(r: SiteResp?): Boolean {
        if (r == null || r.code !in 200..299) return true
        val t = r.text
        return t.length < 700 &&
            Regex("access denied|forbidden|attention required|just a moment|you have been blocked", IC).containsMatchIn(t)
    }

    // ---- WebView ile istek ----
    // Düz (OkHttp) istek Cloudflare'de 403 alırken gerçek WebView (Chrome) geçiyor ve cf_clearance çerezi hiç oluşmuyor;
    // CloudflareKiller bu çerezi beklediği için 60 sn bekleyip zaman aşımına düşüyordu.
    // Burada çerez beklenmez: WebView'de aynı siteden hafif bir sayfa açılır, sayfanın içinden (aynı origin)
    // senkron XHR ile istenen adres çekilir ve yanıt doğrudan alınır.
    private val wvLock = Semaphore(1)
    // Site hız sınırı koyuyor (HTTP 429 "Biraz yavaşlayalım"): HDFilmCehennemi'ndeki gibi 6 paralel WebView burada
    // sınırı hemen aşıyordu. Bu yüzden istekler tek tek, aralarında boşlukla gider; 429 gelirse herkes bekler.
    private val wvPar = Semaphore(2)
    private val gapMs = 1_000L
    @Volatile
    private var nextSlotAt = 0L
    @Volatile
    private var rateLimitedUntil = loadRl()

    // Site IP'yi "birkaç dakika" engelliyor (tarayıcıda da aynı uyarı çıkıyor). Bekleme süresi uygulama kapanınca kaybolmasın diye diske yazılır.
    private fun rlFile() = java.io.File(catDir, "fm_rl.txt")
    private fun loadRl(): Long = try { rlFile().readText().trim().toLong() } catch (e: Throwable) { 0L }
    private fun markRateLimited() {
        rateLimitedUntil = System.currentTimeMillis() + rlCooldownMs
        try { rlFile().writeText(rateLimitedUntil.toString()) } catch (e: Throwable) { }
        log("429: ${rlCooldownMs / 1000} sn siteye istek atılmayacak")
    }

    // Son 60 sn'deki ağ sayfa istekleri: sınıra hiç ulaşmadan durmak için (ban 24 sayfa/25 sn'de geldi, 31/dk güvenliydi)
    private val netTimes = java.util.ArrayDeque<Long>()
    @Synchronized
    private fun netCount(): Int {
        val lim = System.currentTimeMillis() - 60_000L
        while (netTimes.isNotEmpty() && netTimes.peekFirst() < lim) netTimes.pollFirst()
        return netTimes.size
    }
    @Synchronized
    private fun noteNet() { netTimes.addLast(System.currentTimeMillis()) }
    private val homeBudget = 14   // ana sayfa satırları dakikada en çok bu kadar sayfa çeker
    private val allBudget = 22    // kullanıcı eylemleri dahil üst sınır

    private fun isRateLimited(): Boolean = System.currentTimeMillis() < rateLimitedUntil
    private val rlCooldownMs = 5 * 60_000L // 429 sonrası bu süre siteye HİÇ istek atılmaz (yeniden denemek yasağı uzatıyordu)

    @Synchronized
    private fun reserveSlot(): Long {
        val now = System.currentTimeMillis()
        val slot = maxOf(nextSlotAt, now)
        nextSlotAt = slot + gapMs
        return slot - now
    }

    private fun waitTurn() {
        val w = reserveSlot()
        if (w > 0) Thread.sleep(w)
    }
    @Volatile
    private var wvLightFails = 0
    @Volatile
    private var wvLightBad = false
    private val wvCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, SiteResp>>()
    // WebView bir adreste başarısız olursa kısa süre tekrar denenmez (katalog satırları art arda 25 sn beklemesin)
    private val wvFailUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile
    private var wvCleared = false
    @Volatile
    private var plainBlockedUntil = 0L

    // Not: WebViewResolver 'script' değerini sayfanın YAPTIĞI HER İSTEKTE çalıştırır.
    // Eski sürüm ilk çalışan sonucu (Cloudflare doğrulaması bitmeden, 403) alıp WebView'i hemen kapatıyordu.
    // Şimdi: script yalnızca 2xx gelince "bitti" işareti gönderir; 403 ise WebView açık kalır, doğrulama
    // çözülünce (sonraki isteklerde) script yeniden dener. Ayrıca /cdn-cgi/trace sayfası doğrulama çalıştırmaz,
    // bu yüzden çözülmezse gerçek sayfa ("/") üzerinden denenir.
    private suspend fun wvFetch(host: String, path: String, extra: Map<String, String>, patient: Boolean = true): SiteResp? {
        val hdr = extra.entries.filter {
            it.key.equals("Accept", true) || it.key.equals("X-Requested-With", true)
        }
        val key = host + path + "|" + hdr.joinToString(",") { it.value }
        val ttl = 5L * 60 * 1000
        fun cached(): SiteResp? {
            val c = wvCache[key] ?: return null
            return if (System.currentTimeMillis() - c.first < ttl) c.second else null
        }
        fun failed(): Boolean = System.currentTimeMillis() < (wvFailUntil[host] ?: 0L)
        cached()?.let { return it }
        if (failed()) return null

        // Android WebView her isteğe X-Requested-With: <paket adı> ekler; site bunu "Uygulama desteklenmiyor" diye reddediyor.
        // XHR'de bu başlığı kendimiz yazarak ezmeye çalışıyoruz.
        val hmap = LinkedHashMap<String, String>()
        hmap["X-Requested-With"] = "XMLHttpRequest"
        hdr.forEach { hmap[it.key] = it.value }
        val hdrJs = hmap.entries.joinToString("") {
            "x.setRequestHeader(" + JSONObject.quote(it.key) + "," + JSONObject.quote(it.value) + ");"
        }
        val script = "(function(){try{" +
            "if(window.__fmOk){return window.__fmOk;}" +
            "var now=Date.now();" +
            "if(window.__fmT&&now-window.__fmT<1500){return window.__fmLast||'0||';}" +
            "window.__fmT=now;" +
            "var st=0,out='',cfm='';" +
            "try{var x=new XMLHttpRequest();x.open('GET'," + JSONObject.quote(path) + ",false);" + hdrJs +
            "x.send();st=x.status;out=x.responseText||'';cfm=x.getResponseHeader('cf-mitigated')||'';}catch(e){}" +
            "var res=st+'|'+cfm+'|'+out;window.__fmLast=res;" +
            "if(st>=200&&st<300&&out.length>0){window.__fmOk=res;" +
            "setTimeout(function(){try{new Image().src='/__fm_done__?'+Date.now();}catch(e){}},50);}" +
            // Cloudflare doğrulaması DEĞİL, kesin ret ise (ör. 'Uygulama desteklenmiyor') uzun beklemeden bitir
            "else if(st>0&&cfm==''&&out.indexOf('Just a moment')<0&&out.indexOf('cf-chl')<0&&!window.__fmF){window.__fmF=1;" +
            "setTimeout(function(){try{if(!window.__fmOk){new Image().src='/__fm_done__?'+Date.now();}}catch(e){}},2500);}" +
            "return res;}catch(e){return '0||';}})();"

        // Sırada en çok 40 sn (kullanıcı eyleminde 100 sn) beklenir; olmazsa boş dön (toplam 120 sn zaman aşımı tüm sayfayı öldürüyor)
        if (!wvPar.tryAcquire(if (patient) 100L else 45L, java.util.concurrent.TimeUnit.SECONDS)) {
            log("WV sıra zaman aşımı ${path.take(60)}")
            return null
        }
        try {
            cached()?.let { return it }
            if (failed()) return null
            if (isRateLimited()) {
                if (!patient) return SiteResp(429, "")
                val w = rateLimitedUntil - System.currentTimeMillis()
                // Ban uzun sürecekse boşuna bekleyip yasağı yenileme: hemen vazgeç
                if (w > 60_000L) return SiteResp(429, "")
                if (w > 0) Thread.sleep(w + 1_000L)
            }
            if (!patient && netCount() >= homeBudget) {
                log("bütçe doldu (${netCount()}/dk), ağ atlanıyor ${path.take(50)}")
                return SiteResp(429, "")
            }
            if (patient && netCount() >= allBudget) {
                Thread.sleep(15_000L)
            }
            waitTurn()
            noteNet()
            var lastBad: SiteResp? = null
            var sawError = false
            // Log analizi: site, X-Requested-With başlığı olan (WebView/uygulama) istekleri "Uygulama desteklenmiyor" (403)
            // diye reddediyor; başlık ezilince bu kez normal Cloudflare doğrulaması ("Just a moment") geliyor.
            // Sayfa YÜKLEMESİ de bu başlıkla gittiği için doğrulama hiç çözülemiyordu. Çözüm: WebView'in ana sayfa
            // isteğinde başlığı loadUrl ek başlığıyla ezmek (boş değer) ve doğrulamayı gerçek sayfada çözdürmek.
            // Doğrulama çerezi WebView'de kalır; sonraki istekler hafif /cdn-cgi/trace sayfasıyla yapılır.
            val attempts = ArrayList<Array<Any?>>()
            // Çalışan yöntem: ana sayfa ("/") yüklenirken XHR. Ağır olduğu için, bir kez çalıştıktan sonra
            // küçük bir 404 sayfası denenir; 2 kez işe yaramazsa bir daha denenmez (eski yönteme dönülür).
            val lightAttempt = wvCleared && !wvLightBad
            if (lightAttempt) attempts.add(arrayOf("/robots.txt", null, "", 3_500L))
            attempts.add(arrayOf("/", null, "", 18_000L))
            attempts.add(arrayOf("/", null, "XMLHttpRequest", 18_000L))
            for (att in attempts) {
                val anchor = att[0] as String
                val wvUa = att[1] as String?
                val xrw = att[2] as String
                val waitMs = att[3] as Long
                val ok = AtomicReference<String?>(null)
                val last = AtomicReference<String?>(null)
                try {
                    app.get(
                        host + anchor,
                        interceptor = WebViewResolver(
                            Regex("__fm_done__"),
                            userAgent = wvUa,
                            useOkhttp = false,
                            script = script,
                            scriptCallback = { v ->
                                if (v != null && v != "null") {
                                    last.set(v)
                                    if (v.startsWith("\"2")) ok.set(v)
                                }
                            },
                            timeout = waitMs
                        ),
                        headers = mapOf("X-Requested-With" to xrw),
                        timeout = 40L
                    )
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e // kullanıcı sayfadan çıktı / istek iptal: başarısızlık sayılmaz
                } catch (e: Exception) {
                    log("WV hata ${e.javaClass.simpleName} ${(host + anchor).take(60)}")
                    sawError = true
                }
                var n = 0
                while (ok.get() == null && last.get() == null && n < 15) {
                    Thread.sleep(100)
                    n++
                }
                val raw = ok.get() ?: last.get() ?: continue
                val str = try {
                    JSONTokener(raw).nextValue() as? String
                } catch (e: Exception) {
                    null
                } ?: continue
                val i = str.indexOf('|')
                if (i <= 0) continue
                val code = str.substring(0, i).toIntOrNull() ?: continue
                if (code == 0) continue
                val j = str.indexOf('|', i + 1)
                val cfm = if (j > i) str.substring(i + 1, j) else ""
                val body = if (j >= 0) str.substring(j + 1) else str.substring(i + 1)
                val resp = SiteResp(code, body)
                log("WV kod=$code len=${body.length} cfm=$cfm anchor=$anchor ua=${if (wvUa == null) "wv" else "chrome"} xrw='$xrw' ${(host + path).take(70)}")
                if (code in 200..299 && body.isNotEmpty()) {
                    wvCache[key] = Pair(System.currentTimeMillis(), resp)
                    wvFailUntil.remove(host)
                    wvCleared = true
                    if (anchor == "/") {
                        if (lightAttempt) {
                            wvLightFails++
                            if (wvLightFails >= 2) {
                                wvLightBad = true
                                log("WV hafif sayfa çalışmadı, ana sayfa yöntemi kullanılacak")
                            }
                        }
                    } else {
                        wvLightFails = 0
                    }
                    return resp
                }
                log("WV gövde: " + body.take(200).replace(Regex("\\s+"), " "))
                lastBad = resp
                if (code == 429) {
                    // Hız sınırı: Cloudflare/uygulama engeli DEĞİL. Başka anchor/host denemek sınırı daha da kötüleştirir.
                    markRateLimited()
                    return resp
                }
                if (code == 404 || code == 410) {
                    // Sayfa gerçekten yok: Cloudflare/uygulama engeli değil. Tekrar deneme, host'u da kilitleme.
                    return resp
                }
            }
            // Yalnızca site gerçekten ret verdiyse kısa süre tekrar denenmez (hata/iptalde kilitleme yok)
            if (lastBad != null && !sawError && (lastBad.code == 403 || lastBad.code == 503)) {
                wvFailUntil[host] = System.currentTimeMillis() + 15_000L
            }
            return lastBad
        } finally {
            wvPar.release()
        }
    }

    private suspend fun siteGet(path: String, extra: Map<String, String> = emptyMap(), patient: Boolean = true): SiteResp? {
        // 1) Düz istekler (Cloudflare engeli görülürse 10 dk boyunca denenmez, doğrudan WebView)
        if (System.currentTimeMillis() >= plainBlockedUntil) {
            val tries = ArrayList<Pair<String, Boolean>>()
            good?.let { tries.add(it) }
            hosts.forEach { h ->
                listOf(false, true).forEach { dsk ->
                    val p = Pair(h, dsk)
                    if (p != good) tries.add(p)
                }
            }
            var cfFails = 0
            for ((host, desk) in tries) {
                val r: NiceResponse? = try {
                    app.get(host + path, headers = siteHeaders(host, desk, extra), timeout = 8L)
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val sr = r?.let { SiteResp(it.code, it.text) }
                if (r != null && r.code == 429) {
                    markRateLimited()
                    return sr
                }
                if (!denied(sr)) {
                    good = Pair(host, desk)
                    return sr
                }
                if (r != null && (r.code == 403 || r.code == 503)) {
                    log("DÜZ kod=${r.code} desk=$desk ${(host + path).take(50)} gövde: " + r.text.take(120).replace(Regex("\\s+"), " "))
                }
                if (r != null && (r.code == 403 || r.code == 503) &&
                    r.headers["server"].orEmpty().contains("cloudflare", true)
                ) {
                    cfFails++
                    if (cfFails >= 2) {
                        plainBlockedUntil = System.currentTimeMillis() + 3L * 60 * 1000
                        log("düz istek Cloudflare 403 -> WebView moduna geçildi")
                        break
                    }
                }
            }
        }

        // 2) WebView ile (çerez beklemeden, sayfa içinden XHR). 429 gelirse YENİDEN DENENMEZ (yasak uzuyor).
        val cands = listOf(good?.first ?: hosts[0], hosts[1], hosts[0]).distinct()
        for (host in cands) {
            val r = try {
                wvFetch(host, path, extra, patient)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("WV istisna ${e.javaClass.simpleName}")
                null
            }
            if (!denied(r)) {
                good = Pair(host, false)
                return r
            }
            if (r != null && r.code == 429) return r
            if (r == null && !patient) return null
        }
        return null
    }

    private fun siteBase(): String = good?.first ?: mainUrl

    private fun pathOf(u: String): String = u.replace(Regex("^https?://[^/]+", IC), "").ifEmpty { "/" }

    // ---------------- Linkler ----------------

    private fun log(msg: String) {
        try {
            Log.d("Filmmakinesi", msg)
        } catch (_: Throwable) {
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val res = try {
            siteGet(pathOf(data), patient = true)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("sayfa hata ${e.message?.take(80)}")
            null
        }
        if (res == null) {
            log("sayfa alinamadi $data")
            return false
        }
        val xhrParts = extractParts(Jsoup.parse(res.text), res.text)
        // Log analizi: Close adresleri açılan filmden farklı bir filme ait çıkıyordu (ör. Rob Lowe sayfasından
        // "The Imitation Game" dosyası). Sayfa, WebView içinden senkron XHR ile (X-Requested-With: XMLHttpRequest)
        // alınıyordu; site bu istekte farklı kaynak verebilir. Bu yüzden kaynaklar ayrıca sayfanın GERÇEK
        // gezinti (navigation) görünümünden de okunur ve o tercih edilir.
        var navParts: List<Pair<String, String>> = emptyList()
        var navHtml: String? = null
        val tryNav = false // gezinti görünümü de boş geldi (düğmelerde data-video_url boş); beklemeye değmez
        if (tryNav && !isRateLimited()) {
            val nav = try {
                wvHtml(data, "$mainUrl/")
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!nav.isNullOrBlank()) {
                navHtml = nav
                navParts = extractParts(Jsoup.parse(nav), nav)
            }
        }
        log("sayfa ${res.code} len=${res.text.length} xhrKaynak=${xhrParts.size} navKaynak=${navParts.size}")
        xhrParts.forEach { log("XHR kaynak ${it.first} ${it.second.take(80)}") }
        navParts.forEach { log("NAV kaynak ${it.first} ${it.second.take(80)}") }
        if (navParts.isNotEmpty() && navParts.map { it.second }.toSet() != xhrParts.map { it.second }.toSet()) {
            log("KAYNAK FARKI: gezinti görünümü kullanılıyor")
        }
        var parts0 = if (navParts.isNotEmpty()) navParts else xhrParts
        // Tarayıcı kaydı (DevTools): gerçek gömme adresi film sayfasının JS'i tarafından kurulur ve
        //   .../video/embed/<id>/?imdb_id=tt...&fm=<belirteç>
        // biçimindedir. imdb_id/fm olmadan açılan embed başka bir film (sahte yayın) döndürüyordu.
        // Bu yüzden sayfa WebView'de çalıştırılır ve iframe'in gerçek adresi yakalanır.
        // Önce site API'si: /ajax/uyekontrol/ (jQuery/WebView gerekmez)
        // Close / Rapid artık HER ZAMAN önce buradan alınır. Sayfadan çıkan (çoğu zaman fm belirteci olmayan) adresler
        // yalnızca bu istek hiç kaynak getirmezse kullanılır; eski WebView yolu (DUAL Close) son yedektir.
        var fromApi = false
        val api = try {
            uyeKontrolParts(res.text, try { pathOf(data) } catch (e: Exception) { null })
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("UYE istisna ${e.message?.take(60)}")
            emptyList()
        }
        if (api.isNotEmpty()) {
            parts0 = api
            fromApi = true
        }
        val needWv = !fromApi && (parts0.isEmpty() || parts0.any { embedBare(it.second) })
        log("KAYNAK YOLU: " + (if (fromApi) "uyekontrol" else if (needWv) "eski WebView yedeği" else "sayfa"))
        if (needWv) {
            val all = res.text + (navHtml ?: "")
            val kinds = ArrayList<String>()
            kinds.add("close")
            if (Regex("rapid", IC).containsMatchIn(all)) kinds.add("rapid")
            val got = kinds.amap { k ->
                val u = try {
                    wvEmbedUrl(data, k)
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("WVE $k hata ${e.message?.take(60)}")
                    null
                }
                k to u
            }.filter { it.second != null }
            if (got.isNotEmpty()) {
                parts0 = got.map { (if (it.first == "close") "DUAL Close" else "DUAL Rapid") to it.second!! }
            }
        }
        val parts = parts0
        if (parts.isEmpty()) return false
        // Film adresindeki yıl (ör. ...-2026/): yayın dosya adındaki yıl bundan çok farklıysa başka film demektir
        val pageYear: Int? = if (data.contains("/film/"))
            Regex("-((?:19|20)\\d{2})(?:/|$)").find(data)?.groupValues?.get(1)?.toIntOrNull() else null

        val seenUrl = Collections.synchronizedSet(HashSet<String>())
        val seenSub = Collections.synchronizedSet(HashSet<String>())
        val gotExt = AtomicBoolean(false)

        parts.amap { part ->
            val label = part.first
            val embed = part.second
            try {
                log("E $label ${embed.take(80)}")
                val found = findStream(embed, data, label)
                if (!(found != null && wrongFilm(found.url, pageYear))) {
                    val subs = subCache[embed].orEmpty()
                    // Oynatıcı altyazıyı kendi isteğiyle çeker: Referer / Origin / UA olmadan site (Cloudflare) boş ya da 403 döner,
                    // altyazı menüde görünür ama ekrana hiç düşmez. Bu yüzden her altyazıya gömme sayfasının başlıkları verilir.
                    val sh = subHeaders(embed)
                    subs.forEach { (lang, su) ->
                        if (seenSub.add(su)) {
                            log("ALTYAZI $label $lang ${su.take(90)}")
                            subtitleCallback(newSubtitleFile(lang, su) { this.headers = sh })
                        }
                    }
                    // Teşhis: bir altyazıyı aynı başlıklarla gerçekten indirip sonucu logla
                    val probe = subs.firstOrNull { it.first.contains("türk", true) || it.first.contains("turk", true) } ?: subs.firstOrNull()
                    if (probe != null) {
                        try {
                            val r = app.get(probe.second, headers = sh, timeout = 6L)
                            val body = r.text
                            log("ALTYAZI SINAMA $label ${probe.first} kod=${r.code} len=${body.length} ilk=" +
                                body.take(50).replace(Regex("\\s+"), " "))
                        } catch (e: java.util.concurrent.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log("ALTYAZI SINAMA $label hata ${e.message?.take(80)}")
                        }
                    }
                }
                if (found != null && wrongFilm(found.url, pageYear)) {
                    log("$label ATLANDI: yayın başka bir filme ait ${found.url.take(110)}")
                } else if (found != null) {
                    if (seenUrl.add(found.url)) {
                        callback(
                            newExtractorLink(
                                name,
                                "$name - $label",
                                found.url,
                                if (found.hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                            ) {
                                this.referer = found.headers["Referer"] ?: "${originOf(embed)}/"
                                this.quality = Qualities.Unknown.value
                                this.headers = found.headers
                            }
                        )
                    }
                } else {
                    val ok = try {
                        loadExtractor(embed, data, subtitleCallback, callback)
                    } catch (_: Exception) {
                        false
                    }
                    log("$label COZULEMEDI loadExtractor=$ok")
                    if (ok) gotExt.set(true)
                }
            } catch (e: Exception) {
                log("$label hata ${e.message?.take(80)}")
            }
            Unit
        }
        return seenUrl.isNotEmpty() || gotExt.get()
    }

    // closeload / rapid gömme adresi mi, ve fm belirteci olmadan (çıplak) mı?
    private fun embedBare(u: String): Boolean =
        Regex("closeload|rapid", IC).containsMatchIn(u) && !u.contains("fm=")

    // ---------------- /ajax/uyekontrol/ ile kaynakları al ----------------
    // DevTools kaydı: tarayıcıda sayfa yüklenince app.js (jQuery) şu isteği atıyor:
    //   POST /ajax/uyekontrol/  post_id=<film id>&watchingtimetotal=0&bs=1   (X-Requested-With: XMLHttpRequest)
    // Yanıt JSON'unda oynatici_link (iframe) ve oynatici_sekmeler (Close / Rapid düğmeleri, data-video_url dolu)
    // geliyor. WebView'de jQuery çalışmadığı için düğmeler hep boş kalıyordu; isteği biz doğrudan yapıyoruz.
    private suspend fun wvPost(host: String, path: String, form: String, referer: String? = null): String? {
        val ckey = "POST|$host$path|$form|${referer.orEmpty()}"
        wvCache[ckey]?.let { if (System.currentTimeMillis() - it.first < 60_000L) return it.second.text }
        val script = "(function(){try{" +
            "if(window.__fmPOk){return window.__fmPOk;}" +
            "var now=Date.now();" +
            "if(window.__fmPT&&now-window.__fmPT<1500){return window.__fmPLast||'0||';}" +
            "window.__fmPT=now;" +
            // Site artık Referer'ın izlenen film/bölüm sayfası olmasını istiyor (tarayıcıda öyle); çapa sayfası robots.txt olduğundan
            // belge adresini history.replaceState ile film sayfasına çeviriyoruz (aynı origin) -> XHR Referer'ı doğru gider.
            (if (referer != null) "try{history.replaceState(null,''," + JSONObject.quote(referer) + ");}catch(e){}" else "") +
            "var st=0,out='';" +
            "function go(){try{var x=new XMLHttpRequest();x.open('POST'," + JSONObject.quote(path) + ",false);" +
            "x.setRequestHeader('X-Requested-With','XMLHttpRequest');" +
            "x.setRequestHeader('X-Fm-App','2');" +
            "x.setRequestHeader('Content-Type','application/x-www-form-urlencoded; charset=UTF-8');" +
            "x.setRequestHeader('Accept','*/*');" +
            "x.send(" + JSONObject.quote(form) + ");st=x.status;out=x.responseText||'';}catch(e){}}" +
            "go();" +
            // İlk yanıt kaynaksızsa (oturum belirteci henüz '.k' değil) bir kez daha dene
            (if (referer != null) "if(st>=200&&st<300&&out.indexOf('\"oynatici_durum\":\"0\"')>=0){go();}" else "") +
            "var res=st+'|'+(navigator.userAgent||'')+'|'+out;window.__fmPLast=res;" +
            "if(st>=200&&st<300&&out.indexOf('result_code')>=0){window.__fmPOk=res;" +
            "setTimeout(function(){try{new Image().src='/__fm_done__?'+Date.now();}catch(e){}},50);}" +
            "return res;}catch(e){return '0||';}})();"

        if (!wvPar.tryAcquire(60L, java.util.concurrent.TimeUnit.SECONDS)) {
            log("POST WV sıra zaman aşımı")
            return null
        }
        try {
            val attempts = ArrayList<Pair<String, Long>>()
            if (wvCleared) attempts.add("/robots.txt" to 4_000L)
            attempts.add("/" to 18_000L)
            attempts.add("/" to 18_000L)
            for ((anchor, waitMs) in attempts) {
                val ok = AtomicReference<String?>(null)
                val last = AtomicReference<String?>(null)
                try {
                    app.get(
                        host + anchor,
                        interceptor = WebViewResolver(
                            Regex("__fm_done__"),
                            useOkhttp = false,
                            script = script,
                            scriptCallback = { v ->
                                if (v != null && v != "null") {
                                    last.set(v)
                                    if (v.startsWith("\"2")) ok.set(v)
                                }
                            },
                            timeout = waitMs
                        ),
                        headers = mapOf("X-Requested-With" to ""),
                        timeout = 40L
                    )
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("POST WV hata ${e.javaClass.simpleName} ${(host + anchor).take(60)}")
                }
                var n = 0
                while (ok.get() == null && last.get() == null && n < 15) {
                    Thread.sleep(100)
                    n++
                }
                val raw = ok.get() ?: last.get() ?: continue
                val str = try {
                    JSONTokener(raw).nextValue() as? String
                } catch (e: Exception) {
                    null
                } ?: continue
                val i = str.indexOf('|')
                if (i <= 0) continue
                val j = str.indexOf('|', i + 1)
                if (j < 0) continue
                val code = str.substring(0, i).toIntOrNull() ?: continue
                val ua = str.substring(i + 1, j)
                val body = str.substring(j + 1)
                if (ua.startsWith("Mozilla")) wvUa = ua
                log("POST WV kod=$code len=${body.length} anchor=$anchor $path")
                if (code in 200..299 && body.contains("result_code")) {
                    wvCleared = true
                    // Kaynaksız (oynatici_durum=0) yanıt önbelleğe alınmaz: tekrar denenebilsin
                    if (referer == null || !body.contains("\"oynatici_durum\":\"0\"")) {
                        wvCache[ckey] = Pair(System.currentTimeMillis(), SiteResp(code, body))
                    }
                    return body
                }
                log("POST WV gövde: " + body.take(160).replace(Regex("\\s+"), " "))
                if (code == 429) {
                    markRateLimited()
                    return null
                }
            }
            return null
        } finally {
            wvPar.release()
        }
    }

    // Film / bölüm sayfasından post_id (ve varsa bolum_id) alıp uyekontrol isteğini yapar; (etiket, embed adresi) listesi döner
    private suspend fun uyeKontrolParts(html: String, pagePath: String? = null): List<Pair<String, String>> {
        val doc = Jsoup.parse(html)
        val btn = doc.selectFirst(".uye-liste-button .btn-dahasonra")
        var postId = btn?.attr("data-post_id")?.trim().orEmpty()
        if (!Regex("^\\d+$").matches(postId)) {
            postId = Regex("""var\s+POST\s*=\s*(\d+)""").find(html)?.groupValues?.get(1)
                ?: Regex("""data-post_id\s*=\s*["'](\d+)["']""").find(html)?.groupValues?.get(1)
                ?: Regex("""rel=["']shortlink["'][^>]*href=["'][^"']*[?&]p=(\d+)""", IC).find(html)?.groupValues?.get(1)
                ?: Regex("""post_id["']?\s*[:=]\s*["']?(\d+)""", IC).find(html)?.groupValues?.get(1)
                ?: Regex("""\bpostid-(\d+)""").find(html)?.groupValues?.get(1)
                ?: ""
        }
        if (postId.isBlank()) {
            log("UYE post_id bulunamadı")
            return emptyList()
        }
        val bolum = if (btn != null && btn.hasAttr("data-bolum_id")) btn.attr("data-bolum_id").trim() else ""
        // Tarayıcıdaki istek (film): post_id, watchingtimetotal, bs  -> bolum_id yalnızca bölüm sayfalarında gider
        // Site (app.js) artık X-Fm-App: 2 başlığını ve kart/kartd/gk/adr alanlarını da gönderiyor; bunlar olmadan kaynaklar boş dönüyor
        val kartIds = ArrayList<String>()
        val kartdIds = ArrayList<String>()
        for (c in doc.select(".item-relative.kl[data-kid]:not(.klx)")) {
            val kid = c.attr("data-kid")
            if (!Regex("^\\d+$").matches(kid) || kid in kartIds || kid in kartdIds) continue
            if (kartIds.size + kartdIds.size >= 100) break
            if (c.attr("data-ktip") == "2") kartdIds.add(kid) else kartIds.add(kid)
        }
        val form = "post_id=$postId" + (if (bolum.isNotEmpty()) "&bolum_id=$bolum" else "") +
            "&watchingtimetotal=0&bs=1&kart=" + kartIds.joinToString("%2C") +
            "&kartd=" + kartdIds.joinToString("%2C") + "&gk=&adr="
        log("UYE istek $form")
        val host = good?.first ?: mainUrl
        val body = try {
            wvPost(host, "/ajax/uyekontrol/", form, pagePath)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("UYE hata ${e.message?.take(60)}")
            null
        }
        if (body.isNullOrBlank()) {
            log("UYE yanıt yok")
            return emptyList()
        }
        val j = try { JSONObject(body) } catch (e: Exception) {
            log("UYE JSON hata ${body.take(100)}")
            return emptyList()
        }
        val out = LinkedHashMap<String, String>() // url -> etiket
        fun addUrl(raw: String, label: String) {
            val u = raw.trim().replace("&amp;", "&").replace("\\/", "/")
            if (!u.startsWith("http")) return
            if (skipHosts.containsMatchIn(u)) return
            if (label.contains("fragman", true)) return
            val lb = label.ifBlank { "Kaynak" }.let { l ->
                if (l == "Kaynak") when {
                    u.contains("closeload", true) -> "Close"
                    u.contains("rapid", true) -> "Rapid"
                    else -> l
                } else l
            }
            if (!out.containsKey(u)) out[u] = lb
        }
        fun addTabs(h: String) {
            if (h.isBlank()) return
            Jsoup.parse(h).select("a[data-video_url]").forEach { a ->
                addUrl(a.attr("data-video_url"), a.text().replace(Regex("\\s+"), " ").trim())
            }
        }
        fun addLink(h: String) {
            if (h.isBlank()) return
            if (h.trim().startsWith("http")) {
                addUrl(h, "Kaynak")
                return
            }
            Jsoup.parse(h).select("iframe[data-src], iframe[src]").forEach { f ->
                addUrl(f.attr("data-src").ifBlank { f.attr("src") }, "Kaynak")
            }
        }
        for (k in listOf("oynatici_sekmeler", "ti_video_tabs", "xpart_video_tabs")) addTabs(j.optString(k))
        for (k in listOf("oynatici_link", "ti_video_link", "xpart_video_link")) addLink(j.optString(k))
        // Anahtar adları değişmiş olabilir: yanıtın tamamını gezip düğme / iframe / gömme adresi içeren her metni al
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> o.keys().forEach { walk(o.opt(it)) }
                is org.json.JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
                is String -> when {
                    o.contains("data-video_url") -> addTabs(o)
                    o.contains("<iframe", true) -> addLink(o)
                    o.trim().startsWith("http") && Regex("""/video/embed/|/embed-""", IC).containsMatchIn(o) -> addUrl(o, "")
                }
            }
        }
        walk(j)
        log("UYE anahtarlar=" + j.keys().asSequence().toList().joinToString(","))
        if (out.isEmpty()) log("UYE kaynak yok, gövde: " + body.take(300).replace(Regex("\\s+"), " "))
        out.forEach { log("UYE kaynak ${it.value} ${it.key.take(100)}" + if (embedBare(it.key)) " (fm= yok)" else "") }
        return out.map { it.value to it.key }.take(6)
    }

    // Film sayfasını WebView'de çalıştırıp iframe'in gerçek gömme adresini (imdb_id + fm ile) yakalar.
    // Log analizi: sayfadaki "Altyazılı Close / Rapid" düğmelerinin data-video_url'si BOŞ; adres, düğmeye
    // tıklanınca sayfa betiği (ucaGonder) tarafından çalışma anında alınıyor. Eski sürüm düğmeye, betikler
    // (jQuery/app.js) daha yüklenmeden tıklayıp bir daha denemiyordu. Şimdi sayfa tamamen yüklenince
    // (document.readyState=complete + jQuery) tıklanır ve iframe görünene kadar birkaç kez tekrarlanır.
    private suspend fun wvEmbedUrl(pageUrl: String, kind: String): String? {
        val re = if (kind == "rapid") Regex("""rapid[^/]*/embed-[a-z0-9]{6,}""", IC)
        else Regex("""closeload[^/]*/video/embed/[A-Za-z0-9_-]{6,}""", IC)
        val pat = if (kind == "rapid") "\\brapid\\b" else "\\bclose\\b"
        val script = "(function(){try{" +
            "var w=window;" +
            "if(!document.body||document.title.toLowerCase().indexOf('moment')>=0){return '';}" +
            "var now=Date.now();w.__fmN=(w.__fmN||0)+1;" +
            "var ifr=[].slice.call(document.querySelectorAll('iframe')).map(function(f){return f.getAttribute('src')||f.getAttribute('data-src')||'';}).filter(function(x){return x;});" +
            "var ready=(document.readyState==='complete'||(document.readyState==='interactive'&&w.__fmN>=6));" +
            "var clicked='';" +
            "if(ready&&(!w.__fmT||now-w.__fmT>2500)&&(w.__fmK||0)<8){" +
            "var re=/" + pat + "/i;var t=null;" +
            "var els=document.querySelectorAll('.video-parts a,.video-parts button,.video-parts li');" +
            "for(var i=0;i<els.length;i++){var tx=(els[i].innerText||els[i].textContent||'').trim();if(tx.length<40&&re.test(tx)){t=els[i];break;}}" +
            "if(!t){els=document.querySelectorAll('a,button');for(var j=0;j<els.length;j++){var ty=(els[j].innerText||'').trim();if(ty.length>0&&ty.length<40&&re.test(ty)){t=els[j];break;}}}" +
            "if(t){w.__fmT=now;w.__fmK=(w.__fmK||0)+1;clicked=(t.innerText||'').trim();" +
            "try{['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(n){t.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:w}));});}catch(e){}try{t.click();}catch(e){}" +
            "if(w.__fmK>=2){var pa=document.querySelector('.player--area,#player-section');if(pa){try{pa.click();}catch(e){}}}}" +
            "}" +
            "if(w.__fmN%7===1||ifr.length||clicked){var vp=document.querySelector('.video-parts');" +
            "var sc=[].slice.call(document.scripts).map(function(x){return (x.src||'').split('/').pop().slice(0,24);}).filter(function(x){return x;}).join(',');" +
            "return JSON.stringify({n:w.__fmN,jq:!!w.jQuery,dl:typeof w.$,rs:document.readyState,k:w.__fmK||0,c:clicked,ifr:ifr,sc:sc.slice(0,300),vp:vp?vp.outerHTML.slice(0,300):''});}" +
            "}catch(e){return 'ERR '+e;}return '';})();"
        var logged = 0
        val resp = app.get(
            pageUrl,
            headers = mapOf("X-Requested-With" to ""),
            interceptor = WebViewResolver(
                re,
                useOkhttp = false,
                script = script,
                scriptCallback = { v ->
                    if (v != null && v != "null" && v.length > 4 && logged < 12) {
                        logged++
                        log("WVE cb $kind " + v.take(900))
                    }
                },
                timeout = 28_000L
            ),
            timeout = 45L
        )
        val u = resp.url
        log("WVE $kind ${u.take(140)}")
        return if (u != pageUrl && re.containsMatchIn(u)) u else null
    }

    // Yayın dosya adı ".../hls/<ad>-<yıl>-<kalite>...-<id>.mp4/..." biçiminde; yıl, film adresindeki yıldan >1 farklıysa yanlış film
    private fun wrongFilm(streamUrl: String, pageYear: Int?): Boolean {
        if (pageYear == null) return false
        val y = Regex("/hls\\d*/[^/]*?-((?:19|20)\\d{2})-", IC).find(streamUrl)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        return kotlin.math.abs(y - pageYear) > 1
    }

    // ---------------- Akış bulma / doğrulama ----------------

    private data class Verified(val ok: Boolean, val deep: Boolean, val headers: Map<String, String>)

    private val wvRegex = Regex(
        """\.m3u8|\.mp4(\?|$)|/(?:master|playlist|index|sublist)[^/?]*\.txt""",
        RegexOption.IGNORE_CASE
    )

    private fun rank(u: String): Int = when {
        u.contains("master", true) -> 0
        u.contains(".m3u8", true) -> 1
        else -> 2
    }

    private fun absUrl(base: String, ref: String): String = when {
        ref.startsWith("http", true) -> ref
        ref.startsWith("//") -> "https:$ref"
        ref.startsWith("/") -> originOf(base) + ref
        else -> base.substringBefore("?").substringBeforeLast('/') + "/" + ref
    }

    // Rapid ve Close CDN'leri Referer/Origin olarak oynatıcı alt alan adını bekliyor
    // (tarayıcıda görülen: rapid.<site> ve closeload.<site>). Adresi doğrudan açınca 403 vermesi bu yüzden.
    private fun knownOrigin(streamUrl: String): String? {
        val host = originOf(streamUrl).substringAfter("://").lowercase()
        val site = mainUrl.substringAfter("://").trimEnd('/').removePrefix("www.")
        return when {
            host.contains("rapidrame") -> "https://rapid.$site"
            host.contains("cdnimages") -> "https://closeload.$site"
            else -> null
        }
    }

    private fun streamHeaderSets(embedBase: String, streamUrl: String): List<Map<String, String>> {
        fun hs(ref: String?, origin: String?): Map<String, String> {
            val m = LinkedHashMap<String, String>()
            m["User-Agent"] = androidUA
            if (ref != null) m["Referer"] = ref
            if (origin != null) m["Origin"] = origin
            return m
        }
        val out = ArrayList<Map<String, String>>()
        val org = originOf(embedBase)
        if (org.isNotBlank()) out.add(hs("$org/", org))
        knownOrigin(streamUrl)?.let { out.add(hs("$it/", it)) }
        out.add(hs(embedBase, null))
        out.add(hs("$mainUrl/", mainUrl))
        val own = originOf(streamUrl)
        if (own.isNotBlank()) out.add(hs("$own/", own))
        out.add(hs(null, null))
        return out.distinct()
    }

    // Ana liste -> alt liste -> ilk parça zincirini aynı header'larla dener.
    // Tarayıcıda 403 veren asıl nokta parçalar (seg/image) olduğu için orası da kontrol edilir.
    private suspend fun deepCheck(startUrl: String, startText: String, h: Map<String, String>): Boolean {
        var curUrl = startUrl
        var curText = startText
        for (i in 0..2) {
            val line = curText.lines().map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return false
            val next = absUrl(curUrl, line)
            if (curText.contains("#EXTINF")) {
                val r = try {
                    app.get(next, headers = h + mapOf("Range" to "bytes=0-2047"), timeout = 8L)
                } catch (e: Exception) {
                    null
                } ?: return false
                val ok = r.code == 200 || r.code == 206
                if (ok) r.text.length
                return ok
            }
            val r = try {
                app.get(next, headers = h, timeout = 8L)
            } catch (e: Exception) {
                null
            } ?: return false
            if (r.code != 200) return false
            val t = r.text
            if (!t.trimStart().startsWith("#EXTM3U")) return false
            curUrl = next
            curText = t
        }
        return false
    }

    private suspend fun verifyUrl(u: String, sets: List<Map<String, String>>): Verified {
        if (isMp4(u)) return Verified(true, true, sets[0])
        var firstOk: Verified? = null
        for (h in sets) {
            val r = try {
                app.get(u, headers = h, timeout = 8L)
            } catch (e: Exception) {
                null
            }
            if (r != null && (r.code == 200 || r.code == 206)) {
                val t = r.text
                if (t.trimStart().startsWith("#EXTM3U")) {
                    if (deepCheck(u, t, h)) return Verified(true, true, h)
                    if (firstOk == null) firstOk = Verified(true, false, h)
                }
            }
        }
        return firstOk ?: Verified(false, false, sets[0])
    }

    // Oynatıcıyı WebView'de gerçekten başlatmayı dener (autoplay engelli olduğundan tıklama gerekebilir)
    private val playScript =
        "(function(){try{" +
            "var v=document.querySelector('video');" +
            "if(v){v.muted=true;var p=v.play();if(p&&p.catch){p.catch(function(){});}}" +
            "var b=document.querySelector('.jw-icon-display,.jw-display-icon-container,.vjs-big-play-button,.plyr__control--overlayed,.play-button,.play,#play,[class*=play]');" +
            "if(b&&b.click){b.click();}" +
            "}catch(e){}return '';})();"

    private suspend fun webViewFind(embed: String, pageUrl: String, base: String, label: String): Found? {
        // Log analizi: WebView embed sayfasını Android'in X-Requested-With: <paket> başlığıyla açınca Cloudflare
        // hata sayfası (cf.errors.css) dönüyor ve 60 sn boşuna bekleniyordu. Başlık boş değerle ezilir (ana sitede de böyle çözüldü).
        val resp = app.get(
            embed,
            referer = pageUrl,
            headers = mapOf("X-Requested-With" to ""),
            interceptor = WebViewResolver(
                wvRegex,
                script = playScript,
                scriptCallback = { },
                timeout = 25_000L
            )
        )
        val u = resp.url
        log("WV $label ${u.take(100)}")
        if (u == embed || badExt.containsMatchIn(u) || !wvRegex.containsMatchIn(u)) return null
        val v = verifyUrl(u, streamHeaderSets(base, u))
        return Found(u, !isMp4(u), v.headers)
    }

    // Log analizi: embed adreslerini (closeload / rapid) WebView'de DOĞRUDAN açınca Cloudflare anında hata sayfası (cf.errors.css)
    // veriyor; OkHttp de 404 alıyor. Tarayıcıda ise embed, film sayfasının İÇİNDE iframe olarak yüklendiği için çalışıyor
    // (Sec-Fetch-Dest: iframe + Referer: film sayfası). Burada aynısı yapılır: film sayfası WebView'de açılır, içine
    // embed adresi iframe olarak eklenir ve iframe'in yaptığı .m3u8/.mp4 istekleri yakalanır.
    private suspend fun webViewFrameFind(embed: String, pageUrl: String, base: String, label: String): Found? {
        val script = "(function(){try{" +
            "if(window.__fmI){return '';}" +
            "if(!document.body||document.title.toLowerCase().indexOf('moment')>=0){return '';}" +
            "window.__fmI=1;" +
            "var f=document.createElement('iframe');" +
            "f.src=" + JSONObject.quote(embed) + ";" +
            "f.setAttribute('allow','autoplay; fullscreen; encrypted-media');" +
            "f.setAttribute('allowfullscreen','true');" +
            "f.style.cssText='position:fixed;left:0;top:0;width:100%;height:100%;border:0;z-index:99999;background:#000';" +
            "document.body.appendChild(f);" +
            "}catch(e){}return '';})();"
        val resp = app.get(
            pageUrl,
            headers = mapOf("X-Requested-With" to ""),
            interceptor = WebViewResolver(
                wvRegex,
                useOkhttp = false,
                script = script,
                scriptCallback = { },
                timeout = 35_000L
            ),
            timeout = 45L
        )
        val u = resp.url
        log("WVF $label ${u.take(100)}")
        if (u == pageUrl || u == embed || badExt.containsMatchIn(u) || !wvRegex.containsMatchIn(u)) return null
        val v = verifyUrl(u, streamHeaderSets(base, u))
        return Found(u, !isMp4(u), v.headers)
    }

    // Düz istek 404/403 alınca embed sayfasının HTML'ini WebView'den (çizilmiş haliyle) alır.
    // X-Requested-With ezilir; Cloudflare doğrulaması varsa sayfa gerçekten açılana kadar beklenir.
    private val wvHtmlScript =
        "(function(){try{" +
            "var d=document;if(!d.documentElement){return '';}" +
            "var h=d.documentElement.outerHTML||'';" +
            "var t=d.title||'';" +
            "if(h.length>2500&&h.indexOf('<script')>=0&&h.indexOf('cf-chl')<0&&h.indexOf('challenge-platform')<0&&!/just a moment|access denied|attention required|404|not found/i.test(t)){" +
            "if(!window.__fmH){window.__fmH=1;setTimeout(function(){try{new Image().src='/__fm_done__?'+Date.now();}catch(e){}},1800);}" +
            "return h;}" +
            "return '';}catch(e){return '';}})();"

    private suspend fun wvHtml(url: String, referer: String): String? {
        val got = AtomicReference<String?>(null)
        try {
            app.get(
                url,
                referer = referer,
                headers = mapOf("X-Requested-With" to ""),
                interceptor = WebViewResolver(
                    Regex("__fm_done__"),
                    useOkhttp = false,
                    script = wvHtmlScript,
                    scriptCallback = { v ->
                        if (v != null && v != "null" && v.length > 10) {
                            val s = try {
                                JSONTokener(v).nextValue() as? String
                            } catch (e: Exception) {
                                null
                            }
                            if (!s.isNullOrBlank()) got.set(s)
                        }
                    },
                    timeout = 25_000L
                ),
                timeout = 40L
            )
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("WVH hata ${e.javaClass.simpleName} ${url.take(60)}")
        }
        var n = 0
        while (got.get() == null && n < 10) {
            Thread.sleep(100)
            n++
        }
        val h = got.get()
        log("WVH len=${h?.length ?: 0} ${url.take(70)}")
        return h
    }

    private suspend fun findStream(embed: String, pageUrl: String, label: String): Found? {
        var base = embed
        var unverified: Found? = null

        val er = try {
            resolveEmbed(embed, pageUrl)
        } catch (e: Exception) {
            log("EM hata $label ${e.message?.take(60)}")
            null
        }
        if (er != null) {
            base = er.base
            val cands = er.urls
                .sortedWith(compareBy<String>({ if (er.strict.contains(it)) 0 else 1 }, { rank(it) }))
                .take(6)
            val verified = cands.amap { u -> u to verifyUrl(u, streamHeaderSets(er.base, u)) }
            verified.forEach { log("V $label ok=${it.second.ok} deep=${it.second.deep} ${it.first.take(90)}") }

            val best = verified.firstOrNull { it.second.deep } ?: verified.firstOrNull { it.second.ok }
            if (best != null) return Found(best.first, !isMp4(best.first), best.second.headers)

            val st = verified.firstOrNull { er.strict.contains(it.first) }
            if (st != null) unverified = Found(st.first, !isMp4(st.first), st.second.headers)
            // Close adresi doğrudan siteden alındı: doğrulama geçmese bile adresi ver, WebView'lerle oyalanma
            if (er.direct && unverified != null) return unverified

            // Doğrulanamayan aday akış değil de başka bir embed sayfası olabilir: bir adım daha içine gir
            val pages = (if (er.direct) emptyList() else verified.filter { !it.second.ok && !isMp4(it.first) && !wvRegex.containsMatchIn(it.first) })
                .map { it.first }.take(2)
            for (pg in pages) {
                val hop = try {
                    resolveEmbed(pg, er.base, 1)
                } catch (e: Exception) {
                    log("EM hop hata $label ${e.message?.take(60)}")
                    null
                } ?: continue
                val hv = hop.urls.take(6).map { u -> u to verifyUrl(u, streamHeaderSets(hop.base, u)) }
                hv.forEach { log("V2 $label ok=${it.second.ok} deep=${it.second.deep} ${it.first.take(90)}") }
                val hb = hv.firstOrNull { it.second.deep } ?: hv.firstOrNull { it.second.ok }
                if (hb != null) return Found(hb.first, !isMp4(hb.first), hb.second.headers)
            }
        }

        if (hardBlocked(embed)) {
            log("EM $label Cloudflare engelli, WebView denemeleri atlandı")
            return unverified
        }
        val wvf = try {
            webViewFrameFind(embed, pageUrl, base, label)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("WVF hata $label ${e.message?.take(60)}")
            null
        }
        if (wvf != null) return wvf

        if (hardBlocked(embed)) return unverified
        val wv = try {
            webViewFind(embed, pageUrl, base, label)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("WV hata $label ${e.message?.take(60)}")
            null
        }
        return wv ?: unverified
    }

    private val skipHosts = Regex(
        "youtube|youtu\\.be|googletagmanager|google-analytics|cloudflare|facebook|twitter|agl005|cvt-s2|fonts\\.g",
        RegexOption.IGNORE_CASE
    )

    private fun extractParts(doc: Document, html: String): List<Pair<String, String>> {
        val map = LinkedHashMap<String, String>() // url -> label

        fun addPart(raw: String, label: String) {
            val u = raw.trim().replace("&amp;", "&").replace("\\/", "/")
            if (!u.startsWith("http")) return
            if (skipHosts.containsMatchIn(u)) return
            if (label.contains("fragman", true)) return
            if (!map.containsKey(u)) map[u] = label.ifBlank { "Kaynak" }
        }

        // Yalnızca açılan sayfanın kendi kaynak düğmeleri alınır (başka film/dizi karışmasın);
        // düğme yoksa sırayla yedeklere bakılır.
        doc.select("a[data-video_url]").forEach { a ->
            addPart(
                a.attr("data-video_url"),
                a.text().replace(Regex("\\s+"), " ").trim()
            )
        }
        if (map.isEmpty()) {
            Regex("data-video_url=\"([^\"]+)\"").findAll(html).forEach { addPart(it.groupValues[1], "Kaynak") }
        }
        if (map.isEmpty()) {
            doc.select("iframe[data-src], iframe[src]").forEach { f ->
                addPart(f.attr("data-src").ifBlank { f.attr("src") }, "Kaynak")
            }
        }

        // Site yapıyı değiştirdiyse (öznitelik adı, kodlama, betik içine taşıma): tüm öznitelik ve betiklerde
        // Close/Rapid gömme adresi aranır (düz, URL-kodlu, base64, ters base64, \/ kaçışlı).
        if (map.isEmpty()) {
            fun hostLabel(u: String): String = when {
                u.contains("closeload", true) -> "Close"
                u.contains("rapid", true) -> "Rapid"
                else -> "Kaynak"
            }
            fun b64(x: String): String? {
                val t = x.trim().replace('-', '+').replace('_', '/')
                if (t.length < 16 || !Regex("^[A-Za-z0-9+/=]+$").matches(t)) return null
                return try {
                    String(android.util.Base64.decode(t, android.util.Base64.DEFAULT), Charsets.UTF_8)
                } catch (e: Exception) {
                    null
                }
            }
            fun variants(v: String): List<String> {
                val out = ArrayList<String>()
                out.add(v)
                try { out.add(java.net.URLDecoder.decode(v, "UTF-8")) } catch (_: Exception) {}
                b64(v)?.let { out.add(it) }
                b64(v.reversed())?.let { out.add(it) }
                return out
            }
            val embedRe = Regex("""https?://[^\s"'<>\\]+""")
            val keyRe = Regex("""/video/embed/[A-Za-z0-9_-]{6,}|/embed-[a-z0-9]{6,}""", IC)
            fun scan(text: String, label: String) {
                for (vv in variants(text)) {
                    val norm = vv.replace("\\/", "/").replace("\\u002F", "/").replace("\\u0026", "&")
                        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#038;", "&")
                        .replace(Regex("""(?<![:A-Za-z])//(?=[A-Za-z0-9.-]+\.[a-z]{2,}/)"""), "https://")
                    embedRe.findAll(norm).forEach { m ->
                        val u = m.value.trimEnd('.', ',', ';', ')')
                        if (keyRe.containsMatchIn(u)) addPart(u, label.ifBlank { hostLabel(u) })
                    }
                }
            }
            doc.allElements.forEach { el ->
                val own = el.ownText().replace(Regex("\\s+"), " ").trim().take(30)
                el.attributes().forEach { at ->
                    if (at.value.length in 12..4000) scan(at.value, own)
                }
            }
            doc.select("script").forEach { sc -> scan(sc.data(), "") }
            if (map.isEmpty()) scan(html, "")
        }

        if (map.isEmpty()) diag(doc, html)

        return map.map { it.value to it.key }.take(6)
    }

    // Kaynak bulunamayınca sayfanın oynatıcı yapısını loga yazar (site değişikliğini görmek için)
    private fun diag(doc: Document, html: String) {
        try {
            log("DIAG başlık=${doc.title().take(60)} script=${doc.select("script").size} iframe=${doc.select("iframe").size} a=${doc.select("a").size} html=${html.length}")
            doc.select("iframe").take(6).forEach { f ->
                log("DIAG iframe " + f.attributes().joinToString(" ") { "${it.key}=${it.value.take(90)}" }.take(300))
            }
            val keyAttr = Regex("video|embed|player|source|kaynak|dual|close|rapid|part|vurl|stream", IC)
            var n = 0
            for (el in doc.allElements) {
                if (n >= 14) break
                if (el.tagName() == "script" || el.tagName() == "html" || el.tagName() == "body") continue
                val hit = el.attributes().any { keyAttr.containsMatchIn(it.key) || (it.key != "href" && it.key != "src" && keyAttr.containsMatchIn(it.value.take(60))) }
                if (hit) {
                    n++
                    log("DIAG el <${el.tagName()}> " + el.attributes().joinToString(" ") { "${it.key}=${it.value.take(70)}" }.take(300) +
                        " text=" + el.ownText().replace(Regex("\\s+"), " ").take(30))
                }
            }
            n = 0
            for (el in doc.allElements) {
                if (n >= 8) break
                val t = el.ownText().trim()
                if (t.length in 3..24 && Regex("dual|close|rapid|kaynak|alternatif|altyaz|dublaj|izle", IC).containsMatchIn(t)) {
                    n++
                    log("DIAG metin <${el.tagName()}> '${t}' " + el.attributes().joinToString(" ") { "${it.key}=${it.value.take(60)}" }.take(240))
                }
            }
            for (sc in doc.select("script")) {
                val d = sc.data()
                if (!d.contains("ucaGonder")) continue
                var i = 0
                var c = 0
                while (i < d.length && c < 7) {
                    log("DIAG uca[$c] " + d.substring(i, (i + 900).coerceAtMost(d.length)).replace(Regex("\\s+"), " "))
                    i += 900
                    c++
                }
                break
            }
            n = 0
            for (m in Regex("closeload|rapid", IC).findAll(html)) {
                if (n >= 10) break
                n++
                val a = (m.range.first - 160).coerceAtLeast(0)
                val b = (m.range.last + 160).coerceAtMost(html.length)
                log("DIAG baglam[$n] " + html.substring(a, b).replace(Regex("\\s+"), " "))
            }
            n = 0
            for (sc in doc.select("script")) {
                if (n >= 8) break
                val d = sc.data()
                val m = Regex("embed|video_url|atob|iframe|ajax|fetch\\(|player|kaynak|closeload|rapid", IC).find(d) ?: continue
                n++
                val from = (m.range.first - 80).coerceAtLeast(0)
                log("DIAG script[${sc.attr("src").take(40)}] ..." + d.substring(from, (from + 260).coerceAtMost(d.length)).replace(Regex("\\s+"), " "))
            }
        } catch (e: Exception) {
            log("DIAG hata ${e.message?.take(60)}")
        }
    }

    // ---------------- Embed çözücü ----------------

    private data class Found(val url: String, val hls: Boolean, val headers: Map<String, String>)

    private data class Embed(val urls: List<String>, val strict: Set<String>, val base: String, val direct: Boolean = false)

    // ---------------- Altyazılar (Close / Rapid) ----------------
    // Gömme sayfasından / Close /kn/ yanıtından / jwplayer ayarından bulunan altyazılar: embed adresi -> (dil, adres)
    private val subCache = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()
    private val closeSubs = java.util.concurrent.ConcurrentHashMap<String, List<Pair<String, String>>>()

    private fun subLang(label: String, url: String): String {
        val t = (label + " " + url.substringAfterLast('/')).lowercase()
        return when {
            label.isNotBlank() && !Regex("^(?:altyaz[ıi]|subtitles?|captions?|track\\s*\\d*)$", IC).matches(label.trim()) -> label.trim()
            Regex("(?:^|[^a-z])(tr|tur|turkish|türkçe|turkce)(?:[^a-z]|$)").containsMatchIn(t) -> "Türkçe"
            Regex("(?:^|[^a-z])(en|eng|english|ingilizce)(?:[^a-z]|$)").containsMatchIn(t) -> "English"
            else -> "Altyazı"
        }
    }

    private fun extractSubs(texts: List<String>, base: String): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>() // url -> dil
        fun add(raw: String, label: String) {
            var u = raw.trim().replace("\\/", "/").replace("&amp;", "&").replace("\\u0026", "&")
            if (u.startsWith("//")) u = "https:$u"
            else if (u.startsWith("/")) u = originOf(base) + u
            if (!u.startsWith("http", true)) return
            if (!Regex("\\.(?:vtt|srt)(?:\\?|#|$)", IC).containsMatchIn(u)) return
            if (!out.containsKey(u)) out[u] = subLang(label, u)
        }
        val fileFirst = Regex("""["']?file["']?\s*:\s*["']([^"']+?\.(?:vtt|srt)[^"']*)["'][^{}]*?["']?label["']?\s*:\s*["']([^"']*)["']""", IC)
        val labelFirst = Regex("""["']?label["']?\s*:\s*["']([^"']*)["'][^{}]*?["']?file["']?\s*:\s*["']([^"']+?\.(?:vtt|srt)[^"']*)["']""", IC)
        val trackTag = Regex("""<track\b[^>]*>""", IC)
        val plain = Regex("""(?:https?:)?//[^\s"'<>\\)]+?\.(?:vtt|srt)(?:\?[^\s"'<>\\)]*)?""", IC)
        for (t0 in texts) {
            val t = t0.replace("\\/", "/").replace("\\u0026", "&")
            fileFirst.findAll(t).forEach { add(it.groupValues[1], it.groupValues[2]) }
            labelFirst.findAll(t).forEach { add(it.groupValues[2], it.groupValues[1]) }
            trackTag.findAll(t).forEach { tg ->
                val src = Regex("""src=["']([^"']+)["']""", IC).find(tg.value)?.groupValues?.get(1)
                val lb = Regex("""label=["']([^"']*)["']""", IC).find(tg.value)?.groupValues?.get(1)
                    ?: Regex("""srclang=["']([^"']*)["']""", IC).find(tg.value)?.groupValues?.get(1).orEmpty()
                if (src != null) add(src, lb)
            }
            plain.findAll(t).forEach { add(it.value, "") }
        }
        return out.map { it.value to it.key }
    }

    private fun embedHeaders(ref: String): Map<String, String> = mapOf(
        "User-Agent" to androidUA,
        "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.7",
        "Referer" to ref
    )

    // Gerçek mobil Chrome'un iframe içinde embed isterken gönderdiği başlıklar (Sec-Fetch-Dest: iframe, cross-site)
    private fun browserEmbedHeaders(ref: String): Map<String, String> = mapOf(
        "User-Agent" to uaSiteMobile,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.7",
        "Referer" to ref,
        "sec-ch-ua" to "\"Chromium\";v=\"146\", \"Not-A.Brand\";v=\"24\", \"Google Chrome\";v=\"146\"",
        "sec-ch-ua-mobile" to "?1",
        "sec-ch-ua-platform" to "\"Android\"",
        "Upgrade-Insecure-Requests" to "1",
        "Sec-Fetch-Dest" to "iframe",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "cross-site"
    )

    // ---- Cloudflare çerezi: filmmakinesi.to altındaki alt alan adları (rapid., closeload.) aynı cf_clearance çerezini paylaşır ----
    // Log analizi: Rapid sayfası düz istekte Cloudflare 403 veriyor. Tarayıcıda ise filmmakinesi.to'da çözülen cf_clearance çerezi
    // rapid.filmmakinesi.to'ya da gidiyor. WebView'in çerezi + aynı User-Agent ile istek atınca doğrulama geçiliyor.
    @Volatile
    private var wvUa: String? = null
    private val cfCookieOrigins = Collections.synchronizedSet(HashSet<String>())

    private fun siteHostName(): String = mainUrl.substringAfter("://").trimEnd('/').removePrefix("www.")

    private fun isSiteHost(u: String): Boolean {
        val h = originOf(u).substringAfter("://").substringBefore(":").lowercase()
        val site = siteHostName()
        return h == site || h.endsWith(".$site")
    }

    private fun wvUserAgent(): String? = wvUa ?: try {
        appContext()?.let { android.webkit.WebSettings.getDefaultUserAgent(it) }
    } catch (e: Throwable) {
        null
    }

    private fun siteCookieHeaders(url: String, headers: Map<String, String>): Map<String, String>? {
        val ck = try {
            android.webkit.CookieManager.getInstance().getCookie(url)
        } catch (e: Throwable) {
            null
        }
        if (ck.isNullOrBlank()) {
            log("EM çerez yok ${originOf(url)}")
            return null
        }
        val h = LinkedHashMap<String, String>()
        headers.forEach { (k, v) -> if (!k.startsWith("sec-ch-ua", true) && !k.equals("Cookie", true)) h[k] = v }
        wvUserAgent()?.let { h["User-Agent"] = it }
        h["Cookie"] = ck
        log("EM çerezli deneme ${originOf(url)} cf=${ck.contains("cf_clearance")} ua=${(h["User-Agent"] ?: "").takeLast(30)}")
        return h
    }

    private suspend fun fetchEmbed(url: String, headers: Map<String, String>, tag: String, allowCf: Boolean = true): NiceResponse? {
        var r = try {
            app.get(url, headers = headers, timeout = 10L)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("EM hata $tag ${e.message?.take(60)}")
            null
        }
        fun cfPage(x: NiceResponse?): Boolean =
            x != null && x.code != 200 && Regex("challenge-platform|Just a moment|cf-chl|cf\\.errors", IC).containsMatchIn(x.text)
        val site = isSiteHost(url)
        if (site && r != null && (r.code == 403 || r.code == 503 || cfPage(r))) {
            val h2 = siteCookieHeaders(url, headers)
            if (h2 != null) {
                val r2 = try {
                    app.get(url, headers = h2, timeout = 10L)
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("EM çerezli hata $tag ${e.message?.take(60)}")
                    null
                }
                log("EM $tag çerezli kod=${r2?.code} len=${r2?.text?.length}")
                if (r2 != null) {
                    if (r2.code == 200) {
                        cfCookieOrigins.add(originOf(url))
                        return r2
                    }
                    r = r2
                }
            }
        }
        // CloudflareKiller bu alt alan adlarında çerez oluşturamıyor (hata sayfası) ve 60 sn bekletiyordu: site alt alanlarında atlanır
        if (allowCf && !site && r != null && (r.code == 403 || r.code == 503 || cfPage(r))) {
            r = try {
                cfGet(url, headers)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("EM cf hata $tag ${e.message?.take(60)}")
                r
            }
        }
        if (r != null && r.code != 200) {
            log("EM $tag kod=${r.code} len=${r.text.length} server=${r.headers["server"]} ray=${r.headers["cf-ray"]} mit=${r.headers["cf-mitigated"]} ${url.take(60)}")
        }
        return r
    }

    // ---------- Gerçek WebView'de oynatıcı betiğini çalıştır ----------
    private fun appContext(): android.content.Context? = try {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? android.content.Context
    } catch (e: Throwable) {
        null
    }

    // jwplayer / Hls / video.src çağrılarını yakalayan sahte nesneler (harici betikler engellendiği için gerekli)
    private val jsStub = """<script>(function(){var o2;
function mk(){var b=function(){return o2};return new Proxy(b,{get:function(t,k){
if(k==='setup'){return function(c){try{window.__cfg=JSON.stringify(c)}catch(e){window.__cfg='ERR'}return o2}}
if(typeof k==='symbol'||k==='then'){return undefined}
return function(){return o2}},apply:function(){return o2}})}
o2=mk();
window.jwplayer=function(){return o2};
window['$']=window.jQuery=function(){return o2};
window.Hls=function(){this.loadSource=function(u){window.__u=u};this.attachMedia=function(){};this.on=function(){};this.startLoad=function(){};this.destroy=function(){}};
window.Hls.isSupported=function(){return true};window.Hls.Events={};
try{Object.defineProperty(HTMLMediaElement.prototype,'src',{set:function(v){window.__u=v},get:function(){return ''}});}catch(e){}
})();</script>"""

    private fun jsStream(html: String, baseUrl: String, waitMs: Long = 9_000L, subsOut: MutableList<Pair<String, String>>? = null): String? {
        val ctx = appContext()
        if (ctx == null) {
            log("JS: context yok")
            return null
        }
        val res = AtomicReference<String?>(null)
        val hit = AtomicReference<String?>(null)
        val holder = AtomicReference<android.webkit.WebView?>(null)
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val hm = Regex("<head[^>]*>", IC).find(html)
        val page = if (hm != null) html.substring(0, hm.range.last + 1) + jsStub + html.substring(hm.range.last + 1) else jsStub + html
        handler.post {
            try {
                val w = android.webkit.WebView(ctx)
                holder.set(w)
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = uaSiteMobile
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: android.webkit.WebView?,
                        request: android.webkit.WebResourceRequest?
                    ): android.webkit.WebResourceResponse? {
                        val u = request?.url?.toString().orEmpty()
                        if (u.startsWith("http") && wvRegex.containsMatchIn(u) && !badExt.containsMatchIn(u)) hit.set(u)
                        // Ağa hiçbir şey gönderme (Cloudflare'e takılmasın); yalnızca satır içi betikler çalışsın
                        return android.webkit.WebResourceResponse("text/plain", "utf-8", java.io.ByteArrayInputStream(ByteArray(0)))
                    }
                }
                w.loadDataWithBaseURL(baseUrl, page, "text/html", "utf-8", null)
            } catch (e: Throwable) {
                log("JS WebView hata ${e.javaClass.simpleName} ${e.message?.take(60)}")
            }
        }
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end && res.get() == null && hit.get() == null) {
            Thread.sleep(400)
            handler.post {
                try {
                    holder.get()?.evaluateJavascript("(function(){return window.__cfg||window.__u||''})()") { v ->
                        if (v != null && v != "null" && v != "\"\"") res.set(v)
                    }
                } catch (_: Throwable) {
                }
            }
            Thread.sleep(150)
        }
        handler.post {
            try {
                holder.get()?.stopLoading()
                holder.get()?.destroy()
            } catch (_: Throwable) {
            }
        }
        val raw = res.get()
        if (raw != null) {
            var str = ""
            try {
                str = (JSONTokener(raw).nextValue() as? String).orEmpty()
            } catch (e: Exception) {
            }
            log("JS sonuç: " + str.take(260))
            if (subsOut != null) subsOut.addAll(extractSubs(listOf(str), baseUrl))
            val f = Regex("\"file\"\\s*:\\s*\"(https?:[^\"]+)\"").findAll(str)
                .map { it.groupValues[1].replace("\\/", "/") }
                .firstOrNull { !badExt.containsMatchIn(it) }
            if (f != null) return f
            if (str.startsWith("http") && !badExt.containsMatchIn(str)) return str
        }
        val h = hit.get()
        if (h != null) {
            log("JS ağ isteği yakalandı: " + h.take(110))
            return h
        }
        log("JS: sonuç yok")
        return null
    }

    // ---- Sert Cloudflare engeli (IP engeli, "Access denied" sayfası): çözücü/WebView ile aşılamaz, boşuna beklenmez ----
    private val hardBlockUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun hardBlocked(url: String): Boolean =
        System.currentTimeMillis() < (hardBlockUntil[originOf(url)] ?: 0L)

    // Cloudflare hata sayfasından hata kodunu / başlığı / kısa metni çıkarır (logcat teşhisi için)
    private fun cfErrInfo(t: String): String {
        val code = Regex("error code:?\\s*(\\d{3,4})|Error\\s+(\\d{4})", IC).find(t)
            ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: "?"
        val title = Regex("<title>([^<]{0,80})</title>", IC).find(t)?.groupValues?.get(1)?.trim() ?: ""
        val txt = t.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim().take(220)
        return "kod=$code başlık='$title' metin='$txt'"
    }

    // Rapid sayfası bazı başlık takımlarıyla Cloudflare hata sayfası (403) veriyor; sırayla başka takımlar denenir.
    // Her deneme kısa sürelidir, ilk 200 yanıtta durulur. Dönüş: (yanıt, kullanılan başlıklar) ya da null.
    private suspend fun rapidFallbacks(embedUrl: String, pageUrl: String): Pair<NiceResponse, Map<String, String>>? {
        val path = embedUrl.replace(Regex("^https?://[^/]+"), "")
        val variants = ArrayList<Triple<String, String, Map<String, String>>>()
        variants.add(Triple("R1", embedUrl, mapOf(
            "User-Agent" to desktopUA,
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.7",
            "Referer" to pageUrl,
            "Origin" to mainUrl,
            "Sec-Fetch-Dest" to "iframe", "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Site" to "same-site"
        )))
        variants.add(Triple("R2", embedUrl, mapOf(
            "User-Agent" to androidUA,
            "Accept" to "*/*",
            "Accept-Language" to "tr-TR,tr;q=0.9"
        )))
        variants.add(Triple("R3", embedUrl, mapOf(
            "User-Agent" to uaSiteMobile,
            "Accept" to "text/html,*/*;q=0.8",
            "Referer" to "$mainUrl/",
            "Sec-Fetch-Dest" to "iframe", "Sec-Fetch-Mode" to "navigate", "Sec-Fetch-Site" to "same-site"
        )))
        if (!embedUrl.contains("rapidrame", true)) {
            variants.add(Triple("R4", "https://rapidrame.com$path", embedHeaders(pageUrl)))
        }
        for ((tag, u, h) in variants) {
            val r = try {
                app.get(u, headers = h, timeout = 8L)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                log("EM $tag hata ${e.message?.take(50)}")
                continue
            }
            log("EM $tag kod=${r.code} len=${r.text.length} ${u.take(50)}")
            if (r.code == 200 && r.text.length > 3000 && !Regex("Sorry, you have been blocked|Attention Required|<title>Just a moment", IC).containsMatchIn(r.text)) {
                return r to h
            }
        }
        return null
    }

    private fun isHardBlock(r: NiceResponse?): Boolean {
        if (r == null || r.code != 403) return false
        val t = r.text
        if (Regex("challenge-platform|Just a moment|cf-chl", IC).containsMatchIn(t)) return false
        return Regex("cf\\.errors|cf-error-details|Access denied|error code: 10\\d\\d|Attention Required", IC).containsMatchIn(t)
    }

    // ---- Close (closeload) çözücü ----
    // Log analizi: Close artık yayın adresini sayfada saklamıyor; sayfadaki betik /video/embed/<id>/kn/ adresine
    // POST atıyor (hash, s=g, n, j, p, d) ve gelen onaltılık yanıtı knC ile çözüyor. Eski WebView yöntemi
    // ağı kapattığı için bu istek hiç gitmiyordu (file:"" kalıyordu). Burada aynı işlem doğrudan yapılır.
    private fun fnv3(str: String): String {
        var h = 2166136261L
        for (r in 0 until 3) {
            for (ch in str) {
                h = (h xor ch.code.toLong()) and 0xFFFFFFFFL
                h = (h * 16777619L) and 0xFFFFFFFFL
            }
        }
        return ("0000000" + h.toString(16)).takeLast(8)
    }

    private fun closeKnC(x: String, n: String, p: String): String {
        val sb = StringBuilder()
        var ks = ""
        var i = 0
        while (i + 1 < x.length) {
            if (i % 8 == 0) ks = fnv3(n + "|" + (i / 8) + "|" + p)
            val a = x.substring(i, i + 2).toInt(16)
            val b = ks.substring(i % 8, i % 8 + 2).toInt(16)
            sb.append((a xor b).toChar())
            i += 2
        }
        return sb.toString()
    }

    private suspend fun closeSolve(
        html: String,
        finalUrl: String,
        blobs: List<String>,
        hdr: Map<String, String>,
        cookies: Map<String, String>
    ): String? {
        // Close: "/video/embed/<id>/kn/"  |  Rapid: "/embed-<id>/kn/" (u="..." değişkeninde)
        val kn = Regex("""["'](/[^"'\s]*/kn/)["']""").find(html)?.groupValues?.get(1) ?: return null
        val nj = Regex("""var\s+n\s*=\s*"([0-9a-fA-F]+)"\s*,\s*j\s*=\s*"([0-9a-fA-F]+)"""").find(html) ?: return null
        val n = nj.groupValues[1]
        val j = nj.groupValues[2]
        // Close: hash:"..."  |  Rapid: ...,h="..." (ajax data: {hash:h})
        val hash = Regex("""hash\s*:\s*"([0-9a-fA-F]+)"""").find(html)?.groupValues?.get(1)
            ?: Regex("""[,\s]h\s*=\s*"([0-9a-fA-F]{16,})"""").find(html)?.groupValues?.get(1)
            ?: return null
        var k = "112775bdddff5b3d"
        for (b in blobs) {
            val m = Regex("""var\s+k\s*=\s*"([0-9a-zA-Z]+)"\s*;\s*function\s+f\s*\(""").find(b)
            if (m != null) {
                k = m.groupValues[1]
                break
            }
        }
        // knF(n): ortam parmak izi gerçek tarayıcıda hep aynı: [object Window]|[object HTMLDocument]|function
        val p = fnv3(n + "|" + k + "|[object Window]|[object HTMLDocument]|function")
        val origin = originOf(finalUrl)
        val h = LinkedHashMap<String, String>()
        val cfSite = cfCookieOrigins.contains(origin)
        h["User-Agent"] = (if (cfSite) wvUserAgent() else null) ?: hdr["User-Agent"] ?: uaSiteMobile
        h["Accept"] = "text/plain, */*; q=0.01"
        h["Accept-Language"] = "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"
        h["Origin"] = origin
        h["Referer"] = finalUrl
        h["X-Requested-With"] = "XMLHttpRequest"
        h["Sec-Fetch-Dest"] = "empty"
        h["Sec-Fetch-Mode"] = "cors"
        h["Sec-Fetch-Site"] = "same-origin"
        if (!cfSite) {
            hdr["sec-ch-ua"]?.let { h["sec-ch-ua"] = it }
            hdr["sec-ch-ua-mobile"]?.let { h["sec-ch-ua-mobile"] = it }
            hdr["sec-ch-ua-platform"]?.let { h["sec-ch-ua-platform"] = it }
        }
        // Gerçek tarayıcıda sayfa yüklenip betikler çalıştıktan sonra istek gider; anında gelen istek bot sayılabilir
        Thread.sleep(900)
        log("CLOSE çerez=${cookies.keys.joinToString(",")} n=${n.take(8)}")
        // WebView'deki (Cloudflare doğrulaması dahil) çerezler + embed isteğinden gelen oturum çerezi
        val ck = LinkedHashMap<String, String>()
        try {
            android.webkit.CookieManager.getInstance().getCookie(origin)?.split(";")?.forEach {
                val i = it.indexOf('=')
                if (i > 0) ck[it.substring(0, i).trim()] = it.substring(i + 1).trim()
            }
        } catch (_: Throwable) {
        }
        ck.putAll(cookies)
        val resp = try {
            app.post(
                origin + kn,
                headers = h,
                cookies = ck,
                data = mapOf("hash" to hash, "s" to "g", "n" to n, "j" to j, "p" to p, "d" to "1"),
                timeout = 15L
            )
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("CLOSE POST hata ${e.message?.take(60)}")
            return null
        }
        val hex = resp.text.replace(Regex("[^0-9a-f]"), "")
        log("CLOSE POST kod=${resp.code} hex=${hex.length}")
        if (resp.code != 200 || hex.length < 16) {
            log("CLOSE gövde: " + resp.text.take(120).replace(Regex("\\s+"), " "))
            return null
        }
        val dec = closeKnC(hex, n, p)
        log("CLOSE ek satırlar: " + dec.substringAfter('\n', "").take(200).replace(Regex("\\s+"), " "))
        closeSubs[finalUrl] = extractSubs(listOf(dec), finalUrl)
        val a = dec.substringBefore('\n').trim()
        if (!a.startsWith("http", true)) {
            log("CLOSE çözüm geçersiz: " + a.take(60))
            return null
        }
        // Betik (knKur) adresin sonuna ortam bit maskesini ekler: tarayıcıda 255
        // o=255 yalnızca Close'ta eklenir; Rapid adresi (t=,s=,e=,f=,srv=,n=,p1=,p2=) olduğu gibi kullanılır
        val full = if (!kn.startsWith("/video/embed/") || Regex("[?&]o=\\d+").containsMatchIn(a)) a
        else a + (if (a.contains("?")) "&o=255" else "?o=255")
        log("CLOSE adres bulundu ${full.take(140)}")
        return full
    }

    private suspend fun resolveEmbed(embedUrl: String, pageUrl: String, depth: Int = 0): Embed? {
        if (hardBlocked(embedUrl)) {
            log("EM sert engel aktif, atlandı ${embedUrl.take(60)}")
            return null
        }
        val refs = listOf(pageUrl, "$mainUrl/").distinct()
        var wvTried = false // WebView yedeği çağrı başına yalnızca bir kez (her referer için 25 sn beklenmesin)
        for (rf in refs) {
            // Log analizi: Rapid sayfası eski (sade) başlıklarla düz istekte 200 veriyor, tarayıcı başlıklarıyla Cloudflare 403 + 25 sn çözücü bekleme;
            // Close sayfası tersine tarayıcı (iframe) başlıklarıyla 200 veriyor, sade başlıklarla 404. Bu yüzden sıra siteye göre seçilir.
            val rapidHost = originOf(embedUrl).contains("rapid", true)
            val hA = if (rapidHost) embedHeaders(rf) else browserEmbedHeaders(rf)
            val hB = if (rapidHost) browserEmbedHeaders(rf) else embedHeaders(rf)
            var hUsed = hA
            var r = fetchEmbed(embedUrl, hA, "A", false)
            if (r == null || r.code != 200) {
                val r2 = fetchEmbed(embedUrl, hB, "B", false)
                if (r2 != null && (r2.code == 200 || r == null)) {
                    r = r2
                    hUsed = hB
                }
            }
            if (rapidHost && r != null && r.code == 403) {
                log("EM RAPID engel: " + cfErrInfo(r.text))
                val fb = rapidFallbacks(embedUrl, rf)
                if (fb != null) {
                    r = fb.first
                    hUsed = fb.second
                    log("EM RAPID yedekle açıldı len=${r.text.length}")
                }
            }
            if (isHardBlock(r)) {
                // IP engeli: çözücü (30 sn) ve WebView (60 sn) denemek boşuna; bir süre bu adrese hiç gidilmez
                hardBlockUntil[originOf(embedUrl)] = System.currentTimeMillis() + 5L * 60 * 1000
                log("EM sert Cloudflare engeli (403) ${embedUrl.take(60)} " + cfErrInfo(r?.text ?: ""))
                return null
            }
            if (r == null || r.code != 200) {
                val r3 = fetchEmbed(embedUrl, hB, "CF", true)
                if (r3 != null) {
                    r = r3
                    hUsed = hB
                }
            }

            var html: String
            var finalUrl: String
            if (r != null && r.code == 200 && r.text.isNotBlank()) {
                html = r.text
                finalUrl = r.url.ifBlank { embedUrl }
            } else {
                log("EM kod=${r?.code} ${embedUrl.take(70)}")
                if (r != null) log("EM gövde: " + r.text.take(220).replace(Regex("\\s+"), " "))
                // Düz istek (OkHttp) Cloudflare/uygulama filtresine takılıyor: sayfayı WebView'den (X-Requested-With ezilmiş) al
                if (wvTried) continue
                wvTried = true
                val w = try {
                    wvHtml(embedUrl, rf)
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("EM wv hata ${e.message?.take(60)}")
                    null
                }
                if (w.isNullOrBlank()) continue
                html = w
                finalUrl = embedUrl
                log("EM WV ile alındı len=${html.length} ${embedUrl.take(60)}")
            }

            val blobsAll = FmDecoder.collectBlobs(html)
            val pageSubs = extractSubs(blobsAll + html, finalUrl)
            if (pageSubs.isNotEmpty()) {
                subCache[embedUrl] = pageSubs
                log("ALTYAZI sayfada ${pageSubs.size} adet")
            }
            // Log analizi: Rapid sayfasındaki asıl adres her yüklemede değişen (rastgele isimli, tuzlu, karıştırmalı) bir JS ile
            // çözülüyor; Close sayfasındaki sabit görünen master.txt ise sahte (404). Bu betikleri gerçek bir WebView'de çalıştırıp
            // jwplayer.setup'a verilen ayarı yakalıyoruz.
            // Close: yayın adresi /kn/ isteğiyle alınır (WebView gerekmez, ~1 sn)
            if (html.contains("/kn/") && html.contains("knKur")) {
                val cu = try {
                    closeSolve(html, finalUrl, blobsAll, hUsed, r?.cookies ?: emptyMap())
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    log("CLOSE hata ${e.javaClass.simpleName} ${e.message?.take(60)}")
                    null
                }
                if (cu != null) {
                    val cs = closeSubs[finalUrl].orEmpty()
                    if (cs.isNotEmpty()) {
                        subCache[embedUrl] = (subCache[embedUrl].orEmpty() + cs).distinctBy { it.second }
                        log("ALTYAZI Close /kn/ ${cs.size} adet")
                    }
                    return Embed(listOf(cu), setOf(cu), finalUrl, true)
                }
            }

            val jsSubs = ArrayList<Pair<String, String>>()
            val js = try {
                jsStream(html, finalUrl, subsOut = jsSubs)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Throwable) {
                log("JS hata ${e.javaClass.simpleName} ${e.message?.take(60)}")
                null
            }
            if (jsSubs.isNotEmpty()) {
                subCache[embedUrl] = (subCache[embedUrl].orEmpty() + jsSubs).distinctBy { it.second }
                log("ALTYAZI jwplayer ayarında ${jsSubs.size} adet")
            }
            if (js != null) {
                log("EM JS ile bulundu ${js.take(110)}")
                return Embed(listOf(js), setOf(js), finalUrl)
            }

            // Yeni çözücü: p.a.c.k.e.r, atob, dc_xxx([...]), av("..."), iç içe base64
            val blobs = blobsAll
            val c = FmDecoder.candFrom(blobs)
            val urls = LinkedHashSet<String>()
            val strict = LinkedHashSet<String>(c.strict)
            val ld = Regex("\"contentUrl\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.get(1)?.replace("\\/", "/")
            if (ld != null && ld.startsWith("http", true) && !badExt.containsMatchIn(ld)) {
                urls.add(ld)
                strict.add(ld)
            }
            urls.addAll(c.urls)

            // Eski çözücü yedek olarak kalsın
            if (urls.isEmpty()) {
                try {
                    extractEmbed(html, originOf(finalUrl), unpackAll(html))?.let { urls.add(it.first) }
                } catch (_: Exception) {
                }
            }
            log("EM len=${html.length} blob=${blobs.size} url=${urls.size} strict=${strict.size} final=${finalUrl.take(60)}")
            run {
                val ix = html.indexOf("closeload", ignoreCase = true)
                if (ix >= 0) log("EM ipucu: " + html.substring(maxOf(0, ix - 160), minOf(html.length, ix + 200)).replace(Regex("\\s+"), " "))
                Regex("<iframe[^>]*>", IC).find(html)?.let { log("EM iframe: " + it.value.take(200)) }
                log("EM başlık: " + (Jsoup.parse(html).title().take(80)))
                try {
                    var k = 0
                    for (sc in Jsoup.parse(html).select("script:not([src])")) {
                        val d = sc.data()
                        if (d.length < 200) continue
                        if (d.contains("olc()") || d.contains("devtoolsDetector") || d.startsWith("Date.now||") || d.contains("__CF\$cv\$params")) continue
                        k++
                        if (k > 6) break
                        log("EM script#$k len=${d.length}")
                        var o = 0
                        while (o < d.length && o < 7000) {
                            log("EM s$k[$o]: " + d.substring(o, minOf(d.length, o + 1800)).replace(Regex("\\s+"), " "))
                            o += 1800
                        }
                    }
                } catch (_: Exception) {
                }
            }
            if (urls.isNotEmpty()) return Embed(urls.toList(), strict, finalUrl)

            val inner = Jsoup.parse(html).selectFirst("iframe[data-src], iframe[src]")
            if (inner != null && depth < 1) {
                val raw = inner.attr("data-src").ifBlank { inner.attr("src") }
                if (raw.startsWith("http") || raw.startsWith("//")) {
                    val iu = if (raw.startsWith("//")) "https:$raw" else raw
                    val rr = resolveEmbed(iu, finalUrl, depth + 1)
                    if (rr != null) return rr
                }
            }
        }
        return null
    }

    private val badExt =
        Regex("""\.(vtt|srt|jpg|jpeg|png|webp|gif|css|js|ico|svg)(\?|$)""", RegexOption.IGNORE_CASE)
    private val cdnHost = Regex(
        """^https?://[^/]*(?:\.shop|pictabox\.[a-z]+|rapidrame\.[a-z]+|cdnimages?\d*\.[a-z]+|cdnimgs?\d*\.[a-z]+|static\d+\.[a-z]+)(?:[/:?]|$)""",
        RegexOption.IGNORE_CASE
    )
    private val b64Chars = Regex("^[A-Za-z0-9+/=_\\-]+$")
    private val httpStart = Regex("https?://[A-Za-z0-9]")

    private fun originOf(u: String) = Regex("^https?://[^/]+").find(u)?.value ?: ""

    private fun subHeaders(embed: String): Map<String, String> = mapOf(
        "User-Agent" to androidUA,
        "Referer" to embed,
        "Origin" to originOf(embed),
        "Accept" to "*/*",
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.7"
    )

    private fun isMp4(u: String) =
        Regex("\\.mp4(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(u)

    /** (url, hls?) */
    private fun extractEmbed(html: String, origin: String, texts: List<String>): Pair<String, Boolean>? {
        Regex("<(?:source|video)[^>]*\\ssrc=[\"'](https?://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.let {
                val u = it.groupValues[1].replace("&amp;", "&")
                if (!badExt.containsMatchIn(u)) return u to !isMp4(u)
            }

        for (t in texts) {
            Regex("\"contentUrl\"\\s*:\\s*\"([^\"]+)\"").find(t)?.let {
                val v = hexUnescape(it.groupValues[1])
                if (v.startsWith("http") && !badExt.containsMatchIn(v)) return v to !isMp4(v)
            }

            Regex("av\\(\\s*['\"]([^'\"]+)['\"]\\s*\\)").find(t)?.let {
                try {
                    val d = decodeSecret(it.groupValues[1])
                    findStreamUrl(d)?.let { f -> return f }
                    if (Regex("^https?://\\S+$").matches(d)) return d to true
                } catch (_: Exception) {}
            }

            for (m in Regex("\"?file\"?\\s*:\\s*\"([^\"]+)\"").findAll(t)) {
                val v = hexUnescape(m.groupValues[1])
                if (v.startsWith("http") && !badExt.containsMatchIn(v)) return v to !isMp4(v)
            }

            findStreamUrl(t)?.let { return it }

            Regex("[\"'](/[^\"'\\s]+\\.m3u8[^\"'\\s]*)[\"']").find(hexUnescape(t))?.let {
                return (origin + it.groupValues[1]) to true
            }
        }

        return try { bruteFindStream(texts) } catch (_: Exception) { null }
    }

    private fun findStreamUrl(text0: String): Pair<String, Boolean>? {
        val text = hexUnescape(text0).replace("&amp;", "&")
        val urls = Regex("""https?://[^\s"'<>\\]+""").findAll(text).map { it.value }.toList()

        val m3u8 = urls.filter { it.contains(".m3u8", true) && !badExt.containsMatchIn(it) }
        if (m3u8.isNotEmpty()) {
            val best = m3u8.firstOrNull { it.contains("master", true) } ?: m3u8.first()
            return best to true
        }
        urls.firstOrNull { cdnHost.containsMatchIn(it) && !badExt.containsMatchIn(it) }
            ?.let { return it to true }

        Regex("""file\s*["']?\s*:\s*["']([^"']+\.mp4[^"']*)["']""").find(text)?.let {
            return it.groupValues[1] to false
        }
        return null
    }

    // ---------------- Yedek (brute-force) çözücü ----------------

    private fun bruteFindStream(texts: List<String>): Pair<String, Boolean>? {
        val cands = ArrayList<String>()
        val re = Regex("""["']([A-Za-z0-9+/=_\-]{30,6000})["']""")
        for (t in texts) for (m in re.findAll(t)) {
            if (!cands.contains(m.groupValues[1])) cands.add(m.groupValues[1])
        }
        cands.sortByDescending { it.length }
        for (c in cands.take(8)) {
            val d = tryDecodeString(c)
            if (d.isNotEmpty()) {
                findStreamUrl(d)?.let { return it }
                val u = Regex("""https?://[^\s"'<>\\]+""").find(d)?.value
                if (u != null && !badExt.containsMatchIn(u)) return u to !isMp4(u)
            }
        }
        return null
    }

    private fun tryDecodeString(str: String): String {
        val variants = listOf(str, str.reversed(), rot13(str), rot13(str).reversed())
        for (v in variants) {
            val bytes = b64(v)
            if (bytes.size < 12) continue
            val plain = latin1(bytes)
            if (httpStart.containsMatchIn(plain)) return plain
            val inner0 = latin1(b64(plain))
            if (httpStart.containsMatchIn(inner0)) return inner0

            for (a in 0..5) for (b in 0..5) for (c in 0..5) {
                if (a == 0 && b == 0 && c == 0) continue
                val off = intArrayOf(a, b, c)
                val n = minOf(bytes.size, 48)
                val pre = String(ByteArray(n) { i -> (bytes[i] - off[i % 3]).toByte() }, Charsets.ISO_8859_1)
                if (!httpStart.containsMatchIn(pre) && !b64Chars.matches(pre)) continue
                val s2 = String(ByteArray(bytes.size) { i -> (bytes[i] - off[i % 3]).toByte() }, Charsets.ISO_8859_1)
                if (httpStart.containsMatchIn(s2)) return s2
                if (b64Chars.matches(s2)) {
                    val s3 = latin1(b64(s2))
                    if (httpStart.containsMatchIn(s3)) return s3
                }
            }
        }
        return ""
    }

    // ---------------- Yardımcılar ----------------

    private fun b64(s: String): ByteArray {
        var x = s.replace('-', '+').replace('_', '/').replace(Regex("[^A-Za-z0-9+/]"), "")
        if (x.length % 4 == 1) x = x.dropLast(1)
        while (x.length % 4 != 0) x += "="
        return try { Base64.decode(x, Base64.DEFAULT) } catch (e: Exception) { ByteArray(0) }
    }

    private fun latin1(b: ByteArray) = String(b, Charsets.ISO_8859_1)

    private fun rot13(s: String): String = s.map { c ->
        when (c) {
            in 'a'..'z' -> 'a' + (c - 'a' + 13) % 26
            in 'A'..'Z' -> 'A' + (c - 'A' + 13) % 26
            else -> c
        }
    }.joinToString("")

    // RapidVid: ters çevir -> b64 -> "K9L" anahtarı ile kaydır -> b64
    private fun decodeSecret(input: String): String {
        val bytes = b64(input.reversed())
        val key = "K9L"
        val out = ByteArray(bytes.size) { i ->
            val off = (key[i % key.length].code % 5) + 1
            (bytes[i] - off).toByte()
        }
        val inner = latin1(out)
        if (Regex("https?://").containsMatchIn(inner)) return inner
        return latin1(b64(inner))
    }

    private fun hexUnescape(s: String): String {
        return s
            .let { Regex("""\\x([0-9a-fA-F]{2})""").replace(it) { m -> m.groupValues[1].toInt(16).toChar().toString() } }
            .let { Regex("""\\u([0-9a-fA-F]{4})""").replace(it) { m -> m.groupValues[1].toInt(16).toChar().toString() } }
            .replace("\\/", "/")
    }

    private fun unpackAll(text: String): List<String> {
        val list = arrayListOf(text)
        var cur = text
        repeat(3) {
            val u = try { getAndUnpack(cur) } catch (e: Exception) { "" }
            if (u.isBlank() || u == cur) return list
            list.add(u)
            cur = u
        }
        return list
    }
}

// ================= Çözücü (Rapid / Close gizleme katmanları) =================
private data class FmCand(val urls: List<String>, val strict: Set<String>)

private object FmDecoder {
    private val IC = RegexOption.IGNORE_CASE
    private const val B64CH = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private fun unesc(s: String): String {
        var t = s.replace("\\/", "/")
        t = Regex("""\\u([0-9a-fA-F]{4})""").replace(t) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        t = Regex("""\\x([0-9a-fA-F]{2})""").replace(t) {
            it.groupValues[1].toInt(16).toChar().toString()
        }
        return t.replace("&amp;", "&")
    }

    // ---------- p.a.c.k.e.r ----------
    private val packedRe = Regex(
        """\}\('((?:[^'\\]|\\.)*)',\s*(\d+),\s*(\d+),\s*'((?:[^'\\]|\\.)*)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL
    )
    private val packedRe2 = Regex(
        """\}\("((?:[^"\\]|\\.)*)",\s*(\d+),\s*(\d+),\s*"((?:[^"\\]|\\.)*)"\.split\("\|"\)""",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun unpackWith(re: Regex, q: String, src: String, out: MutableList<String>) {
        for (m in re.findAll(src)) {
            try {
                val payload = m.groupValues[1].replace("\\" + q, q).replace("\\\\", "\\")
                val radix = m.groupValues[2].toInt()
                val count = m.groupValues[3].toInt()
                val dict = m.groupValues[4].split("|")

                fun enc(c: Int): String {
                    val pre = if (c < radix) "" else enc(c / radix)
                    val r = c % radix
                    return pre + (if (r > 35) (r + 29).toChar().toString() else r.toString(36))
                }

                val map = HashMap<String, String>()
                for (i in count - 1 downTo 0) {
                    val k = enc(i)
                    map[k] = dict.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: k
                }
                out.add(Regex("""\b\w+\b""").replace(payload) { map[it.value] ?: it.value })
            } catch (e: Exception) {
            }
        }
    }

    private fun unpack(src: String): List<String> {
        val out = ArrayList<String>()
        unpackWith(packedRe, "'", src, out)
        unpackWith(packedRe2, "\"", src, out)
        return out
    }

    // ---------- Base64 ----------
    private val atobRe = Regex("""atob\(\s*["']([A-Za-z0-9+/=_-]{16,})["']\s*\)""")
    private val longB64 = Regex("""["']([A-Za-z0-9+/]{80,}={0,2})["']""")

    private fun b64(src: String): List<String> {
        val out = ArrayList<String>()
        val raws = atobRe.findAll(src).map { it.groupValues[1] }.take(20).toList() +
            longB64.findAll(src).map { it.groupValues[1] }.take(20).toList()
        for (raw in raws) {
            val bytes = try {
                Base64.decode(raw, Base64.DEFAULT)
            } catch (e: Exception) {
                try {
                    Base64.decode(raw, Base64.URL_SAFE)
                } catch (e2: Exception) {
                    null
                }
            } ?: continue
            val d = String(bytes, Charsets.UTF_8)
            if (d.contains("http", true) || d.contains("eval(") || d.contains("m3u8", true)) out.add(d)
        }
        return out
    }

    // Hoşgörülü base64 çözücü (URL-safe ve bozuk karakterleri atar), baytları Latin-1 metin olarak verir
    private fun b64d(s0: String): String {
        val s = StringBuilder()
        for (ch in s0) {
            val c = if (ch == '-') '+' else if (ch == '_') '/' else ch
            if (B64CH.indexOf(c) >= 0) s.append(c)
        }
        if (s.length < 8) return ""
        val o = StringBuilder()
        var buf = 0
        var bits = 0
        for (ch in s) {
            buf = (buf shl 6) or B64CH.indexOf(ch)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                o.append(((buf shr bits) and 255).toChar())
                buf = buf and ((1 shl bits) - 1)
            }
        }
        return o.toString()
    }

    private fun rot13(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            if (ch in 'a'..'z') sb.append('a' + (ch - 'a' + 13) % 26)
            else if (ch in 'A'..'Z') sb.append('A' + (ch - 'A' + 13) % 26)
            else sb.append(ch)
        }
        return sb.toString()
    }

    private fun unmix(s: String, salt: Long): String {
        val sb = StringBuilder()
        for (i in s.indices) {
            val k = (salt % (i + 5)).toInt()
            sb.append((((s[i].code - k) % 256 + 256) % 256).toChar())
        }
        return sb.toString()
    }

    // ---------- Close: dc_xxx(["parça","parça",...]) ----------
    private val dcRe = Regex("""dc_\w+\s*\(\s*\[([^\]]*)\]\s*\)""")
    private val partRe = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"|'((?:[^'\\\\]|\\\\.)*)'")
    private val saltRe = Regex("""(\d{6,12})\s*%\s*\(\s*\w+\s*\+\s*\d+\s*\)""")
    private val httpRe = Regex("""https?://""")

    private fun dcDecode(blob: String): List<String> {
        val out = ArrayList<String>()
        val salts = ArrayList<Long>()
        val found = saltRe.find(blob)?.groupValues?.get(1)?.toLongOrNull()
        if (found != null) salts.add(found)
        if (!salts.contains(399756995L)) salts.add(399756995L)
        for (m in dcRe.findAll(blob).take(10)) {
            val sb = StringBuilder()
            for (pm in partRe.findAll(m.groupValues[1])) {
                sb.append(if (pm.groupValues[1].isNotEmpty()) pm.groupValues[1] else pm.groupValues[2])
            }
            val s = sb.toString()
            if (s.length < 8) continue
            for (p in listOf(s, s.reversed(), rot13(s), rot13(s.reversed()))) {
                val d = b64d(p)
                if (d.isEmpty()) continue
                val cands = ArrayList<String>()
                cands.add(d)
                cands.add(d.reversed())
                for (sl in salts) {
                    val um = unmix(d, sl)
                    cands.add(um)
                    cands.add(um.reversed())
                    cands.add(unmix(d.reversed(), sl))
                }
                for (c in cands) {
                    if (httpRe.containsMatchIn(c)) out.add(c)
                }
            }
        }
        return out
    }

    // İç içe base64 (base64 -> ters -> base64 ...): en çok 3 kat
    private val mediaHintRe = Regex("""https?://|\.m3u8|\.mp4""")
    private val b64OnlyRe = Regex("""^[A-Za-z0-9+/=_-]+$""")
    private val wsRe = Regex("""\s+""")

    private fun deepB64(s: String, depth: Int, out: MutableList<String>) {
        if (depth > 3 || out.size > 40) return
        for (p in listOf(s, s.reversed())) {
            val d = b64d(p)
            if (d.isEmpty()) continue
            for (c in listOf(d, d.reversed())) {
                if (mediaHintRe.containsMatchIn(c)) {
                    out.add(c)
                    continue
                }
                val t = c.replace(wsRe, "")
                if (t.length >= 24 && b64OnlyRe.matches(t)) deepB64(t, depth + 1, out)
            }
        }
    }

    private val longStrRe = Regex("""["'`]([A-Za-z0-9+/=_-]{40,})["'`]""")

    private fun b64Strings(src: String): List<String> {
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        for (m in longStrRe.findAll(src)) {
            if (out.size >= 40) break
            if (seen.add(m.groupValues[1])) deepB64(m.groupValues[1], 0, out)
        }
        return out
    }

    // ---------- Rapid: av("...") ----------
    private val avRe = Regex("""\bav\(\s*["']([A-Za-z0-9+/=_-]{16,})["']\s*\)""")

    private fun avDecode(input: String): String? {
        val first = b64d(input.reversed())
        if (first.isEmpty()) return null
        val key = "K9L"
        val sb = StringBuilder()
        for (i in first.indices) {
            val off = key[i % key.length].code % 5 + 1
            sb.append((first[i].code - off).toChar())
        }
        val second = b64d(sb.toString())
        return if (second.startsWith("http", true)) second else null
    }

    private fun dcAv(src: String): List<String> {
        val out = ArrayList<String>()
        out.addAll(dcDecode(src))
        for (m in avRe.findAll(src).take(10)) {
            val d = avDecode(m.groupValues[1])
            if (d != null) out.add(d)
        }
        return out
    }

    // ---------- Tüm çözülmüş metinleri topla ----------
    fun collectBlobs(html: String): List<String> {
        val out = LinkedHashSet<String>()
        var queue = ArrayList<String>()
        queue.add(html)
        var round = 0
        while (queue.isNotEmpty() && round < 3) {
            val next = ArrayList<String>()
            for (b in queue) {
                val u = unesc(b)
                if (!out.add(u)) continue
                next.addAll(unpack(u))
                next.addAll(b64(u))
                next.addAll(dcAv(u))
                next.addAll(b64Strings(u))
            }
            queue = next
            round++
        }
        return out.toList()
    }

    // ---------- Akış adayları ----------
    private val urlRe = Regex("""https?://[^\s"'<>\\)]+""")
    private val streamRe = Regex("""\.m3u8|\.mp4|sublist|/hls\d?/|/(?:master|playlist|index)[^/"']*\.txt""", IC)
    private val badRe = Regex("""\.(?:vtt|srt|jpe?g|png|gif|webp|css|js|svg|ico|woff2?)(?:\?|#|/?\z)""", IC)
    private val junkRe = Regex(
        """cloudflareinsights|cloudflare\.com|googletagmanager|google-analytics|googlesyndication|gstatic|googleapis|doubleclick|facebook\.|twitter\.|jquery|cdnjs|jsdelivr|unpkg|bootstrapcdn|histats|yandex|adsterra|popads|beacon\.min\.js|/cdn-cgi/|/ah/?(?:[?#]|$)""",
        IC
    )
    private val keyedRe = Regex(
        """["']?(?:file|file_link|contentUrl|source|src|hls|stream|stream_url|video_url|url|m3u8|playlist)["']?\s*[:=]\s*["'](https?://[^"'\s\\]+)["']""",
        IC
    )
    private val keyedBadRe = Regex("""\.(?:vtt|srt|jpe?g|png|webp|gif|css|js|ico|svg|woff2?|html?)(?:\?|$)""", IC)
    private val subDirRe = Regex("""/(?:srt|sub|subtitle|vtt)/""", IC)

    private fun junkUrl(u: String): Boolean = junkRe.containsMatchIn(u)

    private fun cleanBlob(b: String): String =
        b.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")

    fun candFrom(blobs: List<String>): FmCand {
        val urls = LinkedHashSet<String>()
        val strict = LinkedHashSet<String>()
        for (b in blobs) {
            val t = cleanBlob(b)
            for (m in urlRe.findAll(t)) {
                val u = m.value.trimEnd(',', ';', '.', ']', ')')
                if (streamRe.containsMatchIn(u) && !badRe.containsMatchIn(u) && !junkUrl(u)) {
                    urls.add(u)
                    strict.add(u)
                }
            }
        }
        // Akış desenine uyan yoksa file:"..." / src="..." gibi anahtarlı adresler aday olur (doğrulamadan geçerse kullanılır)
        if (strict.isEmpty()) {
            for (b in blobs) {
                val t = cleanBlob(b)
                for (m in keyedRe.findAll(t)) {
                    val u = m.groupValues[1]
                    if (keyedBadRe.containsMatchIn(u) || junkUrl(u) || subDirRe.containsMatchIn(u) || u.contains(".js/")) continue
                    urls.add(u)
                }
            }
        }
        return FmCand(urls.toList(), strict)
    }
}
