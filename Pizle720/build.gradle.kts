// use an integer for version numbers
version = 2

cloudstream {
    language = "tr"
    // All of these properties are optional, you can safely remove any of them.

    description = "720pizle.click - Filmler ve Diziler (TMDB bilgileri, oyuncular, bölüm detayları)"
    authors = listOf("Bymesut1")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     **/
    status = 1 // will be 3 if unspecified

    tvTypes = listOf("Movie", "TvSeries")

    iconUrl = "https://720pizle.click/wp-content/uploads/2026/11/cropped-720p-1-192x192.webp"
}

android {
    namespace = "com.bymesut1.pizle720"
}
