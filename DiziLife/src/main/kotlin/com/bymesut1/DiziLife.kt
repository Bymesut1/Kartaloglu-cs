package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.util.Base64
import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

// ---------------- Yerel HLS proxy (127.0.0.1) ----------------
// Oynatıcı m3u8 + video parçalarını bu yerel sunucudan ister. Sunucu:
//  - çerezleri (cookie) tutar ve siteye tarayıcı gibi gider,
//  - bir istek 502/403 verirse FARKLI başlık/protokol yöntemlerini sırayla dener, çalışanı hatırlar,
//  - hiçbir yöntem olmazsa oynatıcıyı doğrudan asıl adrese yönlendirir (302) -> en kötü ihtimalle eskisi gibi çalışır,
//  - sıradaki parçaları arka planda önceden indirip belleğe alır, parçaları önbellekte tutar.
private object DiziLifeProxy {
    private const val TAG = "DiziLifeProxy"
    private const val VARIANTS = 5
    private const val ROUNDS = 2
    private const val PREFETCH = 1
    private const val CACHE_MAX_BYTES = 48L * 1024 * 1024
    private const val ITEM_MAX_BYTES = 16 * 1024 * 1024

    private class Up(val code: Int, val type: String?, val range: String?, val body: ByteArray, val loc: String? = null)

    private class MemCookieJar : okhttp3.CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<okhttp3.Cookie>>()

