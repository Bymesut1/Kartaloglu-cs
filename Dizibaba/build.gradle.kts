// Sürüm numarası: her güncellemede 1 artır
version = 1

android {
    namespace = "com.bymesut1"
}

cloudstream {
    language = "tr"
    description = "Dizibaba - dizi ve film (bilgiler TMDB'den, oyuncular sitedeki kadrodan)"
    authors = listOf("Mesut")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     */
    status = 1

    tvTypes = listOf("TvSeries", "Movie")

    iconUrl = "https://www.google.com/s2/favicons?domain=dizibaba.biz&sz=%size%"
}
