package com.keyiflerolsun

/**
 * KANAL LİSTESİ: uygulamada sadece burada yazan kanallar görünür.
 *
 *  grup("Kategori", "Alt kategori") { k("Görünen ad", "sitedeki diğer ad", ...) }
 *
 * Eşleştirme sitedeki ada göre yapılır. Kalite ekleri ("HD", "FHD", "RAW", "HEVC", "(1)", "4K TR:")
 * otomatik atılır, yani "A Spor" yazınca A SPOR FHD / HD / RAW / HEVC / 4K TR: A SPOR HD hepsi yedek
 * olarak gelir. Türkçe harfler de iki şekilde denenir ("CNN Türk" -> CNN TURK ve CNN T RK).
 * Ana sayfadaki satır sırası bu dosyadaki sıra ile aynıdır.
 */
data class Kanal(
    val ad: String,
    val kategori: String,
    val alt: String,
    val adlar: List<String>,
    val logo: String? = null,
    /** "Tüm Kanallar" bölümünden gelen, listede olmayan kanallar için: sitedeki grup anahtarı. */
    val sabitAnahtar: String? = null,
) {
    val slug: String
        get() = sabitAnahtar?.let { "$OTO${it.lowercase()}" } ?: MHub.kanalKey(ad).lowercase()
    val satir: String get() = "$kategori|$alt"
    val anahtarlar: Set<String> by lazy {
        sabitAnahtar?.let { setOf(it) } ?: (listOf(ad) + adlar).flatMap { MHub.aliasKeys(it) }.toSet()
    }

    companion object {
        const val OTO = "oto-"
    }
}

class Grup(private val kategori: String, private val alt: String, private val out: MutableList<Kanal>) {
    fun k(ad: String, vararg diger: String, logo: String? = null) {
        out += Kanal(ad, kategori, alt, diger.toList(), logo)
    }
}

object Kanallar {
    private fun MutableList<Kanal>.grup(kategori: String, alt: String, blok: Grup.() -> Unit) =
        Grup(kategori, alt, this).blok()

