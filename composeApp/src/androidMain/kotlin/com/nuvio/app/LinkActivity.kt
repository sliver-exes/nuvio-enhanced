package com.nuvio.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.nuvio.app.core.deeplink.buildShareLinkDeepLinkUrl
import com.nuvio.app.features.browser.firstHttpUrlIn
import com.nuvio.app.features.settings.AppIconPlatform

class LinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Share > Nuvio: the first web link in the shared text opens in the in-app browser.
        val sharedLink = if (intent?.action == Intent.ACTION_SEND) {
            firstHttpUrlIn(intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())?.let(::buildShareLinkDeepLinkUrl) // fork:downloads:add-link: open in browser or download
        } else {
            null
        }
        (sharedLink ?: intent?.dataString)?.let { link ->
            startActivity(
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    component = AppIconPlatform.currentLauncherComponent(this@LinkActivity)
                    putExtra(EXTRA_LINK, link)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
            )
        }
        finish()
    }

    companion object {
        const val EXTRA_LINK = "link"
    }
}
