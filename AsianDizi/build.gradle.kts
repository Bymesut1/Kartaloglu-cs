// use an integer for version numbers
version = 4

cloudstream {
    language = "tr"
    description = "AsianDizi - Asya dizileri ve filmleri (TMDB bilgili, oyuncu görselli)"
    authors = listOf("Bymesut1")

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     */
    status = 1

    tvTypes = listOf("TvSeries", "Movie")

    iconUrl = "https://www.google.com/s2/favicons?domain=asiandizi.com&sz=%size%"
}

android {
    namespace = "com.bymesut1"
}