        override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
            val list = store.getOrPut(url.host) { java.util.concurrent.CopyOnWriteArrayList<okhttp3.Cookie>() }
            for (c in cookies) {
                list.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                list.add(c)
            }
        }

        override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
            val now = System.currentTimeMillis()
            return store.values.flatten().filter { it.expiresAt > now && it.matches(url) }
        }
    }

    private val sessions = ConcurrentHashMap<String, Map<String, String>>()
    private val goodVariant = ConcurrentHashMap<String, Int>()
    private val nextOf = ConcurrentHashMap<String, List<String>>()
    private val inflight = ConcurrentHashMap<String, java.util.concurrent.FutureTask<Up?>>()
    private val gate = java.util.concurrent.Semaphore(6)
    private val diag = java.util.concurrent.atomic.AtomicInteger(0)
    private val timeLog = java.util.concurrent.atomic.AtomicInteger(0)
    private val mirrors = ConcurrentHashMap.newKeySet<String>()
    // Kalite yedeği: ana listedeki video kaliteleri ve her parçanın hangi listede kaçıncı olduğu
    private val videoLists = ConcurrentHashMap<String, List<String>>()
    private val audioLists = ConcurrentHashMap<String, List<String>>()
    private val deadCount = ConcurrentHashMap<String, Int>()
    private val segList = ConcurrentHashMap<String, List<String>>()
    private val segPos = ConcurrentHashMap<String, Pair<String, Int>>()
    private val cache = LinkedHashMap<String, Up>(32, 0.75f, true)
    private var cacheBytes = 0L

    @Volatile
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    // ---------- DNS: sistem DNS çözemezse (VPN vb.) DoH ile çöz ----------

    private val dohCache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    private val dohClient by lazy {
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private fun dohLookup(host: String): List<InetAddress> {
        val urls = listOf(
            "https://1.1.1.1/dns-query?name=$host&type=A",
            "https://8.8.8.8/resolve?name=$host&type=A",
            "https://1.0.0.1/dns-query?name=$host&type=A"
        )
        for (u in urls) {
            try {
                val req = okhttp3.Request.Builder().url(u).header("Accept", "application/dns-json").build()
                dohClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string() ?: "{}").optJSONArray("Answer")
                        if (arr != null) {
                            val out = ArrayList<InetAddress>()
                            for (i in 0 until arr.length()) {
                                val a = arr.getJSONObject(i)
                                if (a.optInt("type") == 1) out.add(InetAddress.getByName(a.getString("data")))
                            }
                            if (out.isNotEmpty()) return out
                        }
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "DoH hata ${e.javaClass.simpleName} ${e.message}")
            }
        }
        return emptyList()
    }

    @Volatile
    private var dnsTroubleAt = 0L

    /** Son 10 dakikada sistem DNS'i çözemediyse true (VPN vb.). */
    fun dnsTrouble(): Boolean = System.currentTimeMillis() - dnsTroubleAt < 10 * 60 * 1000L

    // Sistem DNS'i ve DoH aynı anda yarışır; hangisi önce çözerse o kullanılır.
    // (Sistem DNS'in hata vermesini beklemek 6-7 sn sürüyordu.)
    private val smartDns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val cached = dohCache[hostname]
            if (cached != null && cached.first > System.currentTimeMillis()) return cached.second

            val sys = java.util.concurrent.FutureTask<List<InetAddress>>(
                java.util.concurrent.Callable<List<InetAddress>> {
                    try {
                        okhttp3.Dns.SYSTEM.lookup(hostname)
                            .filter { !it.isAnyLocalAddress && !it.isLoopbackAddress }
                    } catch (e: Exception) {
                        emptyList<InetAddress>()
                    }
                }
            )
            val doh = java.util.concurrent.FutureTask<List<InetAddress>>(
                java.util.concurrent.Callable<List<InetAddress>> {
                    // Sistem DNS hızlı çalışıyorsa DoH'a gerek yok: kısa bekle
                    var waited = 0
                    val maxWait = if (dnsTrouble()) 0 else 250
                    while (waited < maxWait && !sys.isDone) {
                        Thread.sleep(25)
                        waited += 25
                    }
                    val sysOk = sys.isDone && (try { sys.get().isNotEmpty() } catch (e: Exception) { false })
                    if (sysOk) emptyList<InetAddress>() else dohLookup(hostname)
                }
            )
            pool.execute(sys)
            pool.execute(doh)

            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                if (sys.isDone) {
                    val r = try { sys.get() } catch (e: Exception) { emptyList<InetAddress>() }
                    if (r.isNotEmpty()) return r
                    dnsTroubleAt = System.currentTimeMillis()
                }
                if (doh.isDone) {
                    val r = try { doh.get() } catch (e: Exception) { emptyList<InetAddress>() }
                    if (r.isNotEmpty()) {
                        dohCache[hostname] = Pair(System.currentTimeMillis() + 300_000L, r)
                        dnsTroubleAt = System.currentTimeMillis()
                        Log.d(TAG, "DoH ile cozuldu $hostname -> ${r.first().hostAddress}")
                        return r
                    }
                }
                if (sys.isDone && doh.isDone) break
                Thread.sleep(15)
            }
            throw java.net.UnknownHostException(hostname)
        }
    }

    /** Eklentinin kendi sayfa istekleri için (sistem DNS çözemezse DoH ile çalışır). */
    fun getText(url: String, headers: Map<String, String>, referer: String?): Pair<Int, String>? {
        return try {
            val b = okhttp3.Request.Builder().url(url)
            for ((k, v) in headers) b.header(k, v)
            if (referer != null) b.header("Referer", referer)
            clientFollow.newCall(b.build()).execute().use { resp ->
                resp.code to (resp.body?.string() ?: "")
            }
        } catch (e: Exception) {
            Log.d(TAG, "getText hata ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    private val clientH2 by lazy {
        app.baseClient.newBuilder()
            .dns(smartDns)
            .cookieJar(MemCookieJar())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    // Eklentinin kendi sayfa istekleri için: yönlendirmeleri otomatik izler
    private val clientFollow by lazy {
        clientH2.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val clientH1 by lazy {
        clientH2.newBuilder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .build()
    }

    @Synchronized
    private fun port(): Int {
        val cur = server
        if (cur != null && !cur.isClosed) return cur.localPort
        return try {
            val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            server = ss
            val t = Thread {
                while (!ss.isClosed) {
                    try {
                        val c = ss.accept()
                        pool.execute { handle(c) }
                    } catch (e: Exception) {
                        if (ss.isClosed) break
                    }
                }
            }
            t.isDaemon = true
            t.start()
            Log.d(TAG, "basladi port=${ss.localPort}")
            ss.localPort
        } catch (e: Exception) {
            Log.d(TAG, "baslamadi ${e.javaClass.simpleName} ${e.message}")
            0
        }
    }

    private fun extOf(url: String): String {
        val last = url.substringBefore("?").substringBefore("#").substringAfterLast("/")
        val ext = if (last.contains(".")) "." + last.substringAfterLast(".").lowercase(Locale.ROOT) else ""
        return if (ext in setOf(".m3u8", ".vtt", ".webvtt", ".ts", ".mp4", ".m4s", ".aac", ".key")) ext else ""
    }

    private fun proxied(p: Int, sid: String, up: String): String =
        "http://127.0.0.1:$p/h/$sid/x${extOf(up)}?u=" + URLEncoder.encode(up, "UTF-8")

    /** Adresi yerel proxy adresine çevirir; proxy açılamazsa null döner (doğrudan adres kullanılır). */
    fun wrap(url: String, headers: Map<String, String>): String? {
        val p = port()
        if (p == 0) return null
        val sid = "s" + (headers.toString().hashCode().toLong() and 0xffffffffL).toString(16)
        sessions[sid] = headers
        return proxied(p, sid, url)
    }

    private fun resolve(base: String, ref: String): String =
        try {
            URL(URL(base), ref).toString()
        } catch (e: Exception) {
            ref
        }

    private fun rewrite(text: String, base: String, p: Int, sid: String): String {
        val uriRe = Regex("""URI="([^"]+)"""")
        val isMedia = text.contains("#EXTINF")
        if (text.contains("#EXT-X-STREAM-INF")) {
            val v = text.lines().filter { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA") }
                .joinToString(" | ") { it.substringAfter(":").take(90) }
            Log.d(TAG, "master: $v")
        }
        if (isMedia) {
            val n = text.lines().count { it.startsWith("#EXTINF") }
            val d = text.lines().firstOrNull { it.startsWith("#EXTINF") }?.substringAfter(":")?.substringBefore(",")
            Log.d(TAG, "medya playlist: $n parca, ilk sure=$d")
        }
        if (text.contains("#EXT-X-STREAM-INF")) {
            val l = text.lines().map { it.trim() }
            videoLists[sid] = l.indices
                .filter { it + 1 < l.size && l[it].startsWith("#EXT-X-STREAM-INF") }
                .map { resolve(base, l[it + 1]) }
            val audioUri = Regex("""URI="([^"]+)"""")
            audioLists[sid] = l.filter { it.startsWith("#EXT-X-MEDIA") && it.contains("TYPE=AUDIO") }
                .mapNotNull { audioUri.find(it)?.groupValues?.get(1) }
                .map { resolve(base, it) }
        }
        val segs = ArrayList<String>()
        val out = text.lines().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") -> uriRe.replace(line) { m ->
                    "URI=\"" + proxied(p, sid, resolve(base, m.groupValues[1])) + "\""
                }
                else -> {
                    val abs = resolve(base, t)
                    if (isMedia) segs.add(abs)
                    proxied(p, sid, abs)
                }
            }
        }
        if (isMedia) {
            segList[base] = segs.toList()
            for (i in segs.indices) {
                segPos[segs[i]] = Pair(base, i)
                nextOf[segs[i]] = segs.subList(i + 1, minOf(segs.size, i + 1 + PREFETCH)).toList()
            }
        }
        return out
    }

    // ---------- Önbellek ----------

    private fun cacheGet(key: String): Up? = synchronized(cache) { cache[key] }

    private fun cachePut(key: String, u: Up) {
        if (u.code != 200 && u.code != 206) return
        if (u.body.size > ITEM_MAX_BYTES) return
        if (u.body.size >= 7 && String(u.body, 0, 7, Charsets.ISO_8859_1) == "#EXTM3U") return
        synchronized(cache) {
            val old = cache.put(key, u)
            if (old != null) cacheBytes -= old.body.size
            cacheBytes += u.body.size
            val iter = cache.entries.iterator()
            while (cacheBytes > CACHE_MAX_BYTES && iter.hasNext()) {
                val e = iter.next()
                if (e.key == key) continue
                cacheBytes -= e.value.body.size
                iter.remove()
            }
        }
    }

    // ---------- Ağ ----------

    private fun isOk(code: Int): Boolean =
        code in 200..399 || code == 404 || code == 410 || code == 416

    private fun hostOf(u: String): String =
        try {
            URL(u).host
        } catch (e: Exception) {
            ""
        }

    /**
     * v=0: verilen başlıklar + tarayıcı başlıkları (HTTP/2)
     * v=1: aynısı, HTTP/1.1
     * v=2: Origin olmadan
     * v=3: Origin ve Referer olmadan
     * v=4: Accept-Encoding: identity ile
     */
    private fun execOnce(cl: okhttp3.OkHttpClient, url: String, h: Map<String, String>, range: String?, v: Int): Up {
        val b = okhttp3.Request.Builder().url(url)
        for ((k, value) in h) {
            if (v >= 2 && value != "null" && k.equals("Origin", true)) continue
            if (v == 3 && k.equals("Referer", true)) continue
            b.header(k, value)
        }
        b.header("Accept", "*/*")
        if (h.keys.none { it.equals("Accept-Language", true) }) b.header("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.8")
        if (v == 4) {
            b.header("Accept-Encoding", "identity")
        } else {
            b.header("Sec-Fetch-Dest", "empty")
            b.header("Sec-Fetch-Mode", "cors")
            b.header("Sec-Fetch-Site", "cross-site")
        }
        if (range != null) b.header("Range", range)
        cl.newCall(b.build()).execute().use { resp ->
            val isRedirect = resp.code in 301..308 && resp.code != 304
            val body = if (isRedirect) ByteArray(0) else (resp.body?.bytes() ?: ByteArray(0))
            if (resp.code >= 400 && diag.incrementAndGet() <= 14) {
                val snip = String(body, 0, minOf(body.size, 120), Charsets.UTF_8).replace('\n', ' ')
                Log.d(TAG, "tani v=$v kod=${resp.code} host=${hostOf(url)} server=${resp.header("Server")} govde=$snip")
            }
            return Up(resp.code, resp.header("Content-Type"), resp.header("Content-Range"), body, resp.header("Location"))
        }
    }

    /**
     * Yönlendirmeleri elle izler. Yönlendirilen ayna sunucu (delta./gamma. ...) 5xx verirse
     * daha önce görülen diğer aynalardan aynı yolu dener.
     */
    private fun fetchOnce(url: String, h: Map<String, String>, range: String?, v: Int): Up {
        val cl = if (v == 1) clientH1 else clientH2
        gate.acquire()
        try {
            var cur = url
            var hh2 = h
            var res = execOnce(cl, cur, hh2, range, v)
            var hops = 0
            while (res.code in 301..308 && res.code != 304 && hops < 6) {
                val loc = res.loc ?: break
                cur = resolve(cur, loc)
                // Tarayıcı gibi: başka alan adına yönlendirilince "Origin: null" gider.
                // Video sunucusu parçaları yalnızca bu biçimde sorunsuz veriyor.
                if (hostOf(cur) != hostOf(url)) hh2 = h + ("Origin" to "null")
                val hh = hostOf(cur)
                if (hh.isNotEmpty() && mirrors.add(hh)) Log.d(TAG, "ayna kesfedildi $hh")
                res = execOnce(cl, cur, hh2, range, v)
                hops++
            }
            return res
        } finally {
            gate.release()
        }
    }

    /** Çalışan yöntemi hatırlar; hata alırsa sıradaki yöntemleri dener. */
    private fun fetchRetry(sid: String, url: String, h: Map<String, String>, range: String?): Up? {
        var last: Up? = null
        val start = goodVariant[sid] ?: 0
        var serverErrors = 0
        for (round in 0 until ROUNDS) {
            for (i in 0 until VARIANTS) {
                val v = (start + i) % VARIANTS
                val r: Up? = try {
                    fetchOnce(url, h, range, v)
                } catch (e: InterruptedException) {
                    return last
                } catch (e: Exception) {
                    Log.d(TAG, "v=$v hata ${e.javaClass.simpleName} ${e.message}")
                    null
                }
                if (r != null) {
                    if (isOk(r.code)) {
                        if ((r.code == 200 || r.code == 206) && goodVariant.put(sid, v) != v) {
                            Log.d(TAG, "calisan yontem=$v")
                        }
                        return r
                    }
                    last = r
                    // 5xx: kısa arayla tekrar dene (liste 3, video parçası 10 kez)
                    if (r.code >= 500) {
                        val bad = (segPos[url]?.first?.let { deadCount[it] } ?: 0) >= 2
                        val limit = if (url.substringBefore("?").endsWith(".m3u8")) 3 else if (bad) 2 else 5
                        if (++serverErrors >= limit) {
                            Log.d(TAG, "sunucu hatasi ${r.code} ${url.takeLast(40)}")
                            return r
                        }
                        try {
                            Thread.sleep(500)
                        } catch (e: InterruptedException) {
                            return last
                        }
                    }
                }
            }
            if (round < ROUNDS - 1) {
                try {
                    Thread.sleep(400)
                } catch (e: InterruptedException) {
                    return last
                }
            }
        }
        Log.d(TAG, "tum yontemler basarisiz son=${last?.code} ${url.takeLast(40)}")
        return last
    }

    /** Parça yükleyici: önbellek -> süren indirme varsa onu bekle -> yoksa kendisi indir. */
    private fun load(sid: String, url: String, h: Map<String, String>, range: String?): Up? {
        val key = url + "|" + (range ?: "")
        cacheGet(key)?.let { return it }
        var mine = false
        val task = inflight.computeIfAbsent(key) {
            mine = true
            java.util.concurrent.FutureTask<Up?>(java.util.concurrent.Callable<Up?> {
                val first = fetchRetry(sid, url, h, range)
                if (first != null && first.code >= 500)
                    otherQuality(sid, url, h, range) ?: neighbor(sid, url, h, range) ?: first
                else first
            })
        }
        if (mine) {
            try {
                val t0 = System.currentTimeMillis()
                task.run()
                val r: Up? = try {
                    task.get()
                } catch (e: Exception) {
                    null
                }
                if (r != null) {
                    cachePut(key, r)
                    if (timeLog.incrementAndGet() <= 60) {
                        val ms = System.currentTimeMillis() - t0
                        Log.d(TAG, "parca ${r.body.size / 1024}KB ${ms}ms kod=${r.code} ${url.takeLast(16)}")
                    }
                }
                return r
            } finally {
                inflight.remove(key)
            }
        }
        val waited: Up? = try {
            task.get(40, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
        return waited ?: fetchRetry(sid, url, h, range)
    }

    private fun prefetch(sid: String, url: String, h: Map<String, String>) {
        if (goodVariant[sid] == null) return
        val list = nextOf[url] ?: return
        for (n in list) {
            val key = "$n|"
            if (inflight.containsKey(key)) continue
            if (cacheGet(key) != null) continue
            pool.execute {
                try {
                    load(sid, n, h, null)
                } catch (e: Exception) {
                }
            }
        }
    }

    /** Sunucuda açılmayan (5xx) ses listesini ana listeden çıkarır; en az bir ses kalır. */
    private fun dropDeadAudio(sid: String, text: String, base: String, h: Map<String, String>): String {
        if (!text.contains("#EXT-X-STREAM-INF")) return text
        val uriRe = Regex("""URI="([^"]+)"""")
        val audio = text.lines().filter { it.startsWith("#EXT-X-MEDIA") && it.contains("TYPE=AUDIO") }
        if (audio.size < 2) return text
        val checks = audio.map { line ->
            line to pool.submit(java.util.concurrent.Callable<Boolean> {
                val u = uriRe.find(line)?.groupValues?.get(1)
                u == null || (fetchRetry(sid, resolve(base, u), h, null)?.code ?: 0) < 500
            })
        }
        val dead = checks.filter { (_, f) ->
            try {
                !f.get(15, TimeUnit.SECONDS)
            } catch (e: Exception) {
                false
            }
        }.map { it.first }.toSet()
        if (dead.isEmpty() || dead.size == audio.size) return text
        Log.d(TAG, "acilmayan ses cikarildi: ${dead.size}")
        return text.lines().filter { it !in dead }.joinToString("\n")
    }

    /** Parça 5xx veriyorsa aynı sıradaki parçayı diğer kaliteden ya da diğer ses dilinden alır. */
    private fun otherQuality(sid: String, url: String, h: Map<String, String>, range: String?): Up? {
        if (range != null) return null
        val (list, index) = segPos[url] ?: return null
        // görüntü parçası diğer kaliteden, ses parçası diğer dilden alınır
        val all = listOfNotNull(videoLists[sid], audioLists[sid]).firstOrNull { list in it } ?: return null
        deadCount[list] = (deadCount[list] ?: 0) + 1
        val count = segList[list]?.size ?: return null
        for (other in all) {
            if (other == list) continue
            if (segList[other] == null) {
                val pl = fetchRetry(sid, other, h, null) ?: continue
                if (pl.code != 200) continue
                rewrite(String(pl.body, Charsets.UTF_8), other, port(), sid)
            }
            val segs = segList[other] ?: continue
            if (segs.size != count) continue
            val r = fetchRetry(sid, segs[index], h, null) ?: continue
            if (r.code == 200) {
                Log.d(TAG, "yedek parca kullanildi (kalite/ses), parca $index")
                return r
            }
        }
        return null
    }

    /**
     * Parça hiçbir kalite/dilde gelmiyorsa komşu parçayı verir: video durmaz,
     * yaklaşık 10 saniyelik bir atlama ya da tekrar olur.
     */
    private fun neighbor(sid: String, url: String, h: Map<String, String>, range: String?): Up? {
        if (range != null) return null
        val (list, index) = segPos[url] ?: return null
        val segs = segList[list] ?: return null
        for (i in intArrayOf(index + 1, index + 2, index - 1)) {
            val next = segs.getOrNull(i) ?: continue
            val r = fetchRetry(sid, next, h, null) ?: continue
            if (r.code == 200) {
                Log.d(TAG, "bozuk parca atlandi: $index yerine $i")
                return r
            }
        }
        return null
    }

    // ---------- Yerel sunucu ----------

    private fun send(
        out: java.io.OutputStream,
        code: Int,
        type: String?,
        body: ByteArray,
        contentRange: String?,
        headOnly: Boolean
    ) {
        val msg = when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            404 -> "Not Found"
            else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(msg).append("\r\n")
        sb.append("Content-Type: ").append(type ?: "application/octet-stream").append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        if (contentRange != null) sb.append("Content-Range: ").append(contentRange).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!headOnly) out.write(body)
        out.flush()
    }

    /** Proxy başarısız olursa oynatıcıyı doğrudan asıl adrese yönlendirir. */
    private fun redirect(out: java.io.OutputStream, location: String) {
        val s = "HTTP/1.1 302 Found\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(s.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 60_000
            val inp = sock.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val out = sock.getOutputStream()
            val reqLine = inp.readLine() ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val headOnly = parts[0].equals("HEAD", true)
            val target = parts[1]
            var range: String? = null
            while (true) {
                val l = inp.readLine() ?: break
                if (l.isEmpty()) break
                if (l.startsWith("Range:", true)) range = l.substringAfter(":").trim()
            }

            val sid = target.substringBefore("?").split("/").getOrNull(2).orEmpty()
            val up = target.substringAfter("?", "").split("&")
                .firstOrNull { it.startsWith("u=") }?.substring(2)
                ?.let { URLDecoder.decode(it, "UTF-8") }
            if (up == null) {
                send(out, 404, "text/plain", ByteArray(0), null, headOnly)
                return
            }
            val headers = sessions[sid] ?: emptyMap()

            val playlistUrl = up.substringBefore("?").endsWith(".m3u8")
            val tp = System.currentTimeMillis()
            val r: Up? = if (playlistUrl) fetchRetry(sid, up, headers, range) else load(sid, up, headers, range)
            if (playlistUrl && timeLog.incrementAndGet() <= 60) {
                Log.d(TAG, "playlist ${System.currentTimeMillis() - tp}ms ${up.takeLast(24)}")
            }
            if (r == null || !isOk(r.code)) {
                Log.d(TAG, "yonlendirme (302) kod=${r?.code} ${up.takeLast(40)}")
                redirect(out, up)
                return
            }

            val isPlaylist = playlistUrl ||
                (r.body.size >= 7 && String(r.body, 0, 7, Charsets.ISO_8859_1) == "#EXTM3U")
            if (r.code == 200 && isPlaylist) {
                val txt = rewrite(dropDeadAudio(sid, String(r.body, Charsets.UTF_8), up, headers), up, port(), sid)
                send(out, 200, "application/vnd.apple.mpegurl", txt.toByteArray(Charsets.UTF_8), null, headOnly)
                return
            }

            if (!isPlaylist && (r.code == 200 || r.code == 206)) prefetch(sid, up, headers)

            // Sunucu Range'i yok saydıysa (200 döndüyse) istenen aralığı biz keseriz
            if (range != null && r.code == 200) {
                val m = Regex("""bytes=(\d*)-(\d*)""").find(range)
                val total = r.body.size
                val st = m?.groupValues?.get(1)?.toIntOrNull()
                val en = m?.groupValues?.get(2)?.toIntOrNull()
                if (m != null && (st != null || en != null)) {
                    val from = st ?: (total - (en ?: 0)).coerceAtLeast(0)
                    val to = if (st != null) (en ?: (total - 1)).coerceAtMost(total - 1) else total - 1
                    if (from in 0..to) {
                        send(out, 206, r.type, r.body.copyOfRange(from, to + 1), "bytes $from-$to/$total", headOnly)
                        return
                    }
                }
            }
            send(out, r.code, r.type, r.body, r.range, headOnly)
        } catch (e: Exception) {
            Log.d(TAG, "istemci hata ${e.javaClass.simpleName}")
        } finally {
            try {
                sock.close()
            } catch (e: Exception) {
            }
        }
    }
}

class DiziLife : MainAPI() {
    override var mainUrl = DomainAyar.url("DiziLife", "https://dizi92.life")
    override var name = "DiziLife"
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val ua =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    // true: bağlantı bulunamazsa kaynak listesine "DEBUG ..." satırı ekler
    private val debug = true

    private val tmdbKey = "000316508321ce461cf81e7c6815eec7"

    private val cf = CloudflareKiller()

    // Video akış sunucusu: yalnızca son çare. Normalde adres oynatıcı sayfasından otomatik bulunur.
    private val streamHost = "https://one.makesomthingup.click"

    // Son çalışan akış sunucusu (oynatıcı sayfasından okunduğunda güncellenir)
    @Volatile
    private var lastStreamHost: String? = null

    /** Oynatıcı sayfasından/şifreli ayardan akış sunucusunu bulur, çalışanı doğrular. */
    private suspend fun findStreamMaster(id: String, ph: String, dec: String?, iframeUrl: String): String {
        val playerOrigin = Regex("""^(https?://[^/]+)""").find(iframeUrl)?.groupValues?.get(1) ?: iframeUrl
        val hdr = mapOf("User-Agent" to ua, "Referer" to iframeUrl, "Origin" to playerOrigin)
        val candidates = LinkedHashSet<String>()
        val text = unescape(ph) + "\n" + (dec ?: "")
        // 1) sayfada / ayarda "<host>/<id>/..." şeklinde geçen adresler
        Regex("""(https?://[^/"'\s\\<>]+)/""" + id).findAll(text).forEach { candidates.add(it.groupValues[1]) }
        // 2) daha önce çalışmış sunucu, 3) son çare: sabit adres
        lastStreamHost?.let { candidates.add(it) }
        candidates.add(streamHost)
        for (c in candidates) {
            val url = "$c/$id/master.m3u8"
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                DiziLifeProxy.getText(url, hdr, null)
            }
            if (r != null && r.first == 200 && r.second.contains("#EXTM3U")) {
                d("akis host bulundu $c")
                lastStreamHost = c
                return url
            }
        }
        d("akis host dogrulanamadi, ilk aday: ${candidates.first()}")
        return "${candidates.first()}/$id/master.m3u8"
    }

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Ana Sayfa",
        "$mainUrl/filmler" to "Filmler",
        "$mainUrl/diziler" to "Diziler"
    )

    private fun d(m: String) {
        Log.d("DiziLifeDbg", m)
    }

    private fun rethrow(e: Exception) {
        if (e is java.util.concurrent.CancellationException) throw e
    }

    // ---------------- Yardımcılar ----------------

    private fun isCf(code: Int, t: String): Boolean =
        code == 403 || code == 503 ||
            (t.length < 30_000 && (t.contains("Just a moment", true) || t.contains("cf-chl", true)))

    private fun pageOk(code: Int, t: String): Boolean = code in 200..399 && !isCf(code, t)

    // 404/410: sayfa gerçekten yok, tekrar denemeye gerek yok
    private fun pageFinal(code: Int): Boolean = code == 404 || code == 410

    /**
     * Sayfa çeker. 520/5xx, Cloudflare engeli veya ağ hatasında sırayla farklı yöntemleri dener:
     * 1) normal istek, 2) tarayıcı başlıklarıyla, 3) Referer olmadan, 4) Cloudflare çözücüyle.
     * Hepsi olmazsa kısa beklemeyle bir tur daha dener.
     */
    // Eski/başka numaralı alan adlarını (dizi90.life ...) güncel alan adına çevirir
    private fun rewriteDomain(u: String): String =
        Regex("""^https?://(?:www\.)?dizi\d+\.life""").replace(u, mainUrl.trimEnd('/'))

    private suspend fun fetchFull(url0: String, referer0: String? = null): Pair<Int, String> {
        val url = rewriteDomain(url0)
        val referer = referer0?.let { rewriteDomain(it) }
        val h = mapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9")
        val hb = h + mapOf(
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            "Upgrade-Insecure-Requests" to "1",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "same-origin"
        )
        var last: Pair<Int, String>? = null

        suspend fun viaOwnClient(target: String, hh: Map<String, String>, ref: String?): Pair<Int, String>? =
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                DiziLifeProxy.getText(target, hh, ref)
            }

        for (round in 0 until 2) {
            if (round > 0) kotlinx.coroutines.delay(700)

            // 1) normal istek (DNS sorunu varsa önce DoH'lu istemci)
            if (DiziLifeProxy.dnsTrouble()) {
                val r = viaOwnClient(url, h, referer)
                if (r != null) {
                    if (pageOk(r.first, r.second) || pageFinal(r.first)) return r
                    last = r
                }
            }
            try {
                val r = app.get(url, headers = h, referer = referer)
                if (pageOk(r.code, r.text) || pageFinal(r.code)) return r.code to r.text
                last = r.code to r.text
                d("sayfa kod=${r.code} tur=$round $url")
            } catch (e: Exception) {
                rethrow(e)
                d("fetch hata ${e.javaClass.simpleName} $url")
                if (e is java.io.IOException) {
                    val alt = viaOwnClient(url, h, referer)
                    if (alt != null) {
                        if (pageOk(alt.first, alt.second) || pageFinal(alt.first)) {
                            d("DoH ile alindi $url")
                            return alt
                        }
                        last = alt
                    }
                }
            }

            // 2) tarayıcı başlıklarıyla
            val b = viaOwnClient(url, hb, referer)
            if (b != null) {
                if (pageOk(b.first, b.second) || pageFinal(b.first)) {
                    d("tarayici basliklariyla alindi $url")
                    return b
                }
                last = b
            }

            // 3) Referer olmadan
            val c = viaOwnClient(url, hb, null)
            if (c != null) {
                if (pageOk(c.first, c.second) || pageFinal(c.first)) {
                    d("referer'siz alindi $url")
                    return c
                }
                last = c
            }

            // 4) Cloudflare çözücü
            try {
                val r2 = app.get(url, headers = h, referer = referer, interceptor = cf)
                if (pageOk(r2.code, r2.text) || pageFinal(r2.code)) return r2.code to r2.text
                last = r2.code to r2.text
            } catch (e: Exception) {
                rethrow(e)
            }
        }

        // Hepsi başarısızsa: site yeni numaralı alan adına (dizi92.life ...) taşınmış olabilir
        val lc = last?.first ?: 0
        val m = Regex("""^(https?://(?:www\.)?dizi)(\d+)(\.life)""").find(url)
        if (m != null && (lc == 0 || lc >= 500)) {
            val n = m.groupValues[2].toInt()
            for (k in listOf(n + 1, n + 2, n + 3, n - 1)) {
                if (k <= 0) continue
                val base = m.groupValues[1] + k + m.groupValues[3]
                val home = viaOwnClient("$base/", hb, null) ?: continue
                if (home.first == 200 && home.second.length > 3000 && home.second.contains("/dizi/")) {
                    d("yeni alan adi bulundu $base")
                    mainUrl = base
                    val newUrl = url.replaceFirst(m.value, base)
                    val r = viaOwnClient(newUrl, hb, "$base/")
                    if (r != null && (pageOk(r.first, r.second) || pageFinal(r.first))) return r
                    break
                }
            }
        }
        return last ?: (0 to "")
    }

    private suspend fun fetch(url: String, referer: String? = null): String = fetchFull(url, referer).second

    private fun abs(u: String): String = when {
        u.startsWith("http") -> u
        u.startsWith("//") -> "https:$u"
        u.startsWith("/") -> "$mainUrl$u"
        else -> "$mainUrl/$u"
    }

    private fun cleanImg(u: String?): String? =
        u?.substringBefore("#")?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("data:") }?.let { abs(it) }

    private fun unescape(s: String): String =
        s.replace("\\/", "/").replace("\\u0026", "&").replace("\\\"", "\"").replace("&amp;", "&")

    private fun humanize(slug: String): String =
        slug.split("-").filter { it.isNotBlank() }.joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }

    private fun cleanTitle(t: String): String =
        t.substringBefore(" | ")
            .replace(Regex("""(?i)\s*[-|–]\s*Dizi\s?Life.*$"""), "")
            .replace(Regex("""\s+[iİıI]zle\b.*$""", RegexOption.IGNORE_CASE), "")
            .trim()

    // ---------------- Kartlar ----------------

    private val filmPathRe = Regex("""^/film/([a-z0-9-]+)""")
    private val diziPathRe = Regex("""^/dizi/([a-z0-9-]+)""")

    private class Card(val url: String, val title: String, val poster: String?, val movie: Boolean, val score: Int)

    private fun cardsOf(doc: Document): List<SearchResponse> {
        val best = LinkedHashMap<String, Card>()
        for (a in doc.select("a[href]")) {
            val path = a.attr("href").substringBefore("?").substringBefore("#")
                .replace(Regex("^https?://[^/]+"), "")
            val fm = filmPathRe.find(path)
            val dm = diziPathRe.find(path)
            val slug: String
            val url: String
            val movie: Boolean
            if (fm != null) {
                slug = fm.groupValues[1]
                url = "$mainUrl/film/$slug"
                movie = true
            } else if (dm != null) {
                slug = dm.groupValues[1]
                url = "$mainUrl/dizi/$slug"
                movie = false
            } else continue
            val img = a.selectFirst("img")
            val src = cleanImg(img?.attr("src")) ?: cleanImg(img?.attr("data-src"))
            var title = img?.attr("alt")?.trim().orEmpty()
            if (title.isBlank()) title = a.selectFirst("div.font-semibold")?.text()?.trim().orEmpty()
            if (title.isBlank()) title = a.attr("title").trim()
            val real = title.isNotBlank()
            if (!real) title = humanize(slug)
            val score = (if (src != null) 2 else 0) + (if (real) 1 else 0)
            val old = best[url]
            if (old == null || score > old.score) best[url] = Card(url, title, src ?: old?.poster, movie, score)
        }
        return best.values.map { c ->
            if (c.movie) newMovieSearchResponse(c.title, c.url, TvType.Movie) { this.posterUrl = c.poster }
            else newTvSeriesSearchResponse(c.title, c.url, TvType.TvSeries) { this.posterUrl = c.poster }
        }
    }

    private val firstPageKeys = ConcurrentHashMap<String, Set<String>>()
    private val pageCache = ConcurrentHashMap<String, Pair<Long, List<SearchResponse>>>()

    private suspend fun cachedCards(url: String): List<SearchResponse> {
        val now = System.currentTimeMillis()
        val c = pageCache[url]
        if (c != null && now - c.first < 15 * 60_000L) return c.second
        val l = cardsOf(org.jsoup.Jsoup.parse(fetch(url), mainUrl))
        if (l.isNotEmpty()) pageCache[url] = now to l
        return l
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val base = request.data
        val url = if (page <= 1) base else base + (if (base.contains("?")) "&" else "?") + "page=$page"
        val list = cachedCards(url)
        val keys = list.map { it.url }.toSet()
        if (page <= 1) {
            firstPageKeys[base] = keys
        } else if (list.isEmpty() || firstPageKeys[base]?.containsAll(keys) == true) {
            return newHomePageResponse(HomePageList(request.name, emptyList()), false)
        }
        d("anasayfa ${request.name} sayfa=$page kart=${list.size}")
        return newHomePageResponse(
            list = HomePageList(name = request.name, list = list, isHorizontalImages = false),
            hasNext = base != "$mainUrl/"
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val list = cardsOf(org.jsoup.Jsoup.parse(fetch("$mainUrl/ara?q=$q"), mainUrl))
        d("arama '$query' sonuc=${list.size}")
        return list
    }

    // ---------------- TMDB ----------------

    private class Tm(
        val id: Int,
        val overview: String?,
        val poster: String?,
        val backdrop: String?,
        val year: Int?,
        val genres: List<String>,
        val seasons: List<Int>,
        val runtime: Int?
    )

    private class TSeason(val eps: Map<Int, JSONObject>, val poster: String?)

    private fun jStr(o: JSONObject?, k: String): String? {
        if (o == null) return null
        val s = o.optString(k, "")
        return if (s.isBlank() || s == "null") null else s
    }

    private suspend fun tmdbGet(path: String, language: String = "tr-TR"): JSONObject? {
        if (tmdbKey.isBlank()) return null
        return try {
            val sep = if (path.contains("?")) "&" else "?"
            JSONObject(
                app.get(
                    "https://api.themoviedb.org/3$path${sep}api_key=$tmdbKey&language=$language",
                    headers = mapOf("User-Agent" to ua)
                ).text
            )
        } catch (e: Exception) {
            rethrow(e)
            null
        }
    }

    private fun normT(s: String): String =
        s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9ğüşıöç]"), "")

    private suspend fun tmdbFind(title: String, movie: Boolean): Tm? {
        if (title.isBlank()) return null
        val kind = if (movie) "movie" else "tv"
        val nameKey = if (movie) "title" else "name"
        val origKey = if (movie) "original_title" else "original_name"
        val dateKey = if (movie) "release_date" else "first_air_date"
        val q = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
        val res = tmdbGet("/search/$kind?query=$q&include_adult=false")?.optJSONArray("results") ?: return null
        if (res.length() == 0) return null
        val nt = normT(title)
        var pick: JSONObject? = null
        for (i in 0 until res.length()) {
            val o = res.optJSONObject(i) ?: continue
            if (normT(o.optString(nameKey, "")) == nt || normT(o.optString(origKey, "")) == nt) {
                pick = o
                break
            }
        }
        if (pick == null) pick = res.optJSONObject(0)
        val p = pick ?: return null
        val id = p.optInt("id", 0)
        if (id == 0) return null
        val det = tmdbGet("/$kind/$id") ?: p
        var overview = jStr(det, "overview")
        if (overview == null) overview = jStr(tmdbGet("/$kind/$id", "en-US"), "overview")
        val genres = ArrayList<String>()
        det.optJSONArray("genres")?.let { g ->
            for (i in 0 until g.length()) jStr(g.optJSONObject(i), "name")?.let { genres.add(it) }
        }
        val seasons = ArrayList<Int>()
        det.optJSONArray("seasons")?.let { s ->
            for (i in 0 until s.length()) {
                val n = s.optJSONObject(i)?.optInt("season_number", 0) ?: 0
                if (n > 0) seasons.add(n)
            }
        }
        return Tm(
            id,
            overview,
            jStr(det, "poster_path")?.let { "https://image.tmdb.org/t/p/w500$it" },
            jStr(det, "backdrop_path")?.let { "https://image.tmdb.org/t/p/w780$it" },
            jStr(det, dateKey)?.take(4)?.toIntOrNull(),
            genres,
            seasons,
            det.optInt("runtime", 0).takeIf { it > 0 }
        )
    }

    private suspend fun tmdbSeason(id: Int, season: Int): TSeason? {
        val tr = tmdbGet("/tv/$id/season/$season") ?: return null
        val arr = tr.optJSONArray("episodes") ?: return null
        val map = HashMap<Int, JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            map[o.optInt("episode_number", -1)] = o
        }
        if (map.values.any { jStr(it, "overview") == null }) {
            val en = tmdbGet("/tv/$id/season/$season", "en-US")?.optJSONArray("episodes")
            if (en != null) {
                for (i in 0 until en.length()) {
                    val eo = en.optJSONObject(i) ?: continue
                    val tgt = map[eo.optInt("episode_number", -1)] ?: continue
                    if (jStr(tgt, "overview") == null) jStr(eo, "overview")?.let { tgt.put("overview", it) }
                    if (jStr(tgt, "still_path") == null) jStr(eo, "still_path")?.let { tgt.put("still_path", it) }
                }
            }
        }
        return TSeason(map, jStr(tr, "poster_path")?.let { "https://image.tmdb.org/t/p/w300$it" })
    }

    // ---------------- Film / Dizi sayfası ----------------

    override suspend fun load(url: String): LoadResponse? {
        val u = abs(url).substringBefore("?").substringBefore("#").trimEnd('/')
        if (u.contains("/film/")) return loadMovie(u)
        val series = Regex("""^(https?://[^/]+/dizi/[^/]+)""").find(u)?.groupValues?.get(1) ?: u
        return loadSeries(series)
    }

    private suspend fun loadMovie(pageUrl: String): LoadResponse? {
        val pg = fetchFull(pageUrl, "$mainUrl/")
        val raw = pg.second
        if (raw.isBlank() || pg.first == 404) return null
        val doc = org.jsoup.Jsoup.parse(raw, mainUrl)
        fun meta(p: String) = doc.selectFirst("meta[property=$p]")?.attr("content")?.trim()
        val title = cleanTitle(
            meta("og:title") ?: doc.selectFirst("title")?.text() ?: humanize(pageUrl.substringAfter("/film/"))
        )
        val sitePoster = cleanImg(meta("og:image"))
        val sitePlot = meta("og:description") ?: doc.selectFirst("meta[name=description]")?.attr("content")
        val tm = tmdbFind(title, true)
        return newMovieLoadResponse(title, pageUrl, TvType.Movie, pageUrl) {
            this.posterUrl = tm?.poster ?: sitePoster
            this.backgroundPosterUrl = tm?.backdrop
            this.plot = tm?.overview ?: sitePlot
            this.year = tm?.year
            if (tm != null && tm.genres.isNotEmpty()) this.tags = tm.genres
            this.duration = tm?.runtime
        }
    }

    private suspend fun loadSeries(pageUrl: String): LoadResponse? {
        val slug = pageUrl.substringAfter("/dizi/")
        val raw = fetch(pageUrl, "$mainUrl/")
        if (raw.isBlank()) return null
        val html = unescape(raw)
        val doc = org.jsoup.Jsoup.parse(raw, mainUrl)
        fun meta(p: String) = doc.selectFirst("meta[property=$p]")?.attr("content")?.trim()

        val title = cleanTitle(meta("og:title") ?: doc.selectFirst("title")?.text() ?: humanize(slug))
        val sitePoster = cleanImg(meta("og:image"))
        val sitePlot = meta("og:description") ?: doc.selectFirst("meta[name=description]")?.attr("content")
        val tm = tmdbFind(title, false)

        // Bölüm adresi: /dizi/<slug>/sezon/<s>/bolum/<e>
        val epRe = Regex("""/dizi/${Regex.escape(slug)}/sezon/(\d+)/bolum/(\d+)""")
        val found = LinkedHashSet<Pair<Int, Int>>()
        epRe.findAll(html).forEach { found.add(it.groupValues[1].toInt() to it.groupValues[2].toInt()) }
        d("dizi=$slug site bolum=${found.size} tmdb=${tm?.id}")

        val fromTmdb = found.isEmpty()
        val needed = (if (fromTmdb) (tm?.seasons ?: emptyList()) else found.map { it.first }.distinct()).sorted()
        val seasonMap = HashMap<Int, TSeason>()
        if (tm != null) {
            val got = needed.amap { sn -> sn to withTimeoutOrNull(6000L) { tmdbSeason(tm.id, sn) } }
            for ((sn, ts) in got) if (ts != null) seasonMap[sn] = ts
        }
        val pairs: List<Pair<Int, Int>> = if (!fromTmdb) {
            found.sortedWith(compareBy({ it.first }, { it.second }))
        } else {
            val l = ArrayList<Pair<Int, Int>>()
            for ((sn, ts) in seasonMap.toSortedMap()) for (en in ts.eps.keys.sorted()) if (en > 0) l.add(sn to en)
            l
        }

        val today = Date().time
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val episodes = ArrayList<Episode>()
        for ((s, e) in pairs) {
            val ts = seasonMap[s]
            val j = ts?.eps?.get(e)
            val air = jStr(j, "air_date")
            val airMs: Long? = air?.let {
                try {
                    df.parse(it)?.time
                } catch (ex: Exception) {
                    null
                }
            }
            if (fromTmdb && airMs != null && airMs > today) continue
            val still = jStr(j, "still_path")?.let { "https://image.tmdb.org/t/p/w300$it" }
            val epName = jStr(j, "name")
            val epDesc = jStr(j, "overview")
            val epRun = j?.optInt("runtime", 0)?.takeIf { it > 0 }
            episodes.add(
                newEpisode("$pageUrl/sezon/$s/bolum/$e") {
                    this.season = s
                    this.episode = e
                    if (epName != null) this.name = epName
                    if (epDesc != null) this.description = epDesc
                    this.posterUrl = still ?: ts?.poster
                    if (epRun != null) this.runTime = epRun
                    if (airMs != null) this.date = airMs
                }
            )
        }
        d("toplam bolum=${episodes.size}")

        return newTvSeriesLoadResponse(title, pageUrl, TvType.TvSeries, episodes) {
            this.posterUrl = tm?.poster ?: sitePoster
            this.backgroundPosterUrl = tm?.backdrop
            this.plot = tm?.overview ?: sitePlot
            this.year = tm?.year
            if (tm != null && tm.genres.isNotEmpty()) this.tags = tm.genres
        }
    }

    // ---------------- Oynatma ----------------
    // Bölüm / film sayfası -> iframe -> oynatıcı sayfası. Oynatıcıdaki yapılandırma şifreli:
    // atob fonksiyonuna iki değer verilir (ters çevrilmiş base64): şifreli metin ve parola.
    // OpenSSL biçimi (Salted__ + 8 bayt tuz), EVP_BytesToKey (MD5) + AES-256-CBC.

    private fun b64(s: String): ByteArray {
        var c = s.replace('-', '+').replace('_', '/').replace(Regex("[^A-Za-z0-9+/]"), "")
        while (c.length % 4 != 0) c += "="
        return Base64.decode(c, Base64.DEFAULT)
    }

    private fun revB64(s: String): ByteArray = b64(s.reversed())

    private fun evpKeyIv(pass: ByteArray, salt: ByteArray): Pair<ByteArray, ByteArray> {
        val md = MessageDigest.getInstance("MD5")
        var prev = ByteArray(0)
        var total = ByteArray(0)
        while (total.size < 48) {
            md.reset()
            if (prev.isNotEmpty()) md.update(prev)
            md.update(pass)
            md.update(salt)
            prev = md.digest()
            total += prev
        }
        return total.copyOfRange(0, 32) to total.copyOfRange(32, 48)
    }

    private fun decryptConfig(playerHtml: String): String? {
        val fn = Regex("""var\s+([a-zA-Z0-9_$]+)\s*=\s*function\(s\)\{return atob""")
            .find(playerHtml)?.groupValues?.get(1) ?: return null
        val vals = Regex(Regex.escape(fn) + """\("([^"]+)"\)""").findAll(playerHtml)
            .map { it.groupValues[1] }.toList()
        if (vals.size < 2) return null
        var data = revB64(vals[0])
        // Yeni oynatıcıda veri bir kat daha base64 (ters çevrilmiş base64 -> "U2FsdGVk..." metni)
        if (!(data.size > 8 && String(data, 0, 8, Charsets.ISO_8859_1) == "Salted__")) {
            data = b64(String(data, Charsets.ISO_8859_1).trim())
        }
        val pass = revB64(vals[1])
        if (data.size < 17) return null
        val salt = data.copyOfRange(8, 16)
        val ct = data.copyOfRange(16, data.size)
        val (key, iv) = evpKeyIv(pass, salt)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private suspend fun resolvePlayer(
        iframeUrl: String,
        referer: String,
        callback: (ExtractorLink) -> Unit,
        info: StringBuilder
    ): Boolean {
        val first = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            DiziLifeProxy.getText(
                iframeUrl,
                mapOf("User-Agent" to ua, "Accept-Language" to "tr-TR,tr;q=0.9"),
                referer
            )
        }
        val ph = if (first != null && first.first == 200 && first.second.isNotBlank() && !isCf(first.first, first.second)) {
            first.second
        } else {
            fetch(iframeUrl, referer)
        }
        info.append("oynatici len=${ph.length} ")
        if (ph.isBlank()) return false

        var master: String? = null
        var decText: String? = null
        try {
            val dec = decryptConfig(ph)
            decText = dec
            val fileMatch = dec?.let { Regex("""file:\s*["']([^"']+)["']""").find(it) }
            master = fileMatch?.groupValues?.get(1)?.substringBefore("?")
            info.append("sifre=${if (master != null) "ok" else "yok"} ")
        } catch (e: Exception) {
            rethrow(e)
            d("cozme hata ${e.javaClass.simpleName} ${e.message}")
            info.append("sifre hata ${e.javaClass.simpleName} ")
        }
        if (master == null) {
            master = Regex("""https?://[^"'\s\\<>]+\.m3u8[^"'\s\\<>]*""").find(unescape(ph))?.value
        }
        // Sayfadan okunan akış sunucusunu hatırla
        master?.let { m ->
            Regex("""^(https?://[^/]+)""").find(m)?.groupValues?.get(1)?.let { lastStreamHost = it }
        }
        // Şifre çözülemezse: oynatıcı adresindeki kimlik, video adresinin kimliğiyle aynı
        // (örn. /player/<id>  ->  <akisHost>/<id>/master.m3u8). Sunucu adresi sayfadan bulunur.
        if (master == null) {
            val id = Regex("""/player/([A-Za-z0-9_-]+)""").find(iframeUrl)?.groupValues?.get(1)
            if (id != null) {
                master = findStreamMaster(id, ph, decText, iframeUrl)
                info.append("id-link ")
            }
        }
        if (master == null) return false

        // Akış sunucusu (m3u8) isteği oynatıcı sayfasından geliyormuş gibi bekliyor:
        // Origin = oynatıcı alan adı, Referer = oynatıcı sayfası. Siteyi gönderirsek 502 dönüyor.
        val playerOrigin = Regex("""^(https?://[^/]+)""").find(iframeUrl)?.groupValues?.get(1) ?: iframeUrl
        val hdr = mapOf("User-Agent" to ua, "Referer" to iframeUrl, "Origin" to playerOrigin)

        // Video sunucusu arızalıysa (5xx) bozuk bağlantı yerine açık bir uyarı göster
        var code = 0
        for (attempt in 0 until 3) {
            if (attempt > 0) kotlinx.coroutines.delay(1000)
            code = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                DiziLifeProxy.getText(master, hdr, null)
            }?.first ?: 0
            if (code < 500) break
        }
        if (code >= 500) {
            d("video sunucusu arizali kod=$code $master")
            callback(
                newExtractorLink(
                    name,
                    "Video sunucusu arızalı ($code), sonra tekrar dene",
                    "https://debug.invalid/x.m3u8",
                    ExtractorLinkType.M3U8
                ) {
                    this.referer = ""
                    this.quality = Qualities.Unknown.value
                }
            )
            return true
        }

        // Yerel proxy: 502/kopma olursa kendi içinde yeniden dener (ileri sarmada hata vermez)
        val local = DiziLifeProxy.wrap(master, hdr)
        info.append(if (local != null) "proxy " else "direkt ")
        callback(
            newExtractorLink(name, "$name 1080p Türkçe Dublaj / Altyazı", local ?: master, ExtractorLinkType.M3U8) {
                this.referer = iframeUrl
                this.quality = Qualities.P1080.value
                this.headers = hdr
            }
        )
        return true
    }

    private suspend fun debugLink(callback: (ExtractorLink) -> Unit, text: String) {
        callback(
            newExtractorLink(name, "DEBUG $text".take(600), "https://debug.invalid/x.m3u8", ExtractorLinkType.M3U8) {
                this.referer = ""
                this.quality = Qualities.Unknown.value
            }
        )
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val info = StringBuilder()
        val page = data.split("|").first().trim()
        val pg = fetchFull(page, "$mainUrl/")
        info.append("sayfa=${pg.first}/${pg.second.length} ")
        if (pg.first != 200) info.append("govde=${pg.second.take(30).replace('\n', ' ')} url=${page.takeLast(40)} ")
        val html = unescape(pg.second)

        val iframes = Regex("""(?i)<iframe[^>]+(?:src|data-src)\s*=\s*["']((?:https?:)?//[^"']+)["']""")
            .findAll(html).map { m ->
                val u = m.groupValues[1]
                if (u.startsWith("//")) "https:$u" else u
            }.distinct().toList()
        d("iframe=${iframes.size} ${iframes.take(3).joinToString(" | ") { it.take(80) }}")
        info.append("iframe=${iframes.size} ")

        var ok = false
        for (f in iframes.take(4)) {
            val got = try {
                resolvePlayer(f, page, callback, info)
            } catch (e: Exception) {
                rethrow(e)
                d("oynatici hata ${e.javaClass.simpleName}")
                false
            }
            if (got) {
                ok = true
                continue
            }
            // şifre çözülemediyse CloudStream'in hazır çıkarıcılarına bırak
            try {
                loadExtractor(f, "$mainUrl/", subtitleCallback) { l ->
                    callback(l)
                    ok = true
                }
            } catch (e: Exception) {
                rethrow(e)
            }
        }

        if (!ok && debug) {
            debugLink(callback, info.toString())
            return true
        }
        return ok
    }
}
