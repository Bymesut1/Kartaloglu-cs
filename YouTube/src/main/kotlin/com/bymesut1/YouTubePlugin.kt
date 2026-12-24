@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
package com.bymesut1

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context
import com.bymesut1.common.DomainAyar

@CloudstreamPlugin
class YouTubePlugin: Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "YouTube", { YouTube() })
    }
}
