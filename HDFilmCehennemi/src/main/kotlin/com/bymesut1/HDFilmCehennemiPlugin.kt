package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.content.Context

import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class HDFilmCehennemiPlugin : Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "HDFilmCehennemi", { HDFilmCehennemi() })
    }
}
