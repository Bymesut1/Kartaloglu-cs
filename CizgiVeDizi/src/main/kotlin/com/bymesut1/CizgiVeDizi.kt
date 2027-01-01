package com.bymesut1

import com.lagradost.api.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

class CizgiVeDizi : MainAPI() {
    override var mainUrl = "https://cizgivedizi.org"
    override var name = "ÇizgiVeDizi"
    override var lang = "tr"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Cartoon, TvType.Anime, TvType.TvSeries, TvType.Movie)

    private val videoUrl get() = "https://video." + mainUrl.removePrefix("https://")
    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"
    private val tmdbApi = "https://api.themoviedb.org/3"
    private val tmdbImg = "https://image.tmdb.org/t/p/"
    private val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val pageSize = 24

    private val cookieJar = ConcurrentHashMap<String, String>()
    private val posterCache = ConcurrentHashMap<String, String>()
    private val listCache = ConcurrentHashMap<String, List<Item>>()

    private data class Item(val title: String, val url: String, val poster: String? = null)

    override val mainPage = mainPageOf(
        "home|Çizgi Diziler" to "Popüler Çizgi Diziler",
        "home|Animeler" to "Popüler Animeler",
        "home|Diziler" to "Popüler Diziler",
        "home|Filmler" to "Popüler Filmler",
        "list|cizgi-diziler" to "Çizgi Diziler (A-Z)",
        "list|animeler" to "Animeler (A-Z)",
        "list|diziler" to "Diziler (A-Z)",
        "list|filmler" to "Filmler (A-Z)",
    )

    // ---------------- Site ----------------

    private suspend fun siteGet(url: String, referer: String = "$mainUrl/", ajax: Boolean = false): String {
        val headers = mutableMapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8")
        if (ajax) {
            headers["X-Requested-With"] = "XMLHttpRequest"
            headers["Accept"] = "application/json, text/plain, */*"
        }
        var text = ""
        for (attempt in 1..3) {
            val res = app.get(url, headers = headers, referer = referer, cookies = cookieJar.toMap())
            cookieJar.putAll(res.cookies)
            text = res.text
            val blocked = res.code == 403 || text.contains("<title>Bir dakika") ||
                text.contains("id=\"outer-container\"")
            if (!blocked) return text
            Thread.sleep(3000L * attempt)
        }
        throw ErrorLoadingException("Site güvenlik duvarı engelledi, biraz sonra tekrar deneyin")
    }

    private suspend fun siteDoc(url: String): Document = org.jsoup.Jsoup.parse(siteGet(url), url)

    private val itemRegex = Regex("""/(dizi|film)/[^/?#]+/[^/?#]+/?$""")

    private fun parseItems(root: org.jsoup.nodes.Element): List<Item> {
        val found = LinkedHashMap<String, Item>()
        root.select("a[href]").forEach { a ->
            val href = fixUrl(a.attr("href"))
            if (!href.startsWith(mainUrl) || !itemRegex.containsMatchIn(href)) return@forEach
            val img = a.select("img").firstOrNull { !it.attr("src").contains("Logo") && !it.attr("src").contains("turresim") }
            val poster = img?.let { el ->
                listOf("data-src", "data-lazy-src", "src").map { el.attr(it) }
                    .firstOrNull { it.isNotBlank() && !it.startsWith("data:") }
            }?.let { fixUrl(it) }
            val title = a.selectFirst(".name, .title, h3, h4")?.text()?.takeIf { it.isNotBlank() }
                ?: a.selectFirst("img[alt]")?.attr("alt")?.takeIf { it.isNotBlank() }
                ?: a.text()
            if (title.isBlank() || title.length > 150) return@forEach
            if (title == "Bölümler" || title.startsWith("İzlemeye") || title.startsWith("Tümünü")) return@forEach
            if (poster != null) posterCache[href] = poster
            if (href !in found) found[href] = Item(title.trim(), href, poster)
        }
        return found.values.toList()
    }

    private suspend fun categoryList(slug: String): List<Item> =
        cachedItems("list|$slug") { parseItems(siteDoc("$mainUrl/$slug")) }

    private fun background(block: suspend () -> Unit) {
        kotlin.concurrent.thread(isDaemon = true) {
            val latch = java.util.concurrent.CountDownLatch(1)
            block.startCoroutine(Continuation(EmptyCoroutineContext) { latch.countDown() })
            latch.await()
        }
    }

    private fun listPrefs() = com.lagradost.cloudstream3.CommonActivity.activity
        ?.getSharedPreferences("cizgivedizi_lists2", android.content.Context.MODE_PRIVATE)

    private fun saveItems(key: String, items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("t", it.title).put("u", it.url).put("p", it.poster ?: "")) }
        listPrefs()?.edit()?.putString(key, arr.toString())?.putLong("$key#time", System.currentTimeMillis())?.apply()
    }

    private fun loadItems(key: String): Pair<Long, List<Item>>? {
        val prefs = listPrefs() ?: return null
        val raw = prefs.getString(key, null) ?: return null
        return try {
            val arr = JSONArray(raw)
            val items = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Item(o.getString("t"), o.getString("u"), o.optString("p").ifBlank { null })
            }
            prefs.getLong("$key#time", 0L) to items
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun refreshItems(key: String, fetch: suspend () -> List<Item>): List<Item> {
        val items = fetch()
        if (items.isNotEmpty()) {
            listCache[key] = items
            saveItems(key, items)
        }
        return items
    }

    // Kayıtlı liste varsa hemen verilir; 30 dakikadan eskiyse arkada yenilenir
    private suspend fun cachedItems(key: String, fetch: suspend () -> List<Item>): List<Item> {
        listCache[key]?.let { return it }
        val saved = loadItems(key)
        if (saved != null && saved.second.isNotEmpty()) {
            listCache[key] = saved.second
            if (System.currentTimeMillis() - saved.first > 30 * 60_000L) {
                background { try { refreshItems(key, fetch) } catch (e: Exception) { Log.d("CVD", "liste yenileme: ${e.message}") } }
            }
            return saved.second
        }
        return refreshItems(key, fetch)
    }

    // Ana sayfa HTML'i 4 bölüm için ayrı ayrı indirilmesin: 10 dakika saklanır
    @Volatile private var homeCache: Pair<Long, String>? = null

    private suspend fun homeDoc(): Document {
        val cached = homeCache
        if (cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000L) {
            return org.jsoup.Jsoup.parse(cached.second, "$mainUrl/")
        }
        val html = siteGet("$mainUrl/")
        homeCache = System.currentTimeMillis() to html
        return org.jsoup.Jsoup.parse(html, "$mainUrl/")
    }

    private suspend fun homeSection(heading: String): List<Item> =
        cachedItems("home|$heading") { homeSectionFetch(heading) }

    private suspend fun homeSectionFetch(heading: String): List<Item> {
        val h2 = homeDoc().select("h2").firstOrNull { it.text().trim() == heading } ?: return emptyList()
        var box = h2.parent()
        while (box != null && box.select("h2").size == 1) {
            val items = parseItems(box)
            if (items.isNotEmpty()) return items
            box = box.parent()
        }
        return emptyList()
    }

    private suspend fun poster(item: Item): String? {
        item.poster?.let { return it }
        posterCache[item.url]?.let { return it.ifBlank { null } }
        return try {
            val found = siteDoc(item.url).selectFirst("meta[property=og:image]")?.attr("content").orEmpty()
            posterCache[item.url] = found
            found.ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    // Sitenin AVIF posterlerinin bir kısmını telefon çözemiyor; TMDB'den JPG al
    private val tmdbPosters = ConcurrentHashMap<String, String>()

    private fun posterPrefs() = com.lagradost.cloudstream3.CommonActivity.activity
        ?.getSharedPreferences("cizgivedizi_posters2", android.content.Context.MODE_PRIVATE)

    private suspend fun readablePoster(item: Item, original: String?): String? {
        if (original != null && !isAvif(original)) return original
        val saved = tmdbPosters[item.url] ?: posterPrefs()?.getString(item.url, null)
        if (!saved.isNullOrBlank()) return saved
        if (saved != null) return toJpg(original)

        // Kartta afiş yoksa içeriğin kendi sayfasındakine bak
        val source = original ?: poster(item)?.let { fixUrl(it) }
        var url: String? = source?.takeUnless { isAvif(it) }
        if (url == null) url = tmdbPoster(item)
        if (url == null) url = toJpg(source)
        tmdbPosters[item.url] = url.orEmpty()
        // Hiç bulunamadıysa kalıcı kaydetme, sonraki açılışta yine denensin
        if (url != null) posterPrefs()?.edit()?.putString(item.url, url)?.apply()
        return url
    }

    // "Ad (2009)", "Ad: Alt Ad" gibi başlıklar için sırayla daha sade aramalar; önce kendi türü, sonra diğeri
    private suspend fun tmdbPoster(item: Item): String? {
        val clean = item.title.replace(Regex("""\([^)]*\)"""), "").trim()
        val queries = listOf(clean, clean.substringBefore(":").trim()).filter { it.length > 1 }.distinct()
        val types = if (item.url.contains("/film/")) listOf("movie", "tv") else listOf("tv", "movie")
        for (query in queries) {
            for (type in types) {
                val results = tmdbGet("/search/$type", "&query=${enc(query)}")?.optJSONArray("results") ?: continue
                val found = (0 until results.length()).mapNotNull { results.optJSONObject(it) }
                    .filter { !it.str("poster_path").isNullOrBlank() }
                val best = found.firstOrNull { o ->
                    listOf("title", "name", "original_title", "original_name")
                        .any { key -> o.str(key)?.let { norm(it) == norm(query) } == true }
                } ?: found.firstOrNull()
                best?.img("poster_path", "w500")?.let { return it }
            }
        }
        return null
    }

    private fun isAvif(url: String?) = url != null && url.substringBefore("?").endsWith(".avif", true)

    // Telefonun açamadığı AVIF afişi JPG'ye çevirerek göster
    private fun toJpg(url: String?): String? =
        if (url != null && isAvif(url)) "https://wsrv.nl/?url=${enc(url)}&output=jpg&w=500" else url

    private fun knownPoster(item: Item): String? {
        val saved = tmdbPosters[item.url]
            ?: posterPrefs()?.getString(item.url, null)?.also { tmdbPosters[item.url] = it }
        return if (!saved.isNullOrBlank()) saved else toJpg(item.poster)
    }

    private suspend fun toSearch(items: List<Item>): List<SearchResponse> {
        // Telefonun açamadığı (AVIF) ya da hiç olmayan posterler için TMDB'ye sor
        val pending = items.filter {
            (it.poster == null || isAvif(it.poster)) &&
                tmdbPosters[it.url] == null && posterPrefs()?.getString(it.url, null) == null
        }
        if (pending.isNotEmpty()) {
            val latch = java.util.concurrent.CountDownLatch(pending.size)
            pending.forEach { item ->
                val job: suspend () -> Unit = {
                    try {
                        readablePoster(item, item.poster)
                    } catch (e: Exception) {
                        Log.d("CVD", "poster: ${e.message}")
                    } finally {
                        latch.countDown()
                    }
                }
                job.startCoroutine(Continuation(EmptyCoroutineContext) { })
            }
            // En fazla 1,5 sn beklenir; yetişmeyenler arkada bulunur ve bir sonraki açılışta hazır olur
            latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        return items.map { item ->
            val image = knownPoster(item)
            if (item.url.contains("/film/")) {
                newMovieSearchResponse(item.title, item.url, TvType.Movie) {
                    posterUrl = image
                    posterHeaders = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")
                }
            } else {
                newTvSeriesSearchResponse(item.title, item.url, TvType.Cartoon) {
                    posterUrl = image
                    posterHeaders = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")
                }
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val started = System.currentTimeMillis()
        val (type, key) = request.data.split("|", limit = 2)
        val all = if (type == "home") homeSection(key) else categoryList(key)
        val afterList = System.currentTimeMillis()
        val slice = all.drop((page - 1) * pageSize).take(pageSize)
        val cards = toSearch(slice)
        Log.d("CVD", "ana sayfa ${request.name}: liste ${afterList - started} ms, posterler ${System.currentTimeMillis() - afterList} ms")
        return newHomePageResponse(request.name, cards, hasNext = page * pageSize < all.size)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val results = mutableListOf<Item>()
        try {
            val json = JSONArray(siteGet("$mainUrl/?ajax=search&q=${enc(query.trim())}", ajax = true))
            for (i in 0 until json.length()) {
                val o = json.optJSONObject(i) ?: continue
                val url = o.str("url") ?: o.str("href") ?: continue
                val title = o.str("title") ?: o.str("ad") ?: o.str("name") ?: continue
                val image = o.str("poster") ?: o.str("resim") ?: o.str("image") ?: o.str("img")
                val full = fixUrl(url)
                if (itemRegex.containsMatchIn(full)) {
                    results.add(Item(title, full, image?.takeIf { it.contains("Poster", true) }?.let { fixUrl(it) }))
                }
            }
        } catch (e: Exception) {
            Log.d("CVD", "ajax arama: ${e.message}")
        }
        if (results.isEmpty()) {
            val needle = norm(query)
            if (needle.isEmpty()) return emptyList()
            listOf("cizgi-diziler", "animeler", "diziler", "filmler").forEach { slug ->
                results.addAll(categoryList(slug).filter { norm(it.title).contains(needle) })
            }
        }
        return toSearch(results.distinctBy { it.url }.take(36))
    }

    // ---------------- Detay ----------------

    private class Row(val b: Int) {
        var season: Int? = null
        var episode: Int? = null
        var trName: String? = null
        var enName: String? = null
        var desc: String? = null
        var href: String? = null
    }

    private val epRegex = Regex("""/dizi/([^/]+)/[^/]+/(\d+)/[^/]*/?$""")
    private val labelRegex = Regex("""(\d+)\.\s*Sezon\s*(\d+)\.\s*Bölüm""")

    private fun parseEpisodes(doc: Document, siteId: String): List<Row> {
        val rows = sortedMapOf<Int, Row>()
        val tableNo = HashMap<Int, Int>()
        doc.select("a[href]").forEach { a ->
            val m = epRegex.find(fixUrl(a.attr("href"))) ?: return@forEach
            if (decode(m.groupValues[1]).lowercase() != siteId) return@forEach
            val b = m.groupValues[2].toInt()
            val row = rows.getOrPut(b) { Row(b) }
            if (row.href == null) row.href = fixUrl(a.attr("href"))
            val tr = a.closest("tr")
            val label = labelRegex.find(a.text())
            if (label != null) {
                row.season = label.groupValues[1].toInt()
                row.episode = label.groupValues[2].toInt()
                row.trName = a.selectFirst(".name")?.text() ?: row.trName
            } else if (tr != null) {
                val links = tr.select("a[href]")
                row.enName = links.firstOrNull()?.text()
                if (row.trName == null) row.trName = links.lastOrNull()?.text()
                val next: org.jsoup.nodes.Element? = tr.nextElementSibling()
                if (next != null && next.select("a").isEmpty()) {
                    val descText: String = next.text()
                    if (descText.isNotBlank()) row.desc = descText
                }
                tr.select("td").getOrNull(1)?.text()?.toIntOrNull()?.let { tableNo[b] = it }
            }
        }
        var season = 0
        var last = Int.MAX_VALUE
        rows.values.forEach { row ->
            val no = tableNo[row.b]
            if (no != null) {
                if (no <= last) season++
                last = no
            }
            if (row.season == null) row.season = if (no != null) season else 1
            if (row.episode == null) row.episode = no ?: row.b
        }
        return rows.values.sortedWith(compareBy({ it.season }, { it.episode }))
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = siteDoc(url)
        val title = doc.selectFirst("h1")?.text()?.trim() ?: return null
        val isMovie = url.contains("/film/")
        val siteId = decode(Regex("""/(?:dizi|film)/([^/]+)""").find(url)?.groupValues?.get(1) ?: return null).lowercase()
        val sitePoster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val siteGenres = doc.select("img[src*=turresim]").map { it.attr("alt") }
        val bodyText = doc.body().text()
        val sitePlot = Regex("""Özet:\s*(.+?)\s*Not Ekle""").find(bodyText)?.groupValues?.get(1)
            ?: doc.selectFirst("meta[property=og:description]")?.attr("content")

        val isAnime = siteGenres.any { it.contains("anim", true) && it.length <= 6 }
        val isLive = siteGenres.any { it.equals("Dizi", true) }

        if (isMovie) {
            val original = doc.selectFirst("h1")?.nextElementSibling()?.ownText()?.trim()
                ?.takeIf { it.isNotBlank() && it.length < 100 }
            val year = Regex("""\d{1,2} (?:Ocak|Şubat|Mart|Nisan|Mayıs|Haziran|Temmuz|Ağustos|Eylül|Ekim|Kasım|Aralık) (\d{4})""")
                .find(bodyText)?.groupValues?.get(1)?.toIntOrNull()
            val tmdb = findTmdb("movie", listOfNotNull(title, original), year, null, null)
            return newMovieLoadResponse(title, url, TvType.Movie, dataUrl(siteId, 1, url)) {
                posterUrl = tmdb?.img("poster_path", "w500") ?: toJpg(sitePoster)
                backgroundPosterUrl = tmdb?.img("backdrop_path", "original")
                plot = tmdb?.str("overview") ?: sitePlot
                this.year = year ?: tmdb?.str("release_date")?.take(4)?.toIntOrNull()
                tags = tmdb?.genres()
                duration = tmdb?.optInt("runtime")?.takeIf { it > 0 }
                score = Score.from10(tmdb?.optDouble("vote_average")?.takeIf { it > 0 })
                actors = tmdb?.cast()
                addImdbId(tmdb?.optJSONObject("external_ids")?.str("imdb_id"))
            }
        }

        val rows = parseEpisodes(doc, siteId)
        val firstEn = rows.firstOrNull { it.season == 1 && it.episode == 1 }?.enName
        val tmdb = if (title.contains("Kısalar")) null
        else findTmdb("tv", listOf(title), null, !isLive, firstEn)
        val tmdbId = tmdb?.optInt("id")

        val available = mutableMapOf<Int, Int>()
        tmdb?.optJSONArray("seasons")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                available[s.optInt("season_number")] = s.optInt("episode_count")
            }
        }

        val seasonData = HashMap<Int, Map<Int, JSONObject>>()
        if (tmdbId != null) {
            val wanted = rows.mapNotNull { it.season }.distinct().filter { it in available }.toMutableSet()
            if (rows.any { it.season !in available }) wanted.add(1)
            wanted.toList().chunked(5).forEach { chunk ->
                chunk.amap { s ->
                    s to tmdbGet("/tv/$tmdbId/season/$s")?.optJSONArray("episodes")
                }.forEach { (s, arr) ->
                    if (arr != null) seasonData[s] = (0 until arr.length())
                        .map { arr.getJSONObject(it) }
                        .associateBy { it.optInt("episode_number") }
                }
            }
        }

        val episodes = rows.map { row ->
            // Sezon TMDB'de yoksa (anime) genel bölüm numarasıyla 1. sezona bakılır
            val info = if (row.season in available) seasonData[row.season]?.get(row.episode)
            else seasonData[1]?.get(row.b)
            newEpisode(dataUrl(siteId, row.b, row.href)) {
                this.season = row.season
                this.episode = row.episode
                val tmdbName = info?.str("name")?.takeUnless { it.matches(Regex("""\d+\. Bölüm""")) }
                name = tmdbName ?: row.trName
                description = info?.str("overview") ?: row.desc
                posterUrl = info?.img("still_path", "w300")
                runTime = info?.optInt("runtime")?.takeIf { it > 0 }
                score = Score.from10(info?.optDouble("vote_average")?.takeIf { it > 0 })
                addDate(info?.str("air_date"))
            }
        }

        val type = when {
            isAnime -> TvType.Anime
            isLive -> TvType.TvSeries
            else -> TvType.Cartoon
        }
        return newTvSeriesLoadResponse(title, url, type, episodes) {
            posterUrl = tmdb?.img("poster_path", "w500") ?: toJpg(sitePoster)
            backgroundPosterUrl = tmdb?.img("backdrop_path", "original")
            plot = tmdb?.str("overview") ?: sitePlot
            year = tmdb?.str("first_air_date")?.take(4)?.toIntOrNull()
            tags = tmdb?.genres() ?: siteGenres
            score = Score.from10(tmdb?.optDouble("vote_average")?.takeIf { it > 0 })
            actors = tmdb?.cast()
            addImdbId(tmdb?.optJSONObject("external_ids")?.str("imdb_id"))
        }
    }

    // ---------------- TMDB ----------------

    private suspend fun tmdbGet(path: String, query: String = "", language: String = "tr-TR"): JSONObject? = try {
        val res = app.get("$tmdbApi$path?api_key=$tmdbKey&language=$language$query")
        if (res.code == 200) JSONObject(res.text) else null
    } catch (e: Exception) {
        Log.d("CVD", "tmdb: ${e.message}")
        null
    }

    private suspend fun findTmdb(
        type: String,
        titles: List<String>,
        year: Int?,
        animation: Boolean?,
        firstEpisode: String?,
    ): JSONObject? {
        val names = titles.map { it.replace(Regex("""\((dizi|Film|Klasik|\d{4})\)"""), "").trim() }
        val wantedYear = year ?: titles.firstNotNullOfOrNull {
            Regex("""\((\d{4})\)""").find(it)?.groupValues?.get(1)?.toIntOrNull()
        }
        val targets = names.map { norm(it) }.filter { it.isNotEmpty() }
        val candidates = LinkedHashMap<Int, Pair<JSONObject, Int>>()
        for (query in names) {
            val arr = tmdbGet("/search/$type", "&query=${enc(query)}")?.optJSONArray("results") ?: continue
            for (i in 0 until minOf(arr.length(), 10)) {
                val o = arr.getJSONObject(i)
                val found = listOf("name", "original_name", "title", "original_title")
                    .mapNotNull { o.str(it) }.map { norm(it) }.filter { it.isNotEmpty() }
                var points = when {
                    found.any { it in targets } -> 100
                    found.any { f -> targets.any { it.length >= 6 && (f.contains(it) || it.contains(f) && f.length >= 6) } } -> 60
                    else -> 0
                }
                val date = o.str("release_date") ?: o.str("first_air_date")
                val y = date?.take(4)?.toIntOrNull()
                if (wantedYear != null && y != null) {
                    points += when (kotlin.math.abs(wantedYear - y)) {
                        0 -> 20
                        1 -> 10
                        else -> -100
                    }
                }
                if (animation != null) {
                    val genres = o.optJSONArray("genre_ids")
                    val isAnim = genres != null && (0 until genres.length()).any { genres.optInt(it) == 16 }
                    points += if (isAnim == animation) 15 else -25
                }
                candidates.getOrPut(o.getInt("id")) { o to points }
            }
        }
        val sorted = candidates.entries.sortedByDescending { it.value.second }

        // Aynı isimli yapımları 1. bölümün İngilizce adıyla ayır
        var chosen: Int? = null
        if (type == "tv" && !firstEpisode.isNullOrBlank()) {
            for (entry in sorted.take(4)) {
                val first = tmdbGet("/tv/${entry.key}/season/1", language = "en-US")
                    ?.optJSONArray("episodes")?.optJSONObject(0)?.str("name") ?: continue
                if (norm(first) == norm(firstEpisode)) {
                    chosen = entry.key
                    break
                }
            }
        }
        val id = chosen ?: sorted.firstOrNull { it.value.second >= 85 }?.key ?: return null
        val detail = tmdbGet("/$type/$id", "&append_to_response=credits,external_ids") ?: return null
        if (detail.str("overview") == null) {
            tmdbGet("/$type/$id", language = "en-US")?.str("overview")?.let { detail.put("overview", it) }
        }
        return detail
    }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() }

    private fun JSONObject.img(key: String, size: String): String? = str(key)?.let { "$tmdbImg$size$it" }

    private fun JSONObject.genres(): List<String>? = optJSONArray("genres")?.let { arr ->
        (0 until arr.length()).mapNotNull { arr.getJSONObject(it).str("name") }
    }?.takeIf { it.isNotEmpty() }

    private fun JSONObject.cast(): List<ActorData>? = optJSONObject("credits")?.optJSONArray("cast")?.let { arr ->
        (0 until minOf(arr.length(), 20)).mapNotNull {
            val o = arr.getJSONObject(it)
            val actorName = o.str("name") ?: return@mapNotNull null
            ActorData(Actor(actorName, o.img("profile_path", "w185")), roleString = o.str("character"))
        }
    }

    // ---------------- Video ----------------

    private val playerKeyRegex = Regex("""[?&](?:k|key)=([^&"'\s<>\\]+)""")
    private val playerPageRegex = Regex("""(?:https?://[^"'\s<>]*)?/diziyeni/player\.php\?[^"'\s<>\\]+""")
    private val mediaRegex = Regex("""https?://[^"'\s<>()\\]+?\.(?:m3u8|mp4)(?:\?[^"'\s<>()\\]*)?""", RegexOption.IGNORE_CASE)
    private val directMediaRegex = Regex("""\.(?:m3u8|mp4)(?:\?|$)""", RegexOption.IGNORE_CASE)
    private val iframeRegex = Regex("""<iframe[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val sourcesRegex = Regex("""video_sources\.php\?[^"'\s<>\\]+""")

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val siteId = decode(Regex("""[?&]s=([^&]+)""").find(data)?.groupValues?.get(1) ?: return false)
        val b = Regex("""[?&]b=(\d+)""").find(data)?.groupValues?.get(1) ?: "1"
        val pageUrl = Regex("""[?&]u=([^&]+)""").find(data)?.groupValues?.get(1)?.let { decode(it) }
        val isFilm = pageUrl?.contains("/film/") == true
        val seen = HashSet<String>()
        var count = 0
        val counted: (ExtractorLink) -> Unit = { count++; callback(it) }
        Log.d("CVD", "loadLinks s=$siteId b=$b sayfa=$pageUrl")
        webPlayerOpened = false

        // 0) Aynı bölüm daha önce açıldıysa aynı yerel linki ver (izin bitmişse aracı yeniler)
        if (pageUrl != null) {
            val old = pageSessions[pageUrl]
            if (old != null && sessions.containsKey(old)) {
                counted(
                    newExtractorLink(name, name, "http://127.0.0.1:${proxyPort()}/v/$old", ExtractorLinkType.VIDEO) {
                        quality = Qualities.P1080.value
                    }
                )
                return true
            }
        }

        // 1) Gizli WebView: sitenin kendi oynatıcısı gibi, saniyeler içinde video adresini yakalar
        if (pageUrl != null) {
            webViewFallback(pageUrl, { playerUrls(siteId, b, pageUrl) }, counted)
            // Video web oynatıcıda açıldıysa başka yöntem deneme
            if (webPlayerOpened) return true
            if (count > 0) {
                try {
                    extraSources(pageUrl, siteId, b, counted)
                } catch (e: Exception) {
                    Log.d("CVD", "alternatif kaynaklar: ${e.message}")
                }
            }
        }

        // 2) WebView başarısızsa eski yöntemler
        if (count == 0) {
            val kind = if (isFilm) "film" else "dizi"
            val referer = pageUrl ?: "$mainUrl/$kind/${enc(siteId)}/"
            trySources(
                "$mainUrl/diziyeni/video_sources.php?s=${enc(siteId)}&b=$b",
                referer, subtitleCallback, counted, seen
            )
        }
        if (count == 0 && pageUrl != null) {
            val html = try {
                siteGet(pageUrl)
            } catch (e: Exception) {
                Log.d("CVD", "sayfa: ${e.message}")
                ""
            }
            if (html.isNotEmpty()) {
                val text = html.replace("\\/", "/").replace("&amp;", "&")
                for (m in sourcesRegex.findAll(text)) {
                    if (m.value.contains("$") || m.value.contains("{") || m.value.contains("+")) continue
                    trySources("$mainUrl/diziyeni/${m.value}", pageUrl, subtitleCallback, counted, seen)
                }
                scanPage(html, pageUrl, "Kaynak", subtitleCallback, counted, seen, 0)
            }
        }
        Log.d("CVD", "bulunan link: $count")
        return count > 0
    }

    // Onay bu cihazda bir kez sorulur ve kalıcı olarak hatırlanır
    private var adultConfirmed: Boolean
        get() = prefs()?.getBoolean("adult_confirmed", false) == true
        set(value) {
            prefs()?.edit()?.putBoolean("adult_confirmed", value)?.apply()
        }

    private fun prefs() = com.lagradost.cloudstream3.CommonActivity.activity
        ?.getSharedPreferences("cizgivedizi", android.content.Context.MODE_PRIVATE)

    private suspend fun hasAgeGate(pageUrl: String): Boolean = try {
        val html = siteGet(pageUrl)
        html.contains("yetişkin", true) || html.contains("+18")
    } catch (e: Exception) {
        false
    }

    private suspend fun askAdult(): Boolean {
        val activity = com.lagradost.cloudstream3.CommonActivity.activity ?: return false
        return suspendCoroutine { cont ->
            activity.runOnUiThread {
                var answered = false
                fun answer(value: Boolean) {
                    if (!answered) {
                        answered = true
                        cont.resume(value)
                    }
                }
                android.app.AlertDialog.Builder(activity)
                    .setTitle("+18 içerik")
                    .setMessage("Bu bölüm yetişkinler için işaretlenmiş. 18 yaşından büyük olduğunuzu onaylıyor musunuz?")
                    .setPositiveButton("18 yaşından büyüğüm, izle") { _, _ -> answer(true) }
                    .setNegativeButton("Geri dön") { _, _ -> answer(false) }
                    .setOnCancelListener { answer(false) }
                    .show()
            }
        }
    }

    // Sayfaya enjekte edilen script. Reklam katmanı tıklamalara tepki verip popup açtığı için
    // sayfadaki düğmelere tıklamak yerine oynatıcıyı ve onay fonksiyonunu doğrudan çağırır.
    private fun playerScript(gate: String): String =
        "if(!window.cvdT){window.cvdT=setInterval(function(){" +
            "function guard(w){try{w.open=function(){return null}}catch(e){}}" +
            "guard(window);" + gate +
            "function go(d){try{var w=d.defaultView;guard(w);var t=d.querySelector('.cvd-tanit-tamam');if(t)t.click();" +
            "var v=d.querySelector('video');" +
            "if(v){if(v.currentSrc&&v.currentSrc.indexOf('http')==0&&!w.cvdS){w.cvdS=1;console.log('cvd:src='+v.currentSrc)}" +
            "if((w.cvdN=(w.cvdN||0)+1)<=6)console.log('cvd:dbg paused='+v.paused+' ready='+v.readyState+' net='+v.networkState+' err='+(v.error?v.error.code:0)+' src='+(v.currentSrc||v.src||'').slice(0,120))}" +
            "if(w.videojs&&w.videojs.getPlayers){var ps=w.videojs.getPlayers();for(var k in ps){var pl=ps[k];" +
            "if(pl&&pl.paused&&pl.paused()){pl.muted(true);var r=pl.play();if(r&&r.catch)r.catch(function(){})}}}" +
            "var c=d.getElementById('centerPlay');if(c&&!w.cvdC){w.cvdC=1;c.click()}" +
            "if(v&&v.paused){v.muted=true;var p=v.play();if(p&&p.catch)p.catch(function(){})}}catch(e){}}" +
            "if(!document.querySelector('video')&&(window.cvdM=(window.cvdM||0)+1)<=4)console.log('cvd:dbg video yok iframe='+document.querySelectorAll('iframe').length+' '+document.title);" +
            "go(document);document.querySelectorAll('iframe').forEach(function(f){try{go(f.contentDocument)}catch(e){}})},1000)}"

    private val videoRegex = Regex("""^https://player\.abyssplayer\.com/[A-Za-z0-9_-]+(?:\?|$)|^https://cizgivedizi\.com\.tr/e/[A-Za-z0-9]+|^https://video\.[a-z0-9.-]+/(?!yetki\.php|preview)(?![^?]*/preview/)(?![^?]*\.(?:webp|jpe?g|png|avif|gif|ico|css|js|json|vtt|srt|woff2?)(?:\?|$)).+|\.(?:m3u8|mp4)(?:\?|$)""")
    private val soraRegex = Regex("""^https://[^/]+/sora/\d+/""")
    private val gcsRegex = Regex("""^https://storage\.googleapis\.com/mediastorage/[^?#]+\.mp4""")

    // Dokunmaları yalnızca bizim gönderdiğimiz olaylara açan, ekranda görünmeyen WebView
    private class CaptureView(context: android.content.Context) : android.webkit.WebView(context) {
        @Volatile var allowTouch = false
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean =
            if (allowTouch) super.dispatchTouchEvent(event) else false
    }

    // Kendi gizli WebView'ımız: medya oynatma izni açık, reklam popup'ları kapalı, gerçek dokunma gönderebilir
    private suspend fun capture(
        url: String?,
        html: String?,
        referer: String,
        intercept: Regex,
        extra: Regex?,
        script: String,
        tap: Boolean,
        timeoutMs: Long,
    ): Pair<okhttp3.Request?, List<okhttp3.Request>>? {
        val activity = com.lagradost.cloudstream3.CommonActivity.activity ?: return null
        return suspendCoroutine { cont ->
            activity.runOnUiThread {
                val handler = android.os.Handler(android.os.Looper.getMainLooper())
                val mainRef = java.util.concurrent.atomic.AtomicReference<okhttp3.Request?>(null)
                val extras = java.util.Collections.synchronizedList(mutableListOf<okhttp3.Request>())
                val decor = activity.window.decorView as android.view.ViewGroup
                var finished = false
                var view: CaptureView? = null
                val rangeReqs = java.util.Collections.synchronizedList(mutableListOf<okhttp3.Request>())
                var rangeTimer = false
                try {
                    val web = CaptureView(activity)
                    view = web
                    val width = 960
                    val height = 540
                    web.alpha = 0.01f
                    web.isFocusable = false
                    web.isFocusableInTouchMode = false
                    decor.addView(web, android.widget.FrameLayout.LayoutParams(width, height))

                    fun finish() {
                        if (finished) return
                        finished = true
                        handler.removeCallbacksAndMessages(null)
                        try {
                            decor.removeView(web)
                            web.stopLoading()
                            web.destroy()
                            if (android.os.Build.VERSION.SDK_INT >= 24) {
                                android.webkit.ServiceWorkerController.getInstance()
                                    .setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {})
                            }
                        } catch (e: Exception) {
                            Log.d("CVD", "capture kapanış: ${e.message}")
                        }
                        cont.resume(Pair(mainRef.get(), extras.toList()))
                    }

                    fun toRequest(r: android.webkit.WebResourceRequest): okhttp3.Request {
                        val builder = okhttp3.Request.Builder().url(r.url.toString())
                        r.requestHeaders.forEach { (key, value) ->
                            try {
                                builder.header(key, value)
                            } catch (e: Exception) {
                            }
                        }
                        if (r.requestHeaders.keys.none { it.equals("Referer", true) }) builder.header("Referer", referer)
                        return builder.build()
                    }

                    web.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(true)
                        mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    }
                    android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

                    // Reklamların açmaya çalıştığı yeni pencereler iptal edilir
                    web.webChromeClient = object : android.webkit.WebChromeClient() {
                        // Sayfadaki script videonun adresini bildirirse onu kullan
                        override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                            val text = m.message().orEmpty()
                            if (!text.startsWith("cvd:")) Log.d("CVD", "konsol ${text.take(200)}")
                            if (text.startsWith("cvd:")) {
                                Log.d("CVD", "js $text")
                                if (text.startsWith("cvd:src=") && mainRef.get() == null) {
                                    val src = text.removePrefix("cvd:src=").trim()
                                    if (src.startsWith("http") && !src.contains("/preview")) {
                                        val req = okhttp3.Request.Builder().url(src).header("Referer", referer).build()
                                        if (mainRef.compareAndSet(null, req)) handler.post { finish() }
                                    }
                                }
                            }
                            return true
                        }

                        override fun onCreateWindow(
                            view: android.webkit.WebView,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: android.os.Message
                        ): Boolean = false
                    }

                    val ourHost = mainUrl.removePrefix("https://")
                    fun inspect(request: android.webkit.WebResourceRequest, from: String) {
                        val u = request.url.toString()
                        val range = request.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value
                        val noise = listOf("google", "yandex", "doubleclick", "cloudflare", "gstatic", "tailwind", "luugy", "bvtpk", "media-analytic", "inkvm", "youtube")
                        val isStatic = Regex("""\.(?:js|css|png|jpe?g|webp|avif|gif|svg|ico|woff2?|ttf|json|vtt|srt)(?:\?|$)""").containsMatchIn(u)
                        if (!isStatic && noise.none { u.contains(it) }) {
                            Log.d("CVD", "istek$from ${request.method} ${u.take(150)}${if (range != null) " range=$range" else ""}")
                            if (range != null && !request.url.host.orEmpty().endsWith(ourHost)) {
                                rangeReqs.add(toRequest(request))
                                handler.post {
                                    // Adres düzeniyle eşleşmese de Range'li medya isteği geldiyse 6 sn içinde karar ver
                                    if (!rangeTimer && !finished) {
                                        rangeTimer = true
                                        handler.postDelayed({
                                            if (mainRef.get() == null && rangeReqs.isNotEmpty()) {
                                                val pick = rangeReqs.lastOrNull { soraRegex.containsMatchIn(it.url.toString()) }
                                                    ?: rangeReqs.firstOrNull()
                                                Log.d("CVD", "range tahmini: ${pick?.url}")
                                                mainRef.compareAndSet(null, pick)
                                                finish()
                                            }
                                        }, 6000)
                                    }
                                }
                            }
                        }
                        if (intercept.containsMatchIn(u)) {
                            if (mainRef.compareAndSet(null, toRequest(request))) handler.post { finish() }
                        } else if (extra != null && extra.containsMatchIn(u)) {
                            extras.add(toRequest(request))
                            // Yedek link bulunduysa gizli pencereyi (ve sesini) uzun süre açık tutma
                            handler.postDelayed({ finish() }, 8000)
                        }
                    }

                    // Abyss videoyu Service Worker üzerinden indiriyor; bu istekler WebViewClient'a düşmez
                    if (android.os.Build.VERSION.SDK_INT >= 24) {
                        android.webkit.ServiceWorkerController.getInstance().setServiceWorkerClient(
                            object : android.webkit.ServiceWorkerClient() {
                                override fun shouldInterceptRequest(
                                    request: android.webkit.WebResourceRequest
                                ): android.webkit.WebResourceResponse? {
                                    inspect(request, "-sw")
                                    return null
                                }
                            }
                        )
                    }

                    web.webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: android.webkit.WebView,
                            request: android.webkit.WebResourceRequest
                        ): android.webkit.WebResourceResponse? {
                            inspect(request, "")
                            return null
                        }

                        // Reklamların sayfayı başka siteye yönlendirmesini engelle
                        override fun shouldOverrideUrlLoading(
                            view: android.webkit.WebView,
                            request: android.webkit.WebResourceRequest
                        ): Boolean = request.isForMainFrame && !request.url.host.orEmpty().endsWith(ourHost)

                        override fun onPageFinished(view: android.webkit.WebView, url: String?) {
                            view.evaluateJavascript(script, null)
                        }
                    }

                    if (tap) {
                        // Çapraz kaynaklı oynatıcının içine script erişemez: ortadaki oynat düğmesine gerçek dokunma gönder
                        val tapper = object : Runnable {
                            var count = 0
                            override fun run() {
                                if (finished || count >= 5) return
                                count++
                                if (mainRef.get() == null && extras.isEmpty()) {
                                    val now = android.os.SystemClock.uptimeMillis()
                                    val x = width / 2f
                                    val y = height / 2f
                                    val down = android.view.MotionEvent.obtain(now, now, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
                                    val up = android.view.MotionEvent.obtain(now, now + 80, android.view.MotionEvent.ACTION_UP, x, y, 0)
                                    web.allowTouch = true
                                    web.dispatchTouchEvent(down)
                                    web.dispatchTouchEvent(up)
                                    web.allowTouch = false
                                    down.recycle()
                                    up.recycle()
                                    handler.postDelayed(this, 3500)
                                }
                            }
                        }
                        handler.postDelayed(tapper, 4000)
                    }

                    handler.postDelayed({ finish() }, timeoutMs)
                    if (html != null) web.loadDataWithBaseURL("$mainUrl/", html, "text/html", "utf-8", null)
                    else web.loadUrl(url ?: "about:blank", mapOf("Referer" to referer))
                } catch (e: Exception) {
                    Log.d("CVD", "capture hata: ${e.message}")
                    if (!finished) {
                        finished = true
                        try {
                            view?.let { decor.removeView(it); it.destroy() }
                        } catch (_: Exception) {
                        }
                        cont.resume(Pair(null, emptyList()))
                    }
                }
            }
        }
    }

    private suspend fun captureVideo(pageUrl: String, referer: String, clickGate: Boolean, timeoutMs: Long): okhttp3.Request? {
        // Onay fonksiyonu yalnızca kullanıcı onay verdiyse çağrılır
        val gate = if (clickGate) "if(!window.cvdG){window.cvdG=1;if(typeof acceptAdultContent==='function'){try{acceptAdultContent()}catch(e){}}else{document.querySelectorAll('button').forEach(function(b){if((b.textContent||'').indexOf('büyüğüm')>-1)b.click()})}}" else ""
        val script = playerScript(gate)
        // 1) Daha önce Jessie gibi bölümlerde çalışan yöntem (kısa süre)
        try {
            val resolver = WebViewResolver(
                interceptUrl = videoRegex,
                userAgent = null,
                useOkhttp = false,
                script = script,
                timeout = minOf(timeoutMs, 10_000L)
            )
            resolver.resolveUsingWebView(url = pageUrl, referer = referer).first?.let { return it }
        } catch (e: Exception) {
            Log.d("CVD", "resolver: ${e.message}")
        }
        // 2) Kendi gizli penceremiz: otomatik oynatma izinli, reklam popup'ları kapalı
        return capture(pageUrl, null, referer, videoRegex, null, script, false, minOf(timeoutMs, 30_000L))?.first
    }

    // Sitenin kendi oynatıcı sayfasını (player.php) sitenin içinde bir iframe gibi açar
    private suspend fun captureEmbedded(playerUrl: String, timeoutMs: Long): okhttp3.Request? {
        val html = "<!doctype html><html><body style='margin:0;background:#000'><iframe src='${playerUrl.replace("&", "&amp;")}' " +
            "allow='autoplay; fullscreen' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
        return capture(null, html, "$mainUrl/", videoRegex, null, playerScript(""), false, timeoutMs)?.first
    }

    // Abyss oynatıcısı bizim sitemizin içinde (iframe) açılmalı; tek başına açılınca başka sayfaya yönlendiriyor
    private suspend fun captureAbyss(url: String): Pair<okhttp3.Request?, List<okhttp3.Request>> {
        val html = "<!doctype html><html><body style='margin:0;background:#000'><iframe src='${url.replace("&", "&amp;")}' " +
            "allow='autoplay; fullscreen' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
        capture(null, html, "$mainUrl/", soraRegex, gcsRegex, playerScript(""), true, 40_000L)?.let { return it }
        val resolver = WebViewResolver(
            interceptUrl = soraRegex,
            additionalUrls = listOf(gcsRegex),
            userAgent = null,
            useOkhttp = false,
            script = playerScript(""),
            timeout = 40_000L
        )
        return resolver.resolveUsingWebView(url = url, referer = "$mainUrl/")
    }



    // ---------------- Görünür WebView oynatıcı ----------------

    @Volatile private var webPlayerOpened = false

    // Abyss'in ExoPlayer'da açılmayan videosu, kendi oynatıcısıyla tam ekranda gösterilir
    @Suppress("DEPRECATION")
    private fun openWebPlayer(url: String) {
        val activity = com.lagradost.cloudstream3.CommonActivity.activity ?: return
        webPlayerOpened = true
        Log.d("CVD", "web oynatıcı açılıyor: $url")
        activity.runOnUiThread {
            try {
                val dialog = android.app.Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                val root = android.widget.FrameLayout(activity)
                root.setBackgroundColor(android.graphics.Color.BLACK)
                val web = android.webkit.WebView(activity)
                web.setBackgroundColor(android.graphics.Color.BLACK)
                web.keepScreenOn = true
                val full = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                root.addView(web, android.widget.FrameLayout.LayoutParams(full, full))

                web.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    javaScriptCanOpenWindowsAutomatically = false
                    setSupportMultipleWindows(true)
                    mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

                var customView: android.view.View? = null
                web.webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onCreateWindow(
                        view: android.webkit.WebView,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message
                    ): Boolean = false

                    override fun onShowCustomView(view: android.view.View, callback: android.webkit.WebChromeClient.CustomViewCallback) {
                        customView?.let { root.removeView(it) }
                        customView = view
                        root.addView(view, android.widget.FrameLayout.LayoutParams(full, full))
                    }

                    override fun onHideCustomView() {
                        customView?.let { root.removeView(it) }
                        customView = null
                    }
                }

                val ourHost = mainUrl.removePrefix("https://")
                web.webViewClient = object : android.webkit.WebViewClient() {
                    // Reklam yönlendirmelerini engelle
                    override fun shouldOverrideUrlLoading(
                        view: android.webkit.WebView,
                        request: android.webkit.WebResourceRequest
                    ): Boolean = request.isForMainFrame && !request.url.host.orEmpty().endsWith(ourHost)
                }

                dialog.setContentView(root)
                dialog.setOnDismissListener {
                    root.removeAllViews()
                    web.stopLoading()
                    web.destroy()
                    activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER
                }
                dialog.show()
                dialog.window?.setLayout(full, full)
                dialog.window?.decorView?.systemUiVisibility =
                    android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                        android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

                val landscape = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                activity.requestedOrientation = landscape
                // CloudStream oynatıcısı kapanırken ekranı dikeye çevirebiliyor
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (dialog.isShowing) activity.requestedOrientation = landscape
                }, 1500)

                val html = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>" +
                    "<body style='margin:0;background:#000;overflow:hidden'><iframe src='${url.replace("&", "&amp;")}' " +
                    "allow='autoplay; fullscreen; encrypted-media' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
                web.loadDataWithBaseURL("$mainUrl/", html, "text/html", "utf-8", null)
            } catch (e: Exception) {
                Log.d("CVD", "web oynatıcı hata: ${e.message}")
            }
        }
    }

    // ---------------- Yerel aracı sunucu ----------------

    private class Session(
        val pageUrl: String,
        val referer: String,
        val recapture: suspend () -> okhttp3.Request?,
        @Volatile var url: String,
        @Volatile var headers: Map<String, String>,
    )

    private val sessions = ConcurrentHashMap<String, Session>()
    private val pageSessions = ConcurrentHashMap<String, String>()
    private var server: java.net.ServerSocket? = null

    private fun videoHeaders(request: okhttp3.Request): Map<String, String> {
        val result = mutableMapOf<String, String>()
        request.headers.forEach { (key, value) ->
            if (!key.equals("Range", true) && !key.equals("Cookie", true)) result[key.lowercase()] = value
        }
        if ("referer" !in result) result["referer"] = "$mainUrl/"
        result["sec-fetch-dest"] = "video"
        result["sec-fetch-mode"] = "no-cors"
        result["sec-fetch-site"] = if (request.url.host.endsWith(mainUrl.removePrefix("https://"))) "same-site" else "cross-site"
        result["accept-encoding"] = "identity"
        result["accept-language"] = "tr-TR,tr;q=0.9,en;q=0.8"
        return result
    }

    private fun upstream(session: Session, range: String?): okhttp3.Response {
        val url = session.url
        val builder = okhttp3.Request.Builder().url(url)
        session.headers.forEach { (key, value) -> builder.header(key, value) }
        android.webkit.CookieManager.getInstance().getCookie(url)?.let { builder.header("Cookie", it) }
        builder.header("Range", range ?: "bytes=0-")
        return app.baseClient.newCall(builder.build()).execute()
    }

    @Synchronized
    private fun proxyPort(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        server = socket
        kotlin.concurrent.thread(isDaemon = true) {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    kotlin.concurrent.thread(isDaemon = true) { serve(client) }
                } catch (e: Exception) {
                    Log.d("CVD", "aracı: ${e.message}")
                }
            }
        }
        return socket.localPort
    }

    private fun serve(client: java.net.Socket) {
        try {
            client.use { socket ->
                val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val first = reader.readLine()?.split(" ") ?: return
                var range: String? = null
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                    if (line.startsWith("Range:", true)) range = line.substringAfter(":").trim()
                }
                val path = first.getOrNull(1) ?: return
                if (path.startsWith("/m/")) {
                    val text = playlists[path.removePrefix("/m/").removeSuffix(".m3u8")] ?: return
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    val out = socket.getOutputStream()
                    out.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                    )
                    if (first[0] != "HEAD") out.write(bytes)
                    out.flush()
                    return
                }
                val session = sessions[path.substringAfterLast('/')] ?: return

                val usedUrl = session.url
                var response = upstream(session, range)
                if (response.code == 401 || response.code == 403 || response.code == 410) {
                    Log.d("CVD", "aracı: izin bitti (${response.code}), yenileniyor range=$range")
                    response.close()
                    refresh(session, usedUrl)
                    response = upstream(session, range)
                    Log.d("CVD", "aracı: yenileme sonrası kod=${response.code}")
                }

                response.use { res ->
                    val whole = range == null && res.code == 206
                    val out = socket.getOutputStream()
                    val head = StringBuilder("HTTP/1.1 ${if (whole) "200 OK" else "${res.code} OK"}\r\n")
                    val names = mutableListOf("Content-Type", "Content-Length")
                    if (!whole) names.add("Content-Range")
                    names.forEach { header -> res.header(header)?.let { head.append("$header: $it\r\n") } }
                    head.append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n")
                    out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                    if (first[0] != "HEAD") res.body?.byteStream()?.copyTo(out, 64 * 1024)
                    out.flush()
                }
            }
        } catch (e: Exception) {
            // Oynatıcı ileri sarınca eski bağlantıyı kapatır, bu normal
            Log.d("CVD", "aracı bağlantı kapandı: ${e.message}")
        }
    }

    // Sayfayı gizli WebView'da yeniden açıp taze video adresi ve çerez alır
    private fun refresh(session: Session, failedUrl: String) {
        synchronized(session) {
            if (session.url != failedUrl) return
            val latch = java.util.concurrent.CountDownLatch(1)
            var request: okhttp3.Request? = null
            val job: suspend () -> okhttp3.Request? = {
                session.recapture()
            }
            job.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
                request = result.getOrNull()
                latch.countDown()
            })
            latch.await(25, java.util.concurrent.TimeUnit.SECONDS)
            val fresh = request ?: return
            session.headers = videoHeaders(fresh)
            session.url = fresh.url.toString()
        }
    }

    // video_sources.php cevabından oynatıcı sayfası adresleri (sitenin iframe'e eklediği parametrelerle)
    private suspend fun playerUrls(siteId: String, b: String, pageUrl: String): List<String> = try {
        val body = siteGet("$mainUrl/diziyeni/video_sources.php?s=${enc(siteId)}&b=$b")
        val arr = JSONObject(body.trim()).optJSONArray("sources") ?: JSONArray()
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val embed = o.str("embed") ?: return@mapNotNull null
            val v = o.str("v").orEmpty()
            fixUrl(embed) + "&sw=${System.currentTimeMillis()}&cvdsrc=${enc(v)}&cvdsrcidx=$i"
        }
    } catch (e: Exception) {
        Log.d("CVD", "oynatıcı adresleri: ${e.message}")
        emptyList()
    }

    private suspend fun webViewFallback(pageUrl: String, embeds: suspend () -> List<String>, callback: (ExtractorLink) -> Unit) {
        try {
            var loaded = pageUrl
            var request: okhttp3.Request? = null
            // Bölüm sayfasını aç ve videonun geldiği yeri yakala
            if (request == null) {
                request = captureVideo(pageUrl, "$mainUrl/", clickGate = adultConfirmed, timeoutMs = if (adultConfirmed) 45_000L else 12_000L)
                loaded = pageUrl
            }
            // +18 onay ekranı: onayı kullanıcıya sor, kabul ederse sitedeki düğmeye bas
            if (request == null && !adultConfirmed && hasAgeGate(pageUrl) && askAdult()) {
                adultConfirmed = true
                request = captureVideo(pageUrl, "$mainUrl/", clickGate = true, timeoutMs = 45_000L)
                loaded = pageUrl
            }
            var external: String? = null
            if (request != null && request.url.host.endsWith("cizgivedizi.com.tr")) {
                external = request.url.toString()
                Log.d("CVD", "sayfa harici gömme seçti, site oynatıcısına geçiliyor: ${request.url}")
                request = null
            }
            lastUsed = "page"
            var directIndex = -1
            if (request == null) {
                for ((index, embed) in embeds().take(2).withIndex()) {
                    Log.d("CVD", "doğrudan oynatıcı deneniyor: kaynak $index")
                    request = captureEmbedded(embed, 20_000L)
                    if (request != null) {
                        directIndex = index
                        lastUsed = "own:$index"
                        break
                    }
                }
            }
            // Sitenin kendi kaynağı yoksa sayfanın seçtiği harici oynatıcı kullanılır
            val externalUrl = external
            if (request == null && externalUrl != null) {
                lastUsed = "external"
                playExternal(externalUrl, callback)
                return
            }
            if (request == null) {
                Log.d("CVD", "webview: video isteği yakalanamadı")
                return
            }
            var playerReferer = if (loaded == pageUrl) "$mainUrl/" else pageUrl
            var recapture: suspend () -> okhttp3.Request? = {
                captureVideo(pageUrl, "$mainUrl/", clickGate = adultConfirmed, timeoutMs = 20_000L)
            }
            if (directIndex >= 0) {
                recapture = { embeds().getOrNull(directIndex)?.let { captureEmbedded(it, 20_000L) } }
            }
            // Sayfa harici Abyss oynatıcısı seçtiyse: önce sitenin kendi oynatıcılarını (player.php) dene
            if (request.url.host.endsWith("abyssplayer.com")) {
                val abyssUrl = request.url.toString()
                Log.d("CVD", "abyss oynatıcı: $abyssUrl")
                var own: okhttp3.Request? = null
                val list = embeds()
                for ((index, embed) in list.take(2).withIndex()) {
                    own = captureEmbedded(embed, 15_000L)?.takeUnless { it.url.host.endsWith("abyssplayer.com") }
                    if (own != null) {
                        Log.d("CVD", "site oynatıcısı çalıştı: kaynak $index")
                        lastUsed = "own:$index"
                        loaded = embed
                        playerReferer = "$mainUrl/"
                        recapture = { embeds().getOrNull(index)?.let { captureEmbedded(it, 20_000L) } }
                        break
                    }
                }
                if (own != null) {
                    request = own
                } else {
                val (main, extras) = captureAbyss(abyssUrl)
                if (main == null) {
                    openWebPlayer(abyssUrl)
                    return
                }
                // Yedekler ancak ana akış açılabiliyorsa eklenir (yoksa web oynatıcının arkasında da çalar)
                val probe = Session(abyssUrl, "$mainUrl/", { null }, main.url.toString(), videoHeaders(main))
                if (!main.url.toString().contains(".m3u8", true) && !isPlayable(probe)) {
                    openWebPlayer(abyssUrl)
                    return
                }
                extras.forEachIndexed { index, extra ->
                    callback(
                        newExtractorLink(name, "$name - Abyss yedek ${index + 1}", extra.url.toString(), ExtractorLinkType.VIDEO) {
                            referer = "https://player.abyssplayer.com/"
                            quality = Qualities.P480.value
                            headers = videoHeaders(extra) + ("range" to "bytes=0-") +
                                listOfNotNull(android.webkit.CookieManager.getInstance().getCookie(extra.url.toString())?.let { "Cookie" to it })
                        }
                    )
                }
                request = main
                lastUsed = "abyss:$abyssUrl"
                loaded = abyssUrl
                playerReferer = "$mainUrl/"
                recapture = { captureAbyss(abyssUrl).first }
                }
            }
            val session = Session(loaded, playerReferer, recapture, request.url.toString(), videoHeaders(request))
            emitSession(
                session, name, Qualities.P1080.value, pageUrl, callback,
                abyssUrl = lastUsed?.takeIf { it.startsWith("abyss:") }?.removePrefix("abyss:")
            )
        } catch (e: Exception) {
            Log.d("CVD", "webview: ${e.message}")
        }
    }

    @Volatile private var lastUsed: String? = null

    private val frameMediaRegex = Regex("""\.(?:m3u8|mp4)(?:\?|$)|^https://video\.[a-z0-9.-]+/[A-Za-z0-9_-]{30,}$""")

    private suspend fun captureFrame(url: String): okhttp3.Request? {
        val html = "<!doctype html><html><body style='margin:0;background:#000'><iframe src='${url.replace("&", "&amp;")}' " +
            "allow='autoplay; fullscreen' allowfullscreen style='border:0;width:100vw;height:100vh'></iframe></body></html>"
        return capture(null, html, "$mainUrl/", frameMediaRegex, null, playerScript(""), true, 15_000L)?.first
    }

    // Açık video adresi bulunursa CloudStream oynatıcısında, bulunamazsa web oynatıcıda açılır
    private suspend fun playExternal(url: String, callback: (ExtractorLink) -> Unit) {
        Log.d("CVD", "harici oynatıcı deneniyor: $url")
        var emitted = false
        val request = captureFrame(url)
        if (request != null) {
            val session = Session(url, "$mainUrl/", { captureFrame(url) }, request.url.toString(), videoHeaders(request))
            emitSession(session, name, Qualities.P720.value, null, { link: ExtractorLink ->
                emitted = true
                callback(link)
            })
        }
        if (!emitted) openWebPlayer(url)
    }
    private val playlists = ConcurrentHashMap<String, String>()

    private fun isPlayable(session: Session): Boolean = try {
        upstream(session, "bytes=0-255").use { res ->
            val type = res.header("Content-Type").orEmpty()
            val raw = res.peekBody(64).bytes()
            val head = String(raw, Charsets.ISO_8859_1)
            type.startsWith("video/") || type.contains("mpegurl", true) || head.startsWith("#EXTM3U") ||
                (raw.size >= 8 && head.substring(4, 8) == "ftyp")
        }
    } catch (e: Exception) {
        false
    }

    // Yakalanan oturumu oynatıcıya uygun linke çevirir: HLS ise doğrudan/yerel liste, değilse aracı sunucu
    private suspend fun emitSession(
        session: Session,
        label: String,
        quality: Int,
        remember: String?,
        callback: (ExtractorLink) -> Unit,
        abyssUrl: String? = null,
        webIfUnplayable: Boolean = true
    ) {
        val found = session.url
        val type = if (found.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        var code = 0
        var hlsFinal: String? = null
        var playable = true
        if (type == ExtractorLinkType.VIDEO) {
            try {
                upstream(session, "bytes=0-255").use { res ->
                    code = res.code
                    val contentType = res.header("Content-Type").orEmpty()
                    val raw = res.peekBody(64).bytes()
                    val head = String(raw, Charsets.ISO_8859_1)
                    playable = contentType.startsWith("video/") ||
                        (raw.size >= 8 && String(raw, 4, 4, Charsets.ISO_8859_1) == "ftyp") || raw.size < 8
                    val last = res.request.url.toString()
                    Log.d("CVD", "sniff kod=$code tür=$contentType ilk=${head.take(20).replace('\n', ' ')} son=${last.take(120)}")
                    if (head.trimStart().startsWith("#EXTM3U") || contentType.contains("mpegurl", true)) hlsFinal = last
                }
            } catch (e: Exception) {
                Log.d("CVD", "aracı deneme: ${e.message}")
            }
        }
        // Video olmayan (şifreli veri, script, HTML) adres "Source error" verir: listeye ekleme
        if (type == ExtractorLinkType.VIDEO && hlsFinal == null && !playable && (code == 200 || code == 206)) {
            Log.d("CVD", "oynatılamayan kaynak atlandı: $label")
            // Abyss videosu kendi oynatıcısıyla gösterilir
            if (abyssUrl != null && webIfUnplayable) openWebPlayer(abyssUrl)
            return
        }
        if (type == ExtractorLinkType.M3U8 || hlsFinal != null) {
            emitHls(session, hlsFinal ?: found, found, label, quality, callback)
            return
        }
        Log.d("CVD", "aracı deneme kodu=$code")
        if (code == 200 || code == 206) {
            val id = java.util.UUID.randomUUID().toString().replace("-", "")
            sessions[id] = session
            if (remember != null) pageSessions[remember] = id
            callback(
                newExtractorLink(name, label, "http://127.0.0.1:${proxyPort()}/v/$id", type) {
                    this.quality = quality
                }
            )
        } else {
            // Aracı çalışmazsa eski yöntem: doğrudan link (kısa ömürlü, saklanmasın)
            forgetCachedLinks()
            callback(
                newExtractorLink(name, "$label - Doğrudan", found, type) {
                    referer = "$mainUrl/"
                    this.quality = Qualities.P720.value
                    headers = session.headers + ("range" to "bytes=0-") +
                        listOfNotNull(android.webkit.CookieManager.getInstance().getCookie(found)?.let { "Cookie" to it })
                }
            )
        }
    }

    // HLS (m3u8): adres yönlendirilmişse son adres, liste doğrudan gövdede geliyorsa mutlak adreslerle yerelden sunulur
    private suspend fun emitHls(
        session: Session,
        finalUrl: String,
        originalUrl: String,
        label: String,
        quality: Int,
        callback: (ExtractorLink) -> Unit
    ) {
        forgetCachedLinks()
        var link = finalUrl
        if (finalUrl == originalUrl && !finalUrl.contains(".m3u8", true)) {
            val text = try {
                upstream(session, null).use { it.body?.string() }
            } catch (e: Exception) {
                null
            }
            if (text != null && text.trimStart().startsWith("#EXTM3U")) {
                val id = java.util.UUID.randomUUID().toString().replace("-", "")
                playlists[id] = absolutizePlaylist(text, finalUrl)
                link = "http://127.0.0.1:${proxyPort()}/m/$id.m3u8"
            }
        }
        val hlsHeaders = session.headers.filterKeys { !it.equals("range", true) } +
            listOfNotNull(android.webkit.CookieManager.getInstance().getCookie(finalUrl)?.let { "Cookie" to it })
        Log.d("CVD", "hls link: ${link.take(120)}")
        callback(
            newExtractorLink(name, "$label - HLS", link, ExtractorLinkType.M3U8) {
                referer = session.headers["referer"] ?: "$mainUrl/"
                this.quality = quality
                headers = hlsHeaders
            }
        )
    }

    private fun absolutizePlaylist(text: String, base: String): String {
        val baseUri = java.net.URI(base)
        val uriAttr = Regex("URI=\"([^\"]+)\"")
        return text.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> uriAttr.replace(line) { m -> "URI=\"" + baseUri.resolve(m.groupValues[1]) + "\"" }
                else -> baseUri.resolve(t).toString()
            }
        }
    }

    private suspend fun abyssRows(pageUrl: String): List<String> = try {
        val html = siteGet(pageUrl).replace("\\/", "/")
        Log.d("CVD", "sayfa: ${html.length} bayt, abyss geçiyor mu=${html.contains("abyssplayer")}")
        Regex("https://player\\.abyssplayer\\.com/[A-Za-z0-9_-]+").findAll(html).map { it.value }.distinct().toList()
    } catch (e: Exception) {
        emptyList()
    }

    // İlk link bulunduktan sonra sitedeki diğer kaynakları da ekler (toplam en fazla ~25 sn)
    private suspend fun extraSources(pageUrl: String, siteId: String, b: String, callback: (ExtractorLink) -> Unit) {
        val used = lastUsed
        val deadline = System.currentTimeMillis() + 25_000L
        val embeds = playerUrls(siteId, b, pageUrl)
        Log.d("CVD", "alternatif: oynatıcı adresi=${embeds.size} kullanılan=$used")
        for ((i, embed) in embeds.withIndex()) {
            if (System.currentTimeMillis() > deadline) return
            if (used == "own:$i" || (used == "page" && i == 0)) continue
            val req = captureEmbedded(embed, 8_000L)
                ?.takeUnless { it.url.host.endsWith("abyssplayer.com") } ?: continue
            val session = Session(embed, "$mainUrl/", { captureEmbedded(embed, 20_000L) }, req.url.toString(), videoHeaders(req))
            emitSession(session, "$name - Kaynak ${i + 1}", Qualities.P720.value, null, callback)
        }
        val rows = abyssRows(pageUrl).filter { used != "abyss:$it" }.take(2)
        Log.d("CVD", "alternatif abyss kaynakları: ${rows.size}")
        for ((j, url) in rows.withIndex()) {
            if (System.currentTimeMillis() > deadline) return
            val main = captureAbyss(url).first ?: continue
            val session = Session(url, "$mainUrl/", { captureAbyss(url).first }, main.url.toString(), videoHeaders(main))
            emitSession(session, "$name - Abyss ${j + 1}", Qualities.P480.value, null, callback, abyssUrl = url, webIfUnplayable = false)
        }
    }

    // CloudStream linkleri 20 dakika saklıyor, bu sitenin video izni ise çok kısa ömürlü.
    // Kendi kayıtlarımızı silince "İzlemeye devam et" her seferinde taze link alır.
    private fun forgetCachedLinks() {
        try {
            val field = Class.forName("com.lagradost.cloudstream3.ui.player.RepoLinkGenerator")
                .getDeclaredField("cache")
            field.isAccessible = true
            val cache = field.get(null) as? MutableMap<*, *> ?: return
            synchronized(cache) {
                val removed = cache.keys.removeAll { (it as? Pair<*, *>)?.first == name }
                Log.d("CVD", "link önbelleği temizlendi: $removed")
            }
        } catch (e: Exception) {
            Log.d("CVD", "link önbelleği temizlenemedi: $e")
        }
    }

    private suspend fun trySources(
        url: String,
        referer: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        seen: MutableSet<String>
    ): Boolean {
        val body = try {
            siteGet(url, referer = referer, ajax = true)
        } catch (e: Exception) {
            Log.d("CVD", "kaynak listesi: ${e.message}")
            return false
        }
        var ok = false
        val sources = parseSourceList(body)
        Log.d("CVD", "kaynak sayısı=${sources.size} cevap=${body.take(300)}")
        for ((embed, label) in sources) {
            try {
                if (handleEmbed(embed, label, subtitleCallback, callback, seen, 0)) ok = true
            } catch (e: Exception) {
                Log.d("CVD", "kaynak $label: ${e.message}")
            }
        }
        return ok
    }

    private fun parseSourceList(body: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val trimmed = body.trim()
        val arr: JSONArray? = try {
            if (trimmed.startsWith("[")) JSONArray(trimmed)
            else {
                val o = JSONObject(trimmed)
                o.optJSONArray("sources") ?: o.optJSONArray("kaynaklar")
                    ?: o.optJSONArray("data") ?: o.optJSONArray("videos")
            }
        } catch (e: Exception) {
            null
        }
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o == null) {
                val s = arr.optString(i)
                if (s.isNotBlank()) out.add(s to "Kaynak ${i + 1}")
                continue
            }
            val label = o.str("kanal") ?: o.str("ad") ?: o.str("name") ?: o.str("title") ?: "Kaynak ${i + 1}"
            val link = listOf("embed", "url", "src", "file", "link", "iframe", "video")
                .firstNotNullOfOrNull { o.str(it) } ?: continue
            out.add(link to label)
        }
        return out
    }

    private suspend fun handleEmbed(
        raw: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        seen: MutableSet<String>,
        depth: Int
    ): Boolean {
        val link = raw.replace("\\/", "/").replace("&amp;", "&").trim()
        if (link.isEmpty() || !seen.add(link)) return false
        if (link.startsWith("<")) return scanPage(link, mainUrl, label, subtitleCallback, callback, seen, depth)
        val full = fixUrl(link)
        val isPlayer = full.contains("/diziyeni/player.php")
        if (isPlayer) {
            val key = playerKeyRegex.find(full)?.groupValues?.get(1)
            if (key != null && emitDirect(decode(key), label, callback)) return true
        }
        if (directMediaRegex.containsMatchIn(full)) {
            emitMedia(full, label, callback)
            return true
        }
        if (!isPlayer && loadExtractor(full, "$mainUrl/", subtitleCallback, callback)) return true
        if (depth >= 2) return false
        val html = try {
            fetchText(full)
        } catch (e: Exception) {
            return false
        }
        return scanPage(html, full, label, subtitleCallback, callback, seen, depth + 1)
    }

    private suspend fun scanPage(
        html: String,
        base: String,
        label: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        seen: MutableSet<String>,
        depth: Int
    ): Boolean {
        val text = html.replace("\\/", "/").replace("&amp;", "&")
        var ok = false
        for (m in playerPageRegex.findAll(text)) {
            if (handleEmbed(m.value, label, subtitleCallback, callback, seen, depth)) ok = true
        }
        for (m in mediaRegex.findAll(text)) {
            if (seen.add(m.value)) {
                emitMedia(m.value, label, callback)
                ok = true
            }
        }
        for (m in iframeRegex.findAll(text)) {
            val src = m.groupValues[1]
            if (src.startsWith("about:") || src.startsWith("javascript:")) continue
            if (handleEmbed(src, label, subtitleCallback, callback, seen, depth)) ok = true
        }
        return ok
    }

    private suspend fun fetchText(url: String): String =
        if (url.startsWith(mainUrl) || url.startsWith(videoUrl)) siteGet(url)
        else app.get(url, headers = mapOf("User-Agent" to ua), referer = "$mainUrl/").text

    private suspend fun emitMedia(url: String, label: String, callback: (ExtractorLink) -> Unit) {
        val type = if (url.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        callback(
            newExtractorLink(name, "$name - $label", url, type) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("User-Agent" to ua, "Referer" to "$mainUrl/")
            }
        )
    }

    private suspend fun emitDirect(key: String, label: String, callback: (ExtractorLink) -> Unit): Boolean {
        for (attempt in 0..2) {
            val renew = if (attempt > 0) "&renew=1" else ""
            val res = app.get(
                "$videoUrl/yetki.php?k=${enc(key)}$renew",
                headers = mapOf("User-Agent" to ua, "Origin" to mainUrl, "Accept" to "*/*"),
                referer = "$mainUrl/",
                cookies = cookieJar.toMap()
            )
            cookieJar.putAll(res.cookies)
            Log.d("CVD", "yetki kod=${res.code} cevap=${res.text.take(200)}")
            // 403: sunucu uygulama isteğini reddediyor, tekrar denemek boşuna
            if (res.code == 403) return false
            var found: String? = res.headers["x-cvd-video-url"]
            if (found.isNullOrBlank()) {
                val body = res.text.trim()
                found = when {
                    body.startsWith("http") && !body.contains(" ") && !body.contains("\n") -> body
                    body.startsWith("{") -> try {
                        val o = JSONObject(body)
                        o.str("url") ?: o.str("video") ?: o.str("link") ?: o.str("src")
                    } catch (e: Exception) {
                        null
                    }
                    else -> null
                }
            }
            val path: String = found ?: ""
            if (path.isBlank()) {
                Thread.sleep(1500L * (attempt + 1))
                continue
            }
            val fullUrl = if (path.startsWith("http")) path else "$videoUrl$path"
            val headers = mutableMapOf(
                "User-Agent" to ua,
                "Accept" to "*/*",
                "Accept-Encoding" to "identity",
                "sec-fetch-dest" to "video",
                "sec-fetch-mode" to "no-cors",
                "sec-fetch-site" to "same-site",
            )
            val cookie = cookieJar.entries.joinToString("; ") { "${it.key}=${it.value}" }
            if (cookie.isNotEmpty()) headers["Cookie"] = cookie
            val type = if (fullUrl.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            callback(
                newExtractorLink(name, "$name - $label", fullUrl, type) {
                    referer = "$mainUrl/"
                    quality = Qualities.Unknown.value
                    this.headers = headers
                }
            )
            return true
        }
        return false
    }

    // ---------------- Yardımcılar ----------------

    private fun dataUrl(siteId: String, b: Int, page: String? = null) =
        "$mainUrl/cvd?s=${enc(siteId)}&b=$b" + (if (page != null) "&u=${enc(page)}" else "")

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun decode(s: String): String = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    private fun norm(s: String): String = s.lowercase(Locale("tr"))
        .replace('ı', 'i').replace('ş', 's').replace('ğ', 'g').replace('ü', 'u')
        .replace('ö', 'o').replace('ç', 'c').replace('é', 'e').replace('â', 'a')
        .replace(Regex("[^a-z0-9]"), "")
}
