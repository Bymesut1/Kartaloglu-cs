version = 1

cloudstream {
    language = "tr"
    description = "Dizibal - Dizi ve film (TMDB bilgili dizi/bölüm, oyuncu kadrolu filmler)"
    authors = listOf("Bymesut1")

    /**
     * 0: Down, 1: Ok, 2: Slow, 3: Beta-only
     **/
    status = 1
    tvTypes = listOf("TvSeries", "Movie")
    iconUrl = "https://www.google.com/s2/favicons?domain=dizibal.org&sz=%size%"
}

android {
    namespace = "com.bymesut1"
}
