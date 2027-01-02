package com.watchuu.clips4free

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class Clips4FreePlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(Clips4FreeProvider())
    }
}
