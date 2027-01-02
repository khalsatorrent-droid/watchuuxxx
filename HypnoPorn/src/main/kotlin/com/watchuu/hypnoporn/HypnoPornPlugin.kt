package com.watchuu.hypnoporn

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class HypnoPornPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(HypnoPornProvider())
    }
}
