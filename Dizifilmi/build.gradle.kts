import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

version = 2

cloudstream {
    language = "tr"
    description = "Dizifilmi - Kore dizileri ve filmleri (TMDB bilgili)"
    authors = listOf("bymesut1")
    status = 1
    tvTypes = listOf("AsianDrama", "TvSeries", "Movie")
    iconUrl = "https://www.google.com/s2/favicons?domain=dizifilmi.com&sz=%size%"
}

android {
    namespace = "com.bymesut1"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

tasks.withType<KotlinJvmCompile> {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

dependencies {
    compileOnly("com.fasterxml.jackson.core:jackson-annotations:2.13.1")
}
