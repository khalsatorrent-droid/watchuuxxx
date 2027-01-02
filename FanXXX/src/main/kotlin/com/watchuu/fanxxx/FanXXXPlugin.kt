package com.watchuu.fanxxx

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FanXXXPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FanXXXProvider())
    }
}
