package org.vestifeed.web

import org.vestifeed.ui.VestiPlatform

class WebVestiPlatform : VestiPlatform {

    // A browser has no touch pull gesture; refreshing happens from the app bar.
    override val supportsPullToRefresh: Boolean = false

    // A browser tab cannot be woken while it is closed, so there is no periodic
    // sync to schedule; the setting is shown disabled.
    override val supportsBackgroundSync: Boolean = false

    // The fetch service is not same-origin, and the browser's request would be
    // blocked by CORS rather than answered, so the reader hides the action.
    override val supportsFullTextFetch: Boolean = false

    // The browser host has no separate in-app browser; always open a new tab.
    override fun openUrl(url: String, useBuiltInBrowser: Boolean) {
        openUrlJs(url)
    }

    override fun shareText(text: String) {
        shareTextJs(text)
    }

    // The browser streams audio natively, so there is nothing to download; the
    // (proxied) URL is played directly.
    override suspend fun cacheAudio(url: String, onProgress: (Double?) -> Unit): String? {
        onProgress(null)
        return url
    }

    override fun playAudio(uri: String, title: String, subtitle: String) {
        playAudioJs(uri)
    }

    override fun stopAudio() {
        stopAudioJs()
    }

    override fun audioPositionMs(): Long? =
        audioCurrentTimeJs().takeIf { it.isFinite() }?.let { (it * 1000).toLong() }

    override fun audioDurationMs(): Long? =
        audioDurationJs().takeIf { it.isFinite() }?.let { (it * 1000).toLong() }

    override fun seekAudio(positionMs: Long) {
        seekAudioJs(positionMs / 1000.0)
    }
}

// Kotlin/Wasm only allows `js(...)` in top-level functions or property
// initializers, so the interop lives outside the class.
private fun openUrlJs(url: String): Unit = js("window.open(url, '_blank', 'noopener')")

private fun shareTextJs(text: String): Unit =
    js("""{
        function fallback() {
            if (navigator.clipboard) navigator.clipboard.writeText(text).catch(function() {});
        }
        if (typeof navigator.share === 'function') {
            try {
                navigator.share({ text: text }).catch(function(error) {
                    if (!error || error.name !== 'AbortError') fallback();
                });
            } catch (_) {
                fallback();
            }
        } else {
            fallback();
        }
    }""")

private fun playAudioJs(url: String): Unit =
    js("""{
        (window.__vestiAudio = window.__vestiAudio || new Audio()).src = url;
        var p = window.__vestiAudio.play();
        if (p && p.catch) p.catch(function() {});
    }""")

private fun stopAudioJs(): Unit =
    js("{ if (window.__vestiAudio) { window.__vestiAudio.pause(); window.__vestiAudio.currentTime = 0 } }")

private fun audioCurrentTimeJs(): Double =
    js("""(function() {
        var a = window.__vestiAudio;
        return (a && !a.paused && !a.ended && !a.error && a.readyState >= 1) ? a.currentTime : NaN;
    })()""")

private fun audioDurationJs(): Double =
    js("(window.__vestiAudio ? window.__vestiAudio.duration : NaN)")

private fun seekAudioJs(seconds: Double): Unit =
    js("{ if (window.__vestiAudio) window.__vestiAudio.currentTime = seconds }")
