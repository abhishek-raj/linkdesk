package dev.rajab.linkdesk.ssh

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.util.Base64

class ClientKeyStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `generates an Ed25519 key once and reloads the same key`() {
        val directory = folder.newFolder("ssh")
        val first = ClientKeyStore(directory).keyPair()

        val reloaded = ClientKeyStore(directory).keyPair()

        assertArrayEquals(first.public.encoded, reloaded.public.encoded)
        assertArrayEquals(first.private.encoded, reloaded.private.encoded)
    }

    @Test
    fun `formats the public key as an authorized_keys line`() {
        val line = ClientKeyStore(folder.newFolder("ssh")).authorizedKeysLine("phone")

        val (type, blob, comment) = line.split(' ')
        val wire = DataInputStream(Base64.getDecoder().decode(blob).inputStream())
        val typeInBlob = ByteArray(wire.readInt()).also(wire::readFully).toString(Charsets.US_ASCII)
        val rawKeyLength = wire.readInt()

        assertEquals("ssh-ed25519", type)
        assertEquals("phone", comment)
        assertEquals(type, typeInBlob)
        assertEquals(32, rawKeyLength)
        assertTrue(wire.available() == 32)
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun installProvider() = SecurityProviders.installBouncyCastle()
    }
}
