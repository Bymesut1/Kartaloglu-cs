package com.bymesut1.common

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.Plugin
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Tüm eklentilerin ortak "Alan Adı & Ayarlar" ekranı. Her .cs3 içine ayrı ayrı derlenir. */
object DomainAyar {
    private const val DOMAINS_JSON =
        "https://raw.githubusercontent.com/Bymesut1/Kartaloglu-cs/main/domains.json"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
    private val ACCENT = Color.parseColor("#FFB300")
    private val CARD = Color.parseColor("#1B1E27")
    private val GRAY = Color.parseColor("#9AA0AE")

    private var prefs: SharedPreferences? = null
    private val defaults = HashMap<String, String>()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("bymesut1_domains", Context.MODE_PRIVATE)
    }

    /** Kayıtlı adres; yoksa koddaki varsayılan. Kodun varsayılanı değiştiyse eski kayıt yok sayılır. */
    fun url(key: String, def: String): String {
        defaults[key] = def
        val saved = prefs?.getString("url_$key", null) ?: return def
        return if (prefs?.getString("def_$key", null) == def) saved else def
    }

    /** Başında www olmadan alan adı. */
    fun host(key: String, def: String): String = hostOf(url(key, def))

    private fun hostOf(url: String): String =
        runCatching { URL(url).host.lowercase().removePrefix("www.") }.getOrDefault("")

    private fun save(key: String, value: String) {
        prefs?.edit()?.putString("url_$key", value)?.putString("def_$key", defaults[key])?.apply()
    }

    private fun reset(key: String) {
        prefs?.edit()?.remove("url_$key")?.remove("def_$key")?.apply()
    }

    private fun enabled(key: String) = prefs?.getBoolean("on_$key", true) ?: true

    fun kur(
        plugin: Plugin,
        context: Context,
        key: String,
        create: () -> MainAPI,
        extra: ((Context) -> Unit)? = null
    ) {
        init(context)
        val api = create()
        if (enabled(key)) plugin.registerMainAPI(api)
        plugin.openSettings = { ctx -> show(ctx, key, api, extra) }
    }

    private fun normalize(input: String): String? {
        var s = input.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return runCatching {
            val u = URL(s)
            if (!u.host.contains('.') || u.host.contains(' ')) null else "${u.protocol}://${u.authority}"
        }.getOrNull()
    }

    /** "www.dizi89.life" -> "dizi" : yönlendirmenin aynı siteye gittiğini anlamak için. */
    private fun brand(url: String): String {
        val parts = hostOf(url).split('.')
        return parts.getOrElse(parts.size - 2) { "" }.filter { it.isLetter() }
    }

    private fun connect(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("User-Agent", UA)
        }

    /** Adres çalışıyorsa (yönlendirmeler izlenerek) son adresi döndürür. */
    private fun probe(start: String): String? = runCatching {
        var current = start
        repeat(6) {
            val c = connect(current)
            val code = c.responseCode
            val location = c.getHeaderField("Location")
            val cloudflare = c.getHeaderField("Server")?.contains("cloudflare", true) == true
            c.disconnect()
            if (code in 300..399 && location != null) {
                current = URL(URL(current), location).toString()
            } else {
                val ok = code in 200..299 || (cloudflare && (code == 403 || code == 503))
                return@runCatching if (ok) normalize(current) else null
            }
        }
        null
    }.getOrNull()

    private fun listed(key: String): String? = runCatching {
        val c = connect("$DOMAINS_JSON?t=${System.currentTimeMillis()}")
        val text = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        normalize(JSONObject(text).optString(key))
    }.getOrNull()

    /** Sonuç: (yeni adres veya null, ekranda gösterilecek mesaj) */
    private fun scan(key: String, current: String): Pair<String?, String> {
        val def = defaults[key] ?: current
        val remote = listed(key)?.takeIf { it != def }
        for (candidate in listOfNotNull(remote, current, def).distinct()) {
            val found = probe(candidate) ?: continue
            if (hostOf(found) != hostOf(candidate) && brand(found) != brand(def)) continue
            return if (found == current) null to "✓ Adres çalışıyor, değişiklik yok"
            else found to "✓ Adres güncellendi: $found"
        }
        return null to "✗ Erişilemedi, adres değiştirilmedi. Elle düzenleyebilirsiniz."
    }

    private fun show(ctx: Context, key: String, api: MainAPI, extra: ((Context) -> Unit)?) {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun bg(color: Int, radius: Int = 24) = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }
        fun text(value: String, size: Float, color: Int) = TextView(ctx).apply {
            text = value
            textSize = size
            setTextColor(color)
        }
        fun params(top: Int = 12) = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }
        fun button(label: String, color: Int = CARD, textColor: Int = Color.WHITE, click: (View) -> Unit) =
            Button(ctx).apply {
                text = label
                isAllCaps = false
                setTextColor(textColor)
                background = bg(color)
                setOnClickListener(click)
            }

        val dialog = Dialog(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(Color.parseColor("#0F1117"), 28)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        root.addView(text(api.name, 22f, ACCENT))
        root.addView(text("Alan Adı & Ayarlar", 16f, Color.WHITE))
        root.addView(
            text("Adres değiştiğinde 'Düzenle' ile güncelleyebilir veya otomatik tarama yapabilirsiniz.", 13f, GRAY),
            params(8)
        )

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(CARD, 18)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val toggle = Switch(ctx).apply {
            text = "Sağlayıcı açık"
            setTextColor(Color.WHITE)
            isChecked = enabled(key)
            setOnCheckedChangeListener { _, on ->
                prefs?.edit()?.putBoolean("on_$key", on)?.apply()
                Toast.makeText(ctx, "CloudStream'i kapatıp açınca uygulanır", Toast.LENGTH_LONG).show()
            }
        }
        val address = text(api.mainUrl, 14f, GRAY)
        card.addView(toggle)
        card.addView(address, params(6))
        root.addView(card, params(16))

        val status = text("Alan adını test etmek için tarayın.", 13f, GRAY)

        fun setAddress(value: String) {
            api.mainUrl = value
            address.text = value
        }

        root.addView(button("Düzenle ✎") {
            val input = EditText(ctx).apply {
                setText(api.mainUrl)
                setSingleLine()
                setTextColor(Color.WHITE)
                background = bg(CARD, 14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            val edit = Dialog(ctx)
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = bg(Color.parseColor("#151821"), 24)
                setPadding(dp(20), dp(20), dp(20), dp(20))
            }
            box.addView(text("Yeni çalışan alan adını girin:", 15f, Color.WHITE))
            box.addView(input, params())
            box.addView(button("✓ Kaydet", Color.WHITE, Color.BLACK) {
                val value = normalize(input.text.toString())
                if (value == null) {
                    Toast.makeText(ctx, "Geçersiz adres", Toast.LENGTH_SHORT).show()
                } else {
                    save(key, value)
                    setAddress(value)
                    status.text = "✓ Kaydedildi. CloudStream'i kapatıp açın."
                    edit.dismiss()
                }
            }, params())
            box.addView(button("İptal") { edit.dismiss() }, params(8))
            edit.setContentView(box)
            edit.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            edit.show()
        }, params())

        root.addView(status, params())

        root.addView(button("⚡ Otomatik Tara ve Güncelle") { view ->
            view.isEnabled = false
            status.text = "Taranıyor..."
            val current = api.mainUrl
            Thread {
                val (found, message) = scan(key, current)
                Handler(Looper.getMainLooper()).post {
                    if (found != null) {
                        save(key, found)
                        setAddress(found)
                    }
                    status.text = if (found != null) "$message\nCloudStream'i kapatıp açın." else message
                    view.isEnabled = true
                }
            }.start()
        }, params())

        root.addView(button("🧹 Varsayılan adrese dön") {
            reset(key)
            setAddress(defaults[key] ?: api.mainUrl)
            status.text = "✓ Varsayılana dönüldü. CloudStream'i kapatıp açın."
        }, params(8))

        if (extra != null) {
            root.addView(button("🎛 İçerik ayarları") { extra(ctx) }, params(8))
        }

        root.addView(button("✓ Kaydet ve Kapat", ACCENT, Color.BLACK) { dialog.dismiss() }, params(16))

        dialog.setContentView(ScrollView(ctx).apply { addView(root) })
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()
        dialog.window?.setLayout(
            (ctx.resources.displayMetrics.widthPixels * 0.92).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
}
