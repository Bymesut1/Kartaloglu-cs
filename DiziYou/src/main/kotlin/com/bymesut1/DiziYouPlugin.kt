@file:Suppress("DEPRECATION", "DEPRECATION_ERROR")
package com.bymesut1

import com.bymesut1.common.DomainAyar

import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import android.content.Context

@CloudstreamPlugin
class DiziYouPlugin: Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "DiziYou", { DiziYou() })
    }
}
