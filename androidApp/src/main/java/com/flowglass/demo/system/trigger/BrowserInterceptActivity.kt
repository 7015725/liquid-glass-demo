package com.flowglass.demo.system.trigger

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/**
 * ACTION_VIEW interception for http/https links. This is intentionally exported so another app
 * can hand a URL to FlowGlass; the component only accepts http(s), emits the trigger event, and
 * forwards the URL to the user's default browser.
 *
 * Security note: any app can invoke this Activity. Keep the only side effect as "notify + forward";
 * do not add privileged actions that trust the URL without an explicit user confirmation.
 */
class BrowserInterceptActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null || uri.scheme?.lowercase() !in setOf("http", "https")) {
            finish()
            return
        }
        val source = sourcePackage()
        TriggerService.startIntent(
            this,
            TriggerService.intent(this, TriggerService.ACTION_BROWSER) {
                putExtra(TriggerService.EXTRA_BROWSER_URL, uri.toString())
                putExtra(TriggerService.EXTRA_BROWSER_HOST, uri.host.orEmpty())
                putExtra(TriggerService.EXTRA_BROWSER_SCHEME, uri.scheme.orEmpty())
                putExtra(TriggerService.EXTRA_BROWSER_SOURCE, source)
            },
        )
        forward(uri)
        finish()
    }

    private fun sourcePackage(): String {
        val referrer = runCatching { referrer }.getOrNull() ?: return ""
        return if (referrer.scheme == "android-app") referrer.host.orEmpty() else ""
    }

    private fun forward(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val browser = packageManager.resolveActivity(view, 0)?.activityInfo?.packageName
        runCatching {
            if (browser == null || browser == packageName) {
                startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                startActivity(view.setPackage(browser))
            }
        }
    }
}
