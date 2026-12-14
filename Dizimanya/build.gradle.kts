// Sürüm numarası: her güncellemede 1 artır
version = 1

cloudstream {
    description = "Dizimanya - yerli ve yabancı dizi (Türkçe dublaj / altyazı)"
    authors = listOf("Bymesut1")

    // 0: Down, 1: Ok, 2: Slow, 3: Beta only
    status = 1
    tvTypes = listOf("TvSeries")
    requiresResources = false
    language = "tr"

    iconUrl = "https://www.google.com/s2/favicons?domain=dizimanya.com&sz=%size%"
}

android {
    namespace = "com.bymesut1.dizimanya"
}
