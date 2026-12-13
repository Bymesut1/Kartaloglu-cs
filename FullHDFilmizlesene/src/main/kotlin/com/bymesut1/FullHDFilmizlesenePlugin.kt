package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FullHDFilmizlesenePlugin : Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "FullHDFilmizlesene", { FullHDFilmizlesene() })
    }
}
