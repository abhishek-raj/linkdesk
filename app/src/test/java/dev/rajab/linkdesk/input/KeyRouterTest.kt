package dev.rajab.linkdesk.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyRouterTest {
    private val router = KeyRouter()
    private val keyboard = 7
    private val keyA = 29

    @Test
    fun `consumes a captured key's repeats and release even after capture stops`() {
        assertTrue(router.onKeyDown(keyboard, keyA, repeatCount = 0, capture = true))

        assertTrue(router.onKeyDown(keyboard, keyA, repeatCount = 1, capture = false))
        assertTrue(router.onKeyUp(keyboard, keyA))
    }

    @Test
    fun `never half-consumes a key pressed before capture started`() {
        assertFalse(router.onKeyDown(keyboard, keyA, repeatCount = 0, capture = false))

        assertFalse(router.onKeyDown(keyboard, keyA, repeatCount = 1, capture = true))
        assertFalse(router.onKeyUp(keyboard, keyA))
    }

    @Test
    fun `tracks the same key on different devices separately`() {
        router.onKeyDown(keyboard, keyA, repeatCount = 0, capture = true)

        assertFalse(router.onKeyUp(deviceId = 8, keyCode = keyA))
        assertTrue(router.onKeyUp(keyboard, keyA))
    }
}
