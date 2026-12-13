package com.kartaloglu

import com.bymesut1.common.DomainAyar

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FilmIzleyimPlugin : Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "FilmIzleyim", { FilmIzleyim() })
        registerExtractorAPI(Vidmixi())
        registerExtractorAPI(Dosyaload())
    }
}
