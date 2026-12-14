package com.bymesut1

import android.content.Context
// DomainAyar'ın gerçek paketi depoda farklıysa SADECE bu import satırını düzelt.
import com.bymesut1.common.DomainAyar
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HdUltraIzlePlugin : Plugin() {
    override fun load(context: Context) {
        DomainAyar.kur(this, context, "HdUltraIzle", { HdUltraIzle() })
    }
}