    val liste: List<Kanal> by lazy {
        buildList {
            grup("Ulusal", "Ana Kanallar") {
                k("TRT 1")
                k("ATV")
                k("Kanal D")
                k("Show TV")
                k("Star TV")
                k("NOW", "NOW TV", "FOX")
                k("TV8")
                k("Kanal 7")
                k("Beyaz TV", "Beyaz")
                k("TV8,5", "TV 8,5")
                k("Teve2")
                k("A2", "A2 TV")
                k("360")
            }
            grup("Ulusal", "Diğer") {
                k("TRT 2")
                k("TRT Türk")
                k("TRT Avaz")
                k("TRT Kurdî", "TRT Kurd")
                k("TV 4", "TV4")
                k("Bengü Türk", "BenguTurk")
                k("Ülke TV")
                k("TVNET")
                k("Euro D")
                k("Euro Star", "Eurostar")
                k("Diyanet TV")
            }
            grup("Haber", "Haber") {
                k("TRT Haber")
                k("NTV")
                k("CNN Türk")
                k("Habertürk", "Haber Türk")
                k("A Haber")
                k("Halk TV")
                k("Sözcü TV")
                k("TGRT Haber")
                k("Haber Global", "Global Haber")
                k("24", "24 TV", "24 Haber")
                k("TV100", "TV 100")
                k("Ekol TV")
                k("Flash Haber TV", "Flash TV")
                k("A News")
            }
            grup("Haber", "Ekonomi") {
                k("Bloomberg HT", "BloombergHT")
                k("A Para", "APara")
                k("Ekotürk", "Eko Türk")
            }
            grup("Spor", "beIN Sports") {
                k("beIN Sports 1", "beIN 1", "beIN Spots1")
                k("beIN Sports 2")
                k("beIN Sports 3")
                k("beIN Sports 4")
                k("beIN Sports 5")
                k("beIN Sports Max 1")
                k("beIN Sports Max 2")
                k("beIN Sports Haber")
                k("beIN Sports Özel Feed", "beIN Sports")
            }
            grup("Spor", "S Sport") {
                k("S Sport", "S Sport 1")
                k("S Sport 2")
                k("S Sport Plus")
                k("S Sport Plus 1", "S Sport+1 Maç Saati", "S Sport Plus 1 Maçzamanı")
                k("S Sport Plus 2", "S Sport+2 Maç Saati", "S Sport Plus 2 Maçzamanı")
                k("S Sport Plus 3", "S Sport Plus 3 Maçzamanı")
                k("S Sport Plus 4", "S Sport+4 Maç Saati")
            }
            grup("Spor", "Tivibu Spor") {
                k("Tivibu Spor 1")
                k("Tivibu Spor 2")
                k("Tivibu Spor 3")
                k("Tivibu Spor 4")
                k("Tivibu Spor 5")
                k("Tivibu Spor", "TivibuSpor Spor")
            }
            grup("Spor", "Tabii Spor") {
                k("Tabii Spor")
                k("Tabii Spor 1")
                k("Tabii Spor 2")
                k("Tabii Spor 3")
                k("Tabii Spor 4")
                k("Tabii Spor 5")
                k("Tabii Spor 6")
            }
            grup("Spor", "Exxen") {
                k("Exxen Spor 1", "Exxen Sports 1", "Exxen TV Spor 1")
                k("Exxen Spor 2", "Exxen Sports 2", "Exxen TV Spor 2")
                k("Exxen Spor 3", "Exxen Sports 3", "Exxen TV Spor 3")
                k("Exxen Spor 4", "Exxen Sports 4", "Exxen TV Spor 4")
                k("Exxen Spor 5", "Exxen Sports 5", "Exxen TV Spor 5")
                k("Exxen Spor 6", "Exxen Sports 6", "Exxen TV Spor 6")
                k("Exxen Spor 7", "Exxen Sports 7", "Exxen TV Spor 7")
                k("Exxen Spor 8", "Exxen Sports 8", "Exxen TV Spor 8")
                k("Exxen TV")
            }
            grup("Spor", "Spor Smart") {
                k("Spor Smart", "Spor Smart 1", "Smart Spor 1")
                k("Spor Smart 2")
            }
            grup("Spor", "Türk Spor") {
                k("A Spor")
                k("TRT Spor")
                k("TRT Spor Yıldız")
                k("TRT Spor 2")
                k("Sports TV")
                k("HT Spor")
                k("Ekol Spor")
                k("TJK TV")
                k("FB TV")
                k("GS TV", "Galatasaray TV")
            }
            grup("Spor", "Uluslararası") {
                k("Eurosport 1")
                k("Eurosport 2")
                k("NBA TV")
            }
            grup("Belgesel", "Belgesel") {
                k("TRT Belgesel")
                k("National Geographic", "Nat Geo")
                k("Nat Geo Wild", "National Geographic Wild")
                k("Discovery Channel")
                k("Discovery Science")
                k("DMAX")
                k("Da Vinci", "Da Vinci Learning")
                k("BBC Earth")
                k("History", "History Channel")
                k("Viasat History")
                k("Animal Planet")
                k("Love Nature")
                k("Docubox", "Ducu Box")
            }
            grup("Çocuk", "Çocuk") {
                k("TRT Çocuk")
                k("Minika Çocuk")
                k("Minika Go")
                k("Cartoon Network")
                k("Disney Junior", "Disney Jr")
                k("Disney Channel")
                k("Boomerang")
                k("Cartoonito")
                k("Nicktoons")
                k("Baby TV")
                k("Duck TV")
            }
            grup("Sinema & Dizi", "beIN Movies & Series") {
                k("beIN Movies Premiere")
                k("beIN Movies Premiere 2")
                k("beIN Movies Action")
                k("beIN Movies Türk", "beIN Movies Turk")
                k("beIN Movies Family")
                k("beIN Movies Stars")
                k("beIN Series Drama")
                k("beIN Series Comedy")
                k("beIN Box Office 1")
                k("beIN Box Office 2")
                k("beIN Box Office 3")
                k("beIN Gurme")
                k("beIN İZ", "beIN IZ TV")
            }
            grup("Sinema & Dizi", "Sinema") {
                k("Sinema TV")
                k("Sinema Yerli")
                k("Sinema Aksiyon", "Sinema TV Aksiyon")
                k("Sinema Komedi")
                k("Sinema Aile")
                k("FX")
                k("Fox Crime")
                k("Epic Drama")
                k("Dizi Smart Max", "DiziSmart Max")
                k("Dizi Smart Premium", "DiziSmart Premium")
            }
            grup("Müzik", "Müzik") {
                k("TRT Müzik")
                k("Power Türk")
                k("Power TV")
                k("Number1 Türk")
                k("Number1 TV")
                k("Dream Türk")
                k("Nr1 Damar")
            }
        }
    }

    val satirlar: List<Pair<String, String>> by lazy {
        liste.map { it.satir to "${it.kategori} › ${it.alt}" }.distinct()
    }

    fun bul(slug: String): Kanal? = liste.firstOrNull { it.slug == slug }

    /** Sitedeki grup anahtarı bizim listedeki bir kanala denk geliyorsa o kanal. */
    private val anahtarHaritasi: Map<String, Kanal> by lazy {
        val m = HashMap<String, Kanal>()
        liste.forEach { k -> k.anahtarlar.forEach { m.putIfAbsent(it, k) } }
        m
    }

    fun anahtarIle(anahtar: String): Kanal? = anahtarHaritasi[anahtar]
}
