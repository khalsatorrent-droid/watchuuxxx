package com.watchuu.xoxodrama

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class XoxoDramaPlugin : Plugin() {
    override fun load(context: Context) {
        XoxoDramaPosters.start()
        registerMainAPI(XoxoDramaProvider())
    }

    override fun beforeUnload() = XoxoDramaPosters.stop()
}