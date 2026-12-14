// Sürüm numarası: her güncellemede 1 artır
version = 1

cloudstream {
    description = "FullHDFilmizle - film ve dizi (Türkçe dublaj / altyazı)"
    authors = listOf("Bymesut1")

    // 0: Down, 1: Ok, 2: Slow, 3: Beta only
    status = 1
    tvTypes = listOf("TvSeries", "Movie")
    requiresResources = false
    language = "tr"

    iconUrl = "https://www.google.com/s2/favicons?domain=fullhdfilmizle.now&sz=%size%"
}

android {
    namespace = "com.bymesut1.fullhdfilmizle"
}
