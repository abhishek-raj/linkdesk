package dev.rajab.linkdesk.ssh

import java.security.MessageDigest
import java.util.Base64

/** Persists one known host key per host. Values are opaque to the storage. */
interface HostKeyStorage {
    fun read(hostId: String): String?
    fun write(hostId: String, value: String)
    fun delete(hostId: String)
}

/**
 * Trust-on-first-use host key verification: the first key a host presents is remembered,
 * and any later, different key is rejected until the user explicitly forgets the old one.
 */
class KnownHosts(private val storage: HostKeyStorage) {

    sealed interface Verdict {
        data class Trusted(val fingerprint: String, val firstUse: Boolean) : Verdict
        data class Mismatch(val expectedFingerprint: String, val actualFingerprint: String) : Verdict
    }

    @Synchronized
    fun verify(host: String, port: Int, keyType: String, keyBlob: ByteArray): Verdict {
        val hostId = hostId(host, port)
        val presented = StoredKey(keyType, keyBlob)
        val saved = storage.read(hostId)
        if (saved == null) {
            storage.write(hostId, presented.serialize())
            return Verdict.Trusted(fingerprint(keyBlob), firstUse = true)
        }
        // An unreadable entry is never silently replaced; the user must forget it first.
        val known = StoredKey.parse(saved)
            ?: return Verdict.Mismatch(UNREADABLE_FINGERPRINT, fingerprint(keyBlob))
        return if (known == presented) {
            Verdict.Trusted(fingerprint(keyBlob), firstUse = false)
        } else {
            Verdict.Mismatch(fingerprint(known.blob), fingerprint(keyBlob))
        }
    }

    /** The key type remembered for this host, so negotiation asks for the same key again. */
    @Synchronized
    fun knownKeyType(host: String, port: Int): String? =
        storage.read(hostId(host, port))?.let(StoredKey::parse)?.type

    @Synchronized
    fun forget(host: String, port: Int) = storage.delete(hostId(host, port))

    private class StoredKey(val type: String, val blob: ByteArray) {
        fun serialize(): String = "$type ${Base64.getEncoder().encodeToString(blob)}"

        override fun equals(other: Any?): Boolean =
            other is StoredKey && type == other.type && blob.contentEquals(other.blob)

        override fun hashCode(): Int = 31 * type.hashCode() + blob.contentHashCode()

        companion object {
            fun parse(value: String): StoredKey? {
                val parts = value.split(' ')
                if (parts.size != 2) return null
                val blob = runCatching { Base64.getDecoder().decode(parts[1]) }.getOrNull() ?: return null
                return StoredKey(parts[0], blob)
            }
        }
    }

    companion object {
        const val UNREADABLE_FINGERPRINT = "unreadable saved key"

        fun hostId(host: String, port: Int): String = "[${host.lowercase()}]:$port"

        /** The OpenSSH-style SHA-256 fingerprint, e.g. `SHA256:abc...`. */
        fun fingerprint(keyBlob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }
    }
}
