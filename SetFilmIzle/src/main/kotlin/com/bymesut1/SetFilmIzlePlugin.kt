@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context

@CloudstreamPlugin
class SetFilmIzlePlugin: Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "SetFilmIzle", { SetFilmIzle() })
        registerExtractorAPI(FastPlay())
        registerExtractorAPI(SetPlay())
        registerExtractorAPI(SetPlaySbs())
    }
}
