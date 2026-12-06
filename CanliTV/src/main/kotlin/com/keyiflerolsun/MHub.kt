package com.keyiflerolsun

import android.util.Log
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * "mhub" canlı TV altyapısı (geil.win HAR'ından çıkarıldı). Aynı API'yi kullanan siteler:
 * geil.win, geil.app, vavoo.to, kool.to, oha.to, huhu.to
 *
 *  - Katalog : {base}/live/catalog/live/channels.json?region=TR&language=tr&sort=name
 *              &filter[group]=Turkey[&cursor=300]   -> {items:[{id,name,url,tags,ids.tvg,epg[]}], nextCursor}
 *              Sayfa başına 300 kanal; Turkey grubunda ~700 kanal var.
 *  - Çözme   : {base}/live/resolve?region=TR&language=tr&url={base}/live/play/{id}
 *              -> {"url":"http://IP:8008/sunshine/<token>/hls/index.m3u8","live":true,"format":"hls"}
 *              Token her istekte değişiyor; oynatmadan hemen önce çözülmeli, önbelleğe alınmaz.
 *  - Logolar : /live2/logo/{id}.png -> HAR'da hepsi 404, kullanılmıyor.
 *  - Kanal ID'leri geil.win ve geil.app'te aynı. Diğer domainlerde farklıysa sorun olmaz:
 *    her domain kendi kataloğundan eşleştirilir.
 */
object MHub {
    const val TAG = "CANLITV"

    /** Sıra önemli: ilk çalışan domain kullanılır, sonrakiler yedek. */
    val DOMAINS = listOf(
        "https://geil.win",
        "https://geil.app",
        "https://vavoo.to",
        "https://kool.to",
        "https://oha.to",
        "https://huhu.to",
    )

    private const val GROUP = "Turkey"
    private const val CACHE_MS = 10 * 60_000L      // katalog 10 dk önbellekte
    private const val DEAD_MS = 2 * 60_000L        // açılmayan domain 2 dk atlanır

    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36"

    fun apiHeaders(base: String) = mapOf(
        "User-Agent" to UA,
        "Accept" to "application/json, */*",
        "Accept-Language" to "tr-TR,tr;q=0.9,en;q=0.8",
        "Referer" to "$base/",
    )

    // ---------------- Modeller ----------------
    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Epg(
        @JsonProperty("title") val title: String? = null,
        @JsonProperty("start") val start: String? = null,
        @JsonProperty("end") val end: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Item(
        @JsonProperty("id") val id: String? = null,
        @JsonProperty("name") val name: String? = null,
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("epg") val epg: List<Epg>? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Catalog(
        @JsonProperty("items") val items: List<Item>? = null,
        @JsonProperty("nextCursor") val nextCursor: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class Resolved(
        @JsonProperty("url") val url: String? = null,
        @JsonProperty("format") val format: String? = null,
        @JsonProperty("name") val name: String? = null,
    )

    // ---------------- Katalog (önbellekli) ----------------
    private class Cached(val at: Long, val items: List<Item>)

    private val cache = ConcurrentHashMap<String, Cached>()
    private val deadUntil = ConcurrentHashMap<String, Long>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    private fun fresh(base: String): List<Item>? =
        cache[base]?.takeIf { System.currentTimeMillis() - it.at < CACHE_MS }?.items

    suspend fun catalog(base: String): List<Item>? {
        fresh(base)?.let { return it }
        if ((deadUntil[base] ?: 0L) > System.currentTimeMillis()) return cache[base]?.items
        val lock = locks.getOrPut(base) { Mutex() }
        return lock.withLock {
            fresh(base) ?: fetchCatalog(base) ?: cache[base]?.items
        }
    }

    private suspend fun fetchCatalog(base: String): List<Item>? {
        val t0 = System.currentTimeMillis()
        val all = ArrayList<Item>()
        var cursor: String? = null
        for (page in 0 until 8) {
            val u = buildString {
                append("$base/live/catalog/live/channels.json?region=TR&language=tr")
                if (cursor != null) append("&cursor=").append(cursor)
                append("&sort=name&filter%5Bgroup%5D=").append(GROUP)
            }
            val r = runCatching { app.get(u, headers = apiHeaders(base), timeout = 10L) }
                .onFailure { Log.e(TAG, "CATALOG_FAIL $u ${it.javaClass.simpleName}: ${it.message}") }
                .getOrNull() ?: break
            if (r.code !in 200..299) {
                Log.e(TAG, "CATALOG_BAD code=${r.code} $u")
                break
            }
            val c = runCatching { parseJson<Catalog>(r.text) }.getOrNull() ?: break
            val items = c.items.orEmpty()
            all += items
            cursor = c.nextCursor?.takeIf { it.isNotBlank() && it != "null" }
            if (cursor == null || items.isEmpty()) break
        }
        Log.i(TAG, "CATALOG base=$base items=${all.size} ${System.currentTimeMillis() - t0}ms")
        if (all.isEmpty()) {
            deadUntil[base] = System.currentTimeMillis() + DEAD_MS
            return null
        }
        deadUntil.remove(base)
        cache[base] = Cached(System.currentTimeMillis(), all)
        return all
    }

    /** Kanalın bu sitedeki tüm varyantları (A SPOR FHD, A SPOR HD, A SPOR RAW ...), iyi olan önce. */
    fun varyantlar(items: List<Item>, kanal: Kanal): List<Item> =
        items.filter { !it.id.isNullOrBlank() && kanalKey(it.name.orEmpty()) in kanal.anahtarlar }
            .distinctBy { it.id }
            .sortedByDescending { score(it.name.orEmpty()) }

    /** İlk çalışan domainde kanalı bulur. Dönen: (domain, varyantlar). */
    suspend fun bul(kanal: Kanal, toplamMs: Long = 10_000L): Pair<String, List<Item>>? =
        withTimeoutOrNull(toplamMs) {
            for (d in DOMAINS) {
                val cat = catalog(d) ?: continue
                val v = varyantlar(cat, kanal)
                Log.i(TAG, "MATCH kanal=${kanal.ad} base=$d varyant=${v.size} ${v.take(6).map { it.name }}")
                if (v.isNotEmpty()) return@withTimeoutOrNull d to v
            }
            null
        }

    // ---------------- Çözme ----------------
    suspend fun resolve(base: String, id: String): Resolved? {
        val play = URLEncoder.encode("$base/live/play/$id", "UTF-8")
        val r = app.get(
            "$base/live/resolve?region=TR&language=tr&url=$play",
            headers = apiHeaders(base),
            timeout = 6L,
        )
        if (r.code !in 200..299) {
            Log.w(TAG, "RESOLVE_BAD code=${r.code} base=$base id=$id")
            return null
        }
        return runCatching { parseJson<Resolved>(r.text) }.getOrNull()?.takeIf { !it.url.isNullOrBlank() }
    }

    // ---------------- İsim eşleştirme ----------------
    private val TR_MAP = mapOf('Ç' to 'C', 'Ğ' to 'G', 'İ' to 'I', 'Ö' to 'O', 'Ş' to 'S', 'Ü' to 'U')
    private val TR_CHARS = "ÇĞİÖŞÜ"
    private val PREFIX = Regex("""^\s*4K\s*TR\s*:\s*""")
    private val PARENS = Regex("""\([^)]*\)|\[[^\]]*\]""")
    private val NON_ALNUM = Regex("""[^A-Z0-9]+""")
    private val QTOK = Regex(
        """\b(4K|8K|UHD|FHD|HD|SD|RAW|HEVC|H265|H264|FEED|BACKUP|YEDEK|\d{3,4}P|\d+ FPS)\b"""
    )

    private fun translit(s: String) = buildString(s.length) { s.forEach { append(TR_MAP[it] ?: it) } }

    /**
     * Site adını kalite/numara eklerinden arındırıp sıkıştırır:
     *  "4K TR: A SPOR HD (1)" -> "ASPOR",  "CNN T RK HD+ SD (1)" -> "CNNTRK",  "BENGUTURK (7)" -> "BENGUTURK"
     */
    fun kanalKey(name: String): String {
        var s = name.uppercase(Locale.ROOT)
        s = PREFIX.replace(s, "")
        s = PARENS.replace(s, " ")
        s = translit(s)
        s = NON_ALNUM.replace(s, " ").trim()
        s = SPORTS.replace(" $s ", " SPORT ")
        s = QTOK.replace(" $s ", " ")
        return s.replace(" ", "")
    }

    private val SPORTS = Regex("""\bSPORTS\b""")
    private val SPACES = Regex("""\s+""")

    /** Ekranda gösterilecek temiz ad: "4K TR: A SPOR HD (1)" -> "A SPOR" */
    fun temizAd(name: String): String {
        var s = name.uppercase(Locale.ROOT)
        s = PREFIX.replace(s, "")
        s = PARENS.replace(s, " ")
        s = QTOK.replace(" $s ", " ")
        s = s.replace("+", " ")
        return SPACES.replace(s, " ").trim().ifBlank { name.trim() }
    }

    /** Kataloğu kanallara göre gruplar: anahtar -> (görünen ad, varyantlar). A-Z sıralı. */
    data class KanalGrubu(val anahtar: String, val ad: String, val varyantlar: List<Item>)

    fun grupla(items: List<Item>): List<KanalGrubu> =
        items.filter { !it.id.isNullOrBlank() && !it.name.isNullOrBlank() }
            .groupBy { kanalKey(it.name!!) }
            .filterKeys { it.isNotBlank() }
            .map { (k, v) ->
                // Ad için "4K TR:" olmayanı seç: onlarda Türkçe harfler bozuk değil.
                val adKaynak = v.firstOrNull { !it.name!!.uppercase(Locale.ROOT).startsWith("4K TR") } ?: v.first()
                KanalGrubu(k, temizAd(adKaynak.name!!), v.distinctBy { it.id }.sortedByDescending { score(it.name.orEmpty()) })
            }
            .sortedBy { it.ad }

    /** İlk çalışan domainin kataloğu. */
    suspend fun ilkKatalog(toplamMs: Long = 12_000L): Pair<String, List<Item>>? =
        withTimeoutOrNull(toplamMs) {
            for (d in DOMAINS) {
                val c = catalog(d) ?: continue
                return@withTimeoutOrNull d to c
            }
            null
        }

    /**
     * Bizim yazdığımız ad için iki anahtar: Türkçe harf çevrilmiş ("CNNTURK") ve
     * Türkçe harf düşürülmüş ("CNNTRK"). Sitede "CNN T RK", "S NEMA TV", "LKE TV" gibi bozuk adlar var.
     */
    fun aliasKeys(alias: String): Set<String> {
        val up = alias.uppercase(Locale("tr", "TR"))
        return setOf(kanalKey(up), kanalKey(up.filterNot { it in TR_CHARS })).filter { it.isNotBlank() }.toSet()
    }

    private val HD = Regex("""\bHD\b""")
    private val SD = Regex("""\bSD\b""")

    /** Varyant sıralaması: FHD/4K > UHD > HD > düz > RAW > SD > HEVC (her cihaz açamıyor). */
    fun score(name: String): Int {
        val n = name.uppercase(Locale.ROOT)
        var s = 0
        when {
            n.startsWith("4K TR") || "FHD" in n -> s += 30
            "UHD" in n -> s += 25
            HD.containsMatchIn(n) -> s += 20
        }
        if ("RAW" in n) s -= 5
        if (SD.containsMatchIn(n)) s -= 10
        if ("HEVC" in n || "H265" in n) s -= 15
        if ("LIVE DURING" in n) s -= 20
        return s
    }

    fun quality(name: String): Int {
        val n = name.uppercase(Locale.ROOT)
        return when {
            n.startsWith("4K TR") || "FHD" in n || "UHD" in n -> Qualities.P1080.value
            HD.containsMatchIn(n) -> Qualities.P720.value
            SD.containsMatchIn(n) -> Qualities.P480.value
            else -> Qualities.Unknown.value
        }
    }

    // ---------------- Yayın akışı ----------------
    private fun parse(iso: String?): Long? = iso?.let {
        runCatching {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(it)?.time
        }.getOrNull()
    }

    private fun hm(t: Long): String =
        SimpleDateFormat("HH:mm", Locale("tr", "TR"))
            .apply { timeZone = TimeZone.getTimeZone("Europe/Istanbul") }.format(Date(t))

    /** "▶ 15:00–18:00  Spor Gündemi (2 sa 41 dk kaldı)\n   18:00–20:00  Ana Haber" */
    fun akis(varyantlar: List<Item>): String? {
        val epg = varyantlar.firstNotNullOfOrNull { v -> v.epg?.takeIf { it.isNotEmpty() } } ?: return null
        val now = System.currentTimeMillis()
        val lines = epg.mapNotNull { e ->
            val s = parse(e.start) ?: return@mapNotNull null
            val f = parse(e.end) ?: return@mapNotNull null
            if (f < now) return@mapNotNull null
            val title = e.title?.trim().orEmpty().ifBlank { "?" }
            if (now in s until f) {
                val kalan = (f - now) / 60_000
                val k = if (kalan >= 60) "${kalan / 60} sa ${kalan % 60} dk" else "$kalan dk"
                "▶ ${hm(s)}–${hm(f)}  $title ($k kaldı)"
            } else {
                "   ${hm(s)}–${hm(f)}  $title"
            }
        }
        return lines.take(4).joinToString("\n").ifBlank { null }
    }
}
