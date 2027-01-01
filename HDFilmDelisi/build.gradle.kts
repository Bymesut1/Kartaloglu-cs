// Sürüm numarası: her güncellemede 1 artır
version = 2

cloudstream {
    description = "HDFilmDelisi - film ve dizi (Türkçe dublaj / altyazı)"
    authors = listOf("Bymesut1")

    // 0: Down, 1: Ok, 2: Slow, 3: Beta only
    status = 1
    tvTypes = listOf("TvSeries", "Movie")
    requiresResources = false
    language = "tr"

    iconUrl = "https://www.google.com/s2/favicons?domain=hdfilmdelisi1.com&sz=%size%"
}

android {
    namespace = "com.bymesut1.hdfilmdelisi"
}
