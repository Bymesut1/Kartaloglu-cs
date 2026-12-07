// use an integer for version numbers
version = 1

cloudstream {
    language = "tr"
    description = "hdfilmizle.ink - Film ve dizi. TMDB bilgileri, oyuncular, bölüm detayları"
    authors = listOf("Bymesut1")

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     **/
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = false
    iconUrl = "https://www.hdfilmizle.ink/wp-content/uploads/2023/04/favicon.webp"
}

android {
    namespace = "com.bymesut1"
}
