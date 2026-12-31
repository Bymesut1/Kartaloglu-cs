package com.bymesut1

import android.content.Context
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class SflixPlugin : Plugin() {
    override fun load(context: Context) {
        SflixBrowser.context = context.applicationContext
        DomainAyar.kur(this, context, "Sflix", { Sflix() })
    }
}
