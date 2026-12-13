package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FilmmoduNewsPlugin : Plugin() {
    override fun load(context: Context) {
        FilmmoduNewsSettings.init(context)
        DomainAyar.kur(this, context, "FilmmoduNews", { FilmmoduNews() }, { ctx -> FilmmoduNewsSettings.showDialog(ctx, "FilmmoduNews", FilmmoduNews.ROWS) })
    }
}
