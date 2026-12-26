package dev.rajab.linkdesk.browser

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/**
 * Clears the certificate exceptions added with "Accept the Risk and Continue" on the error page.
 * GeckoView's StorageController can't: none of its ClearFlags reaches Gecko's certificate
 * overrides except ClearFlags.ALL, which clears everything. So the built-in extension's
 * background script (assets/linkdesk/extension/background.js) keeps a native port open, and
 * clears them through its privileged experiment API (extension/certs/api.js).
 *
 * Threading: main thread only, as GeckoView's ports are.
 */
class CertExceptions {
    private val handler = Handler(Looper.getMainLooper())
    private var port: WebExtension.Port? = null
    private var nextId = 0
    private val pending = mutableMapOf<Int, (Boolean) -> Unit>()

    // Requests made before the background script connected (e.g. the browser engine just started).
    private val waiting = mutableListOf<Int>()

    /** Takes the background script's [port], called when it connects. */
    fun attach(newPort: WebExtension.Port) {
        port = newPort
        waiting.forEach(::send)
        waiting.clear()
        newPort.setDelegate(
            object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    val reply = message as? JSONObject ?: return
                    if (reply.optString("type") != "certExceptionsCleared") return
                    pending.remove(reply.optInt("id", -1))?.invoke(reply.optBoolean("ok"))
                }

                override fun onDisconnect(port: WebExtension.Port) {
                    if (this@CertExceptions.port === port) this@CertExceptions.port = null
                    fail()
                }
            },
        )
    }

    /**
     * Forgets every certificate exception; [onDone] gets whether that worked. Waits a while for
     * the background script if it has not connected yet, e.g. while the browser engine starts.
     */
    fun clear(onDone: (Boolean) -> Unit) {
        val id = nextId++
        pending[id] = onDone
        if (port == null) waiting += id else send(id)
        handler.postDelayed({
            waiting.remove(id)
            pending.remove(id)?.invoke(false)
        }, TIMEOUT_MS)
    }

    private fun send(id: Int) {
        port?.postMessage(JSONObject().put("type", "clearCertExceptions").put("id", id))
    }

    // The port went: requests already sent get no answer; those not yet sent wait for the next port.
    private fun fail() {
        val sent = pending.filterKeys { it !in waiting }
        sent.keys.forEach(pending::remove)
        sent.values.forEach { it(false) }
    }

    private companion object {
        // Long enough for the browser engine to start when it was not running.
        const val TIMEOUT_MS = 20_000L
    }
}
