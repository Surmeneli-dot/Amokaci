package com.keyiflerolsun

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tek eklenti, çok site (MHub.DOMAINS). Sadece Türkiye kanalları.
 *
 *  - Kategori satırları Kanallar.kt'deki listeden gelir (internet gerekmez).
 *  - En altta "Tüm Kanallar (A-Z)": sitedeki BÜTÜN Türkiye kanalları, aynı kanalın kaliteleri tek
 *    kartta birleşik (A SPOR FHD/HD/RAW/HEVC... = tek "A SPOR" kartı).
 *  - Kanal açılınca o kanalın sitedeki TÜM alternatifleri paralel çözülür, hepsi oynatıcıya verilir.
 *    Ana sitede çözülemeyen alternatif yedek domainde denenir.
 */
class CanliTV : MainAPI() {
    override var mainUrl = MHub.DOMAINS.first()
    override var name = "Canlı TV"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Live)

    private val TAG = MHub.TAG

    // Uygulama link oturumunu ~14 sn'de kapatıyor: katalog + çözme bunun altında kalmalı.
    private val FIND_TIMEOUT_MS = 7_000L
    private val RESOLVE_TIMEOUT_MS = 5_000L
    private val MAX_ALTERNATIF = 20
    private val TUM_SAYFA = 60
    private val TUM = "tum"

    private val ekKatalog = EkKanalKatalogu()
    private val ekSayfa = "ek-kanallar"
    private val ekKanalYolu = "ek-"

    private fun EkKanalKatalogu.Chan.kart() =
        newLiveSearchResponse(title, "$mainUrl/kanal/$ekKanalYolu$id", TvType.Live)

    // ---------------- Ana sayfa ----------------
    override val mainPage = mainPageOf(
        *Kanallar.satirlar.toTypedArray(),
        ekSayfa to "Ek Kanallar",
        TUM to "Tüm Kanallar (A-Z)",
    )

    private fun Kanal.url() = "$mainUrl/kanal/$slug"

    private suspend fun Kanal.kart(): SearchResponse =
        newLiveSearchResponse(ad, url(), TvType.Live) {
            this.posterUrl = logo
        }

    /** Sitedeki grubu karta çevirir. Bizim listede varsa o kanalın kartı kullanılır. */
    private suspend fun MHub.KanalGrubu.kart(): SearchResponse {
        val kayitli = Kanallar.anahtarIle(anahtar)
        return (kayitli ?: otoKanal(anahtar, ad)).kart()
    }

    private fun otoKanal(anahtar: String, ad: String) =
        Kanal(ad, "Tüm Kanallar", "A-Z", emptyList(), sabitAnahtar = anahtar)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (!ParsGuard.ok) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)

        if (request.data == ekSayfa) {
            val categories = when (page) {
                1 -> ekKatalog.categories()
                2 -> ekKatalog.additionalCategories()
                else -> emptyMap()
            }
            val rows = categories.map { (category, channels) ->
                HomePageList(category, channels.map { it.kart() }, isHorizontalImages = true)
            }
            return newHomePageResponse(rows, hasNext = page == 1 && rows.isNotEmpty())
        }
        if (request.data == TUM) {
            val gruplar = MHub.ilkKatalog()?.second?.let { MHub.grupla(it) }.orEmpty()
            val from = (page - 1) * TUM_SAYFA
            val parca = gruplar.drop(from).take(TUM_SAYFA).map { it.kart() }
            Log.i(TAG, "TUM page=$page toplam=${gruplar.size} bu_sayfa=${parca.size}")
            return newHomePageResponse(
                HomePageList(request.name, parca, isHorizontalImages = true),
                hasNext = from + TUM_SAYFA < gruplar.size,
            )
        }

        if (page > 1) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        val items = Kanallar.liste.filter { it.satir == request.data }.map { it.kart() }
        return newHomePageResponse(
            HomePageList(request.name, items, isHorizontalImages = true),
            hasNext = false,
        )
    }

    // ---------------- Arama: önce bizim liste, sonra sitedeki tüm Türkiye kanalları ----------------
    override suspend fun search(query: String): List<SearchResponse> = coroutineScope {
        if (!ParsGuard.ok || query.isBlank()) return@coroutineScope emptyList()
        val ekSonuclar = async { ekKatalog.search(query.trim()).map { it.kart() } }
        mevcutArama(query) + ekSonuclar.await()
    }

    private suspend fun mevcutArama(query: String): List<SearchResponse> {
        val q = MHub.kanalKey(query)
        val qTr = query.trim().lowercase(Locale("tr", "TR"))
        if (q.isBlank() && qTr.isBlank()) return emptyList()

        val out = LinkedHashMap<String, SearchResponse>()
        Kanallar.liste.filter { k ->
            k.ad.lowercase(Locale("tr", "TR")).contains(qTr) ||
                (q.isNotBlank() && k.anahtarlar.any { it.contains(q) })
        }.forEach { out.putIfAbsent(it.slug, it.kart()) }

        if (q.isNotBlank()) {
            val gruplar = MHub.ilkKatalog(FIND_TIMEOUT_MS)?.second?.let { MHub.grupla(it) }.orEmpty()
            for (g in gruplar) {
                if (out.size >= 80) break
                if (!g.anahtar.contains(q)) continue
                val k = Kanallar.anahtarIle(g.anahtar) ?: otoKanal(g.anahtar, g.ad)
                out.putIfAbsent(k.slug, k.kart())
            }
        }
        return out.values.toList()
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    /** slug -> kanal. "oto-..." ise sitedeki gruptan oluşturulur. */
    private suspend fun kanalBul(slug: String): Kanal? {
        Kanallar.bul(slug)?.let { return it }
        if (!slug.startsWith(Kanal.OTO)) return null
        val anahtar = slug.removePrefix(Kanal.OTO).uppercase(Locale.ROOT)
        Kanallar.anahtarIle(anahtar)?.let { return it }
        val ad = MHub.ilkKatalog(FIND_TIMEOUT_MS)?.second
            ?.let { MHub.grupla(it) }?.firstOrNull { it.anahtar == anahtar }?.ad
            ?: anahtar
        return otoKanal(anahtar, ad)
    }

    // ---------------- Kanal sayfası ----------------
    override suspend fun load(url: String): LoadResponse? {
        if (!ParsGuard.ok) return null
        val slug = url.substringAfter("/kanal/").substringBefore("?").substringBefore("/")
        if (slug.startsWith(ekKanalYolu)) {
            val channel = ekKatalog.find(slug.removePrefix(ekKanalYolu)) ?: return null
            return newLiveStreamLoadResponse(channel.title, url, slug) {
                this.tags = listOf(channel.cat)
            }
        }
        val kanal = kanalBul(slug) ?: return null.also { Log.e(TAG, "LOAD_UNKNOWN url=$url") }

        // Kataloğu burada ısıtıyoruz: oynat'a basınca loadLinks önbellekten hızlı başlar.
        val found = MHub.bul(kanal, FIND_TIMEOUT_MS)
        val plot = buildString {
            val akis = found?.second?.let { MHub.akis(it) }
            if (akis != null) append(akis).append("\n\n")
            if (found == null) {
                append("Şu an hiçbir sitede bulunamadı.")
            } else {
                val alt = found.second
                append("${alt.size} alternatif · ${host(found.first)}\n")
                append(alt.take(MAX_ALTERNATIF).joinToString("\n") { "• ${it.name.orEmpty()}" })
            }
        }
        return newLiveStreamLoadResponse(kanal.ad, url, kanal.slug) {
            this.posterUrl = kanal.logo
            this.plot = plot
            this.tags = listOf(kanal.kategori, kanal.alt)
        }
    }

    // ---------------- Linkler: kanalın TÜM alternatifleri ----------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!ParsGuard.ok) return false
        if (data.startsWith(ekKanalYolu)) {
            return ekKatalog.links(data.removePrefix(ekKanalYolu), name, callback)
        }
        val t0 = System.currentTimeMillis()
        val kanal = kanalBul(data) ?: return false
        val (base, vars) = MHub.bul(kanal, FIND_TIMEOUT_MS) ?: return false.also {
            Log.e(TAG, "NOT_FOUND kanal=${kanal.ad} +${System.currentTimeMillis() - t0}ms")
        }
        val secilen = vars.take(MAX_ALTERNATIF)
        val yedekDomain = MHub.DOMAINS.firstOrNull { it != base }

        val cbLock = Any()
        val emittedUrls = ConcurrentHashMap.newKeySet<String>()
        val emitted = AtomicInteger(0)

        // Alternatifler paralel çözülür, çözülen HEMEN oynatıcıya verilir (kalite bilgisiyle).
        coroutineScope {
            secilen.mapIndexed { i, v ->
                async {
                    val id = v.id ?: return@async
                    val vName = v.name.orEmpty()
                    for (d in listOfNotNull(base, yedekDomain)) {
                        val r = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
                            runCatching { MHub.resolve(d, id) }
                                .onFailure { Log.w(TAG, "RESOLVE_FAIL $d id=$id ${it.message}") }
                                .getOrNull()
                        } ?: continue
                        val u = r.url ?: continue
                        if (!emittedUrls.add(u)) break
                        val label = "${i + 1}. $vName · ${host(d)}"
                        val link = newExtractorLink(
                            source = label,
                            name = label,
                            url = u,
                            type = if (r.format == "hls" || u.contains(".m3u8")) ExtractorLinkType.M3U8
                            else ExtractorLinkType.VIDEO,
                        ) {
                            this.referer = ""
                            this.headers = mapOf("User-Agent" to MHub.UA)
                            this.quality = MHub.quality(vName)
                        }
                        synchronized(cbLock) { callback(link) }
                        emitted.incrementAndGet()
                        Log.i(TAG, "EMIT +${System.currentTimeMillis() - t0}ms $label")
                        break
                    }
                }
            }.awaitAll()
        }

        Log.i(TAG, "PLAY_READY kanal=${kanal.ad} links=${emitted.get()}/${secilen.size} toplam=${System.currentTimeMillis() - t0}ms")
        return emitted.get() > 0
    }

    private fun host(u: String): String =
        runCatching { URI(u).host }.getOrNull()?.removePrefix("www.") ?: u
}

/**
 * PARS kilidi: yalnizca PARS uygulamalarinda calisir (paket + imza SHA-256).
 */
private object ParsGuard {
    private val PKGS = setOf("dev.akash.skystream", "com.vip.burda.vip")
    private val SHAS = setOf(
        "55d84f02b8e77dda7e5db3d4cf797795ffd916e2d9d817ba0a96df1b583fbd20",
        "fc7fd6dea039880cc22579c4bbc9682848bfbe23c16ed2a9059b8c958be9eedc",
    )
    @Volatile private var cached: Boolean? = null
    val ok: Boolean get() = cached ?: compute().also { cached = it }
    private fun compute(): Boolean = runCatching {
        val ctx = Class.forName("android.app.ActivityThread")
            .getMethod("currentApplication").invoke(null) as? android.content.Context
            ?: return@runCatching true
        if (ctx.packageName !in PKGS) return@runCatching false
        val pm = ctx.packageManager
        val sigs = if (android.os.Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures
        } ?: return@runCatching true
        val md = java.security.MessageDigest.getInstance("SHA-256")
        sigs.any {
            md.reset()
            md.digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }.lowercase() in SHAS
        }
    }.getOrDefault(true)
}
