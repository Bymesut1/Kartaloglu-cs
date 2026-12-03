version = 3

dependencies {
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1")
}

android {
    namespace = "com.bymesut1"
}

cloudstream {
    description = "SinemaCC - Filmler (TMDB oyuncu/dizi desteği)"
    authors = listOf("Bymesut1")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = false
    language = "tr"
    iconUrl = "https://sinemacc.com/uploads/filmizle-2_3.webp"
}
