package com.keyiflerolsun

import android.util.Log
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class EkKanalKatalogu {
    private val mainUrl = "https://config.e-droid.net"

    private val appUa = "Android Vinebre Software"
    private val fallbackUa =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/114.0.0.0 Mobile Safari/537.36"

    private val configUrl = "$mainUrl/srv/config.php?v=181&vname=9.8&idapp=1899126&idusu=0" +
        "&cod_g=&gp=0&am=0&idl=tr&pa_env=1&pa=TR&pn=com.by.asambek.app&fus=&aid=0000000000000000"
    private val htmlBase = "https://html.e-droid.net/html/get_html.php?ida=1899126"

    private val CAD_REP_ORIG =
        " !#\$%&()+,-./023456789:;<=>?ABCDEFGHIJKLMNOPQRSTUVWXYZ[^_abcdefghijklmnopqrstuvwxz{}~"

    private val adultKeys = listOf(
        "porno", "porn", " sex", "sex ", "xham", "xxx", "yetişk", "yetisk", "+18", "18+",
        "tv 18", "18 tv", "tv18", " 18 ", "erotik", "erotic", "travesti", "ensest", "brazzers",
        "webcam", "web cam", "ifşa", "ifsa", "hentai", "playboy", "çıplak", "ciplak", "cıplak",
        "cipak", "camshow", "sıkışm", "siki ", "hustler", "penthouse", "redlight", "dorcel",
        "vivid", "dusk", "x mate",
    )

    // ---------------------------------------------------------------- model + önbellek
    data class Chan(val id: String, val title: String, val urls: List<String>, val ua: String, val cat: String)

    private data class Catalog(
        val categories: Map<String, List<Chan>>,
        val channels: Map<String, Chan>,
        val loadedAt: Long,
    )

    private var cached: Catalog? = null
    private var extended: Catalog? = null
    private val lock = Mutex()

    private val goRx = Regex("go:([A-Za-z0-9_]+)")
    private val fieldRx = Regex("""(?:^|\])\s*\[([A-Za-z0-9_]+)(=|(?=\]))""")

    /**
     * BELLEK (2026-12-06): Kotlin'in `Regex.findAll` fonksiyonu her eşleşmede YENİ bir
     * Matcher açar. Android'de her Matcher metnin tamamını yerel (native) belleğe
     * kopyalar. Büyük config'te binlerce alan × metnin tamamı → saniyeler içinde
     * GB'larca yerel bellek; GC yetişemez, Android uygulamayı öldürür
     * (log: Java heap 16 MB, süreç 5 GB, "NativeAlloc GC" art arda).
     * Burada tek bir Matcher ile baştan sona tek geçiş yapılır.
     */
    private inline fun Regex.eachMatch(input: CharSequence, block: (java.util.regex.Matcher) -> Unit) {
        val m = toPattern().matcher(input)
        while (m.find()) block(m)
    }

    private fun parseConfig(raw: String): Map<String, String> {
        val names = ArrayList<String>()
        val starts = ArrayList<Int>()
        val valueStarts = ArrayList<Int>()
        val hasValue = ArrayList<Boolean>()
        fieldRx.eachMatch(raw) { m ->
            names += m.group(1).orEmpty()
            starts += m.start()
            valueStarts += m.end()
            hasValue += m.group(2) == "="
        }
        val lastBracket = raw.lastIndexOf(']')
        val out = HashMap<String, String>(names.size * 2)
        for (i in names.indices) {
            val vs = valueStarts[i]
            val end = starts.getOrNull(i + 1)
                ?: lastBracket.takeIf { it >= vs }
                ?: raw.length
            out[names[i]] = if (hasValue[i] && end >= vs) raw.substring(vs, end) else ""
        }
        return out
    }

    private fun decodeUrl(enc: String, cr: String): String {
        if (!enc.startsWith("@y@") || cr.isEmpty()) return enc
        val sb = StringBuilder(enc.length)
        for (ch in enc.substring(3)) {
            val i = cr.indexOf(ch)
            sb.append(if (i in CAD_REP_ORIG.indices) CAD_REP_ORIG[i] else ch)
        }
        return sb.toString()
            .replace("@yy1111@", "https://").replace("@yy111@", "https://www.")
            .replace("@yy11@", "http://").replace("@yy1@", "http://www.")
    }

    private fun isMedia(u: String): Boolean {
        val l = u.lowercase()
        return listOf(".m3u8", ".m3u", ".ts", ".mp4", ".mpd").any { l.contains(it) } || l.contains("/playlist")
    }

    private fun isAdult(vararg f: String): Boolean {
        val h = f.joinToString(" ").lowercase()
        return adultKeys.any { h.contains(it) }
    }

    private suspend fun catalog(includeRemoteHtml: Boolean = false): Catalog? = lock.withLock {
        val current = if (includeRemoteHtml) extended else cached
        if (current != null && System.currentTimeMillis() - current.loadedAt < 30 * 60_000L) {
            return@withLock current
        }
        val raw = fetch(configUrl, 25L) ?: return@withLock current
        if (!raw.contains("idseccs")) return@withLock current

        val m = parseConfig(raw)
        val cr = m["cr"].orEmpty()
        val ids = (m["idseccs"] ?: "").split(',').filter { it.isNotBlank() }
        fun f(id: String, suf: String) = m["s${id}_$suf"].orEmpty()

        val idgo2id = HashMap<String, String>()
        for (id in ids) f(id, "idgo").lowercase().takeIf { it.isNotBlank() }?.let { if (!idgo2id.containsKey(it)) idgo2id[it] = id }

        val pages = HashMap<String, String>()
        suspend fun htmlOf(id: String): String {
            val html = f(id, "html")
            if (!html.startsWith("GET_")) return html
            if (!includeRemoteHtml) return ""
            pages[id]?.let { return it }
            val fum = f(id, "fum").ifBlank { html.removePrefix("GET_") }
            val url = "$htmlBase&ids=$id&fum=$fum"
            val page = fetch(url, 15L).orEmpty()
            pages[id] = page
            return page
        }

        fun goLinks(html: String): List<String> {
            val out = ArrayList<String>()
            goRx.eachMatch(html) { out += it.group(1).orEmpty().lowercase() }
            return out
        }

        val playerSource = Regex(
            """\b(?:src|source)\s*[:=]\s*["'](https?://[^"'<>\s]+\.(?:m3u8|mpd)(?:\?[^"'<>\s]*)?)["']""",
            RegexOption.IGNORE_CASE,
        )

        fun chanOf(id: String, cat: String): Chan? {
            val tipo = f(id, "tipo")
            val tit = f(id, "tit").trim()
            if (tit.isBlank() || isAdult(tit, f(id, "idgo"))) return null
            val url = when (tipo) {
                "6" -> f(id, "url").let { if (it.startsWith("@y@")) decodeUrl(it, cr) else it }
                "1" -> f(id, "url").takeIf { isMedia(it) } ?: return null
                else -> return null
            }
            if (!url.startsWith("http")) return null
            return Chan(id, tit, listOf(url), f(id, "ua").trim(), cat)
        }

        suspend fun resolve(rootId: String, category: String): List<Chan> {
            val visited = HashSet<String>()
            val pending = ArrayDeque<String>()
            val channels = ArrayList<Chan>()
            pending.add(rootId)
            while (pending.isNotEmpty()) {
                val id = pending.removeFirst()
                if (!visited.add(id) || isAdult(f(id, "tit"), f(id, "idgo"))) continue
                when (f(id, "tipo")) {
                    "6", "1" -> chanOf(id, category)?.let(channels::add)
                    "2", "12" -> {
                        f(id, "seccs").split(',').map(String::trim)
                            .filter(String::isNotEmpty).forEach(pending::addLast)
                        val html = htmlOf(id)
                        goLinks(html).mapNotNull(idgo2id::get).forEach(pending::addLast)
                        val streams = LinkedHashSet<String>().also { set ->
                            playerSource.eachMatch(html) { set += it.group(1).orEmpty().replace("&amp;", "&") }
                        }.filter { it.isNotEmpty() }
                        val title = f(id, "tit").trim()
                        if (streams.isNotEmpty() && title.isNotEmpty()) {
                            channels.add(Chan(id, title, streams, f(id, "ua").trim(), category))
                        }
                    }
                }
            }
            return channels
        }

        val homeId = idgo2id["ana"]
        val topIds = homeId?.let { goLinks(htmlOf(it)).mapNotNull(idgo2id::get).distinct() }
            .orEmpty().ifEmpty { ids.filter { f(it, "seccs").isNotBlank() } }
        val catMap = LinkedHashMap<String, ArrayList<Chan>>()
        val globalSeen = HashSet<String>()
        for (id in topIds) {
            val title = f(id, "tit").trim().ifBlank { f(id, "idgo") }
            val channels = resolve(id, title)
            if (channels.isEmpty()) continue
            val row = catMap.getOrPut(title) { ArrayList() }
            val existingIds = row.mapTo(HashSet()) { it.id }
            row.addAll(channels.filter { existingIds.add(it.id) })
            channels.mapTo(globalSeen) { it.id }
        }

        // menülerde görünmeyen kalan kanallar → "Diğer Kanallar"
        val rest = ArrayList<Chan>()
        for (id in ids) {
            if (id in globalSeen) continue
            chanOf(id, "Diğer Kanallar")?.let { rest += it }
        }
        if (rest.isNotEmpty()) catMap.getOrPut("Diğer Kanallar") { ArrayList() }.addAll(rest)

        val index = LinkedHashMap<String, Chan>()
        catMap.values.forEach { channels -> channels.forEach { index.putIfAbsent(it.id, it) } }
        if (index.isEmpty()) return@withLock current
        Log.i(TAG, "CATALOG cats=${catMap.size} channels=${index.size}")
        Catalog(catMap, index, System.currentTimeMillis()).also {
            if (includeRemoteHtml) extended = it else cached = it
        }
    }

    private suspend fun fetch(url: String, timeout: Long): String? = try {
        app.get(url, headers = mapOf("User-Agent" to appUa), timeout = timeout).text
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "CATALOG_REQUEST_FAILED ${e.javaClass.simpleName}")
        null
    }

    suspend fun categories(): Map<String, List<Chan>> = catalog()?.categories.orEmpty()

    suspend fun additionalCategories(): Map<String, List<Chan>> {
        val initial = categories()
        return catalog(includeRemoteHtml = true)?.categories.orEmpty().mapValues { (category, channels) ->
            val initialIds = initial[category].orEmpty().mapTo(HashSet()) { it.id }
            channels.filter { it.id !in initialIds }
        }.filterValues { it.isNotEmpty() }
    }

    suspend fun search(query: String): List<Chan> = catalog(includeRemoteHtml = true)?.channels?.values.orEmpty()
        .filter { it.title.contains(query, ignoreCase = true) }.take(200)

    suspend fun find(id: String): Chan? =
        catalog()?.channels?.get(id) ?: catalog(includeRemoteHtml = true)?.channels?.get(id)

    suspend fun links(id: String, source: String, callback: (ExtractorLink) -> Unit): Boolean {
        val c = find(id) ?: return false
        val ua = c.ua.ifBlank { fallbackUa }
        for (url in c.urls) {
            val type = when {
                url.contains(".mpd", true) -> ExtractorLinkType.DASH
                url.contains(".m3u", true) || url.contains("/playlist", true) -> ExtractorLinkType.M3U8
                else -> ExtractorLinkType.VIDEO
            }
            callback(newExtractorLink(source, c.title, url, type) {
                this.quality = Qualities.Unknown.value
                this.headers = buildMap {
                    put("User-Agent", ua)
                    if (url.toHttpUrlOrNull()?.host == "cors.proxy.prometko.si") {
                        put("X-Requested-With", "com.by.asambek.app")
                    }
                }
            })
        }
        Log.i(TAG, "LINK [${c.cat}] ${c.title}")
        return true
    }

    companion object {
        private const val TAG = "CanliTV"
    }
}
