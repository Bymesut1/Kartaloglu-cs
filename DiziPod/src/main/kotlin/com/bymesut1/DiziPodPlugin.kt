package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class DiziPodPlugin : Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "DiziPod", { DiziPod() })
        registerExtractorAPI(DiziPodPlayer())
    }
}
