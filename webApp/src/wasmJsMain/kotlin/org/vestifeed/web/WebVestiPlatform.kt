package org.vestifeed.web

import kotlinx.coroutines.delay
import org.vestifeed.ui.BackupFileResult
import org.vestifeed.ui.SaveFileResult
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

    // Browsers have no file picker for writing; a download is the standard
    // equivalent and lands wherever the browser is configured to put files.
    override suspend fun saveGzippedTextFile(fileName: String, content: String): SaveFileResult =
        try {
            downloadGzippedTextFileJs(fileName, content)
            SaveFileResult.Saved
        } catch (t: Throwable) {
            println("vesti: could not save $fileName: $t")
            SaveFileResult.Failed
        }

    override suspend fun openBackupFile(): BackupFileResult {
        startBackupPickJs()
        while (true) {
            when (backupPickStatusJs()) {
                "done" -> {
                    val content = backupPickContentJs()
                    clearBackupPickJs()
                    return BackupFileResult.Opened(content)
                }
                "cancelled" -> {
                    clearBackupPickJs()
                    return BackupFileResult.Cancelled
                }
                "error" -> {
                    val message = backupPickErrorJs()
                    clearBackupPickJs()
                    return BackupFileResult.Failed(message.ifBlank { null })
                }
                else -> delay(50)
            }
        }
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

private fun downloadGzippedTextFileJs(fileName: String, content: String): Unit =
    js("""{
        function download(name, blob) {
            const url = URL.createObjectURL(blob);
            const anchor = document.createElement('a');
            anchor.href = url;
            anchor.download = name;
            document.body.appendChild(anchor);
            anchor.click();
            anchor.remove();
            setTimeout(function() { URL.revokeObjectURL(url); }, 10000);
        }
        const plainBlob = new Blob([content], { type: 'text/plain;charset=utf-8' });
        const plainName = fileName.replace(/\.gz$/, '');
        if (typeof CompressionStream !== 'function') {
            download(plainName, plainBlob);
            return;
        }
        new Response(plainBlob.stream().pipeThrough(new CompressionStream('gzip')))
            .arrayBuffer()
            .then(function(buffer) {
                download(fileName, new Blob([buffer], { type: 'application/gzip' }));
            })
            .catch(function() {
                download(plainName, plainBlob);
            });
    }""")

private fun startBackupPickJs(): Unit =
    js("""{
        globalThis.__vestiBackupPick = { status: 'pending' };
        const input = document.createElement('input');
        input.type = 'file';
        input.accept = '.sql,.gz,application/gzip,text/plain';
        input.style.display = 'none';
        let settled = false;
        const finish = (state) => {
            if (settled) return;
            settled = true;
            globalThis.__vestiBackupPick = state;
            input.remove();
        };
        input.addEventListener('cancel', function() {
            finish({ status: 'cancelled' });
        });
        input.addEventListener('change', async function() {
            const file = input.files && input.files[0];
            if (!file) {
                finish({ status: 'cancelled' });
                return;
            }
            try {
                const bytes = new Uint8Array(await file.arrayBuffer());
                let data = bytes;
                if (bytes.length >= 2 && bytes[0] === 0x1f && bytes[1] === 0x8b) {
                    if (typeof DecompressionStream !== 'function') {
                        finish({ status: 'error', error: 'This browser cannot decompress .gz backups' });
                        return;
                    }
                    const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip'));
                    data = new Uint8Array(await new Response(stream).arrayBuffer());
                }
                finish({ status: 'done', content: new TextDecoder('utf-8').decode(data) });
            } catch (e) {
                finish({ status: 'error', error: (e && e.message) ? e.message : String(e) });
            }
        });
        window.addEventListener('focus', function() {
            setTimeout(function() {
                if (!settled && input.files && input.files.length === 0) {
                    finish({ status: 'cancelled' });
                }
            }, 500);
        }, { once: true });
        document.body.appendChild(input);
        input.click();
    }""")

private fun backupPickStatusJs(): String =
    js("(globalThis.__vestiBackupPick && globalThis.__vestiBackupPick.status) || 'error'")

private fun backupPickContentJs(): String =
    js("(globalThis.__vestiBackupPick && globalThis.__vestiBackupPick.content) || ''")

private fun backupPickErrorJs(): String =
    js("(globalThis.__vestiBackupPick && globalThis.__vestiBackupPick.error) || ''")

private fun clearBackupPickJs(): Unit =
    js("{ globalThis.__vestiBackupPick = null; }")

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
