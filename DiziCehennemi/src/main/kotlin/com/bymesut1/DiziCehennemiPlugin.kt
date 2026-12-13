package com.bymesut1

import com.bymesut1.common.DomainAyar

import android.content.Context

import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class DiziCehennemiPlugin : Plugin() {
    override fun load(context: Context) {
        // DiziCehennemi.kt içindeki sağlayıcıyı CloudStream'e kaydeder
        DomainAyar.kur(this, context, "DiziCehennemi", { DiziCehennemi() })
    }
}
