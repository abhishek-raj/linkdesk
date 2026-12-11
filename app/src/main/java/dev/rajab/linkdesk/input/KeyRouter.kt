package dev.rajab.linkdesk.input

/**
 * Decides which key events the capture service consumes, keeping every receiver's
 * stream well-formed: once a key's DOWN is consumed its repeats and UP are too, even if
 * capture stops meanwhile, and a key pressed before capture started is never half-consumed.
 *
 * Not thread-safe; accessibility key callbacks all arrive on the main thread.
 */
class KeyRouter {
    private val consumedKeys = HashSet<Long>()

    /** Returns true if this DOWN (or auto-repeat) event should be consumed. */
    fun onKeyDown(deviceId: Int, keyCode: Int, repeatCount: Int, capture: Boolean): Boolean {
        val key = keyId(deviceId, keyCode)
        if (repeatCount == 0) {
            if (capture) consumedKeys += key else consumedKeys -= key
        }
        return key in consumedKeys
    }

    /** Returns true if this UP event should be consumed. */
    fun onKeyUp(deviceId: Int, keyCode: Int): Boolean = consumedKeys.remove(keyId(deviceId, keyCode))

    private fun keyId(deviceId: Int, keyCode: Int): Long = (deviceId.toLong() shl 32) or (keyCode.toLong() and 0xffffffffL)
}
