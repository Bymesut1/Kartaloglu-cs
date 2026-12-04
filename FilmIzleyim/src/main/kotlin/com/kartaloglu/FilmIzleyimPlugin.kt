package com.kartaloglu

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FilmIzleyimPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FilmIzleyim())
        registerExtractorAPI(Vidmixi())
        registerExtractorAPI(Dosyaload())
    }
}
