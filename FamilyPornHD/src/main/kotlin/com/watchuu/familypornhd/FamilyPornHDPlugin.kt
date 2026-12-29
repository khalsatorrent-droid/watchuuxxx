package com.watchuu.familypornhd

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class FamilyPornHDPlugin : Plugin() {
    override fun load(context: Context) {
        FamilyPornHDBrowser.init(context)
        registerMainAPI(FamilyPornHDProvider())
        // cards in the watch history point at it, also before the site itself is opened
        FamilyPornHDPosters.start()
        // gear icon in Extensions -> FamilyPornHD: Cloudflare bypass settings
        openSettings = { ctx -> FamilyPornHDSettings.show(ctx) }
    }

    override fun beforeUnload() {
        FamilyPornHDPosters.stop()
    }
}
