package com.bymesut1.hdfilmcehennemi2

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HDFilmCehennemi2Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HDFilmCehennemi2())
    }
}
