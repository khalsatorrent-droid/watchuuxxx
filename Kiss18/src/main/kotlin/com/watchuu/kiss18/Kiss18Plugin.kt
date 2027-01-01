package com.watchuu.kiss18

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class Kiss18Plugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(Kiss18Provider())
    }
}
