package dev.rajab.linkdesk.ssh

import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * The app's SSH client identity: one Ed25519 key pair, generated on first use and kept in
 * [directory], which should be app-private and excluded from backups.
 *
 * Requires [SecurityProviders.installBouncyCastle].
 */
class ClientKeyStore(private val directory: File) {
    private val privateKeyFile = File(directory, "client_ed25519.pk8")
    private val publicKeyFile = File(directory, "client_ed25519.pub.der")
    private var cached: KeyPair? = null

    @Synchronized
    fun keyPair(): KeyPair = cached ?: (load() ?: generate().also(::save)).also { cached = it }

    /** The public key in `authorized_keys` format. */
    fun authorizedKeysLine(comment: String = DEFAULT_COMMENT): String = toAuthorizedKeysLine(keyPair().public, comment)

    private fun load(): KeyPair? {
        if (!privateKeyFile.isFile || !publicKeyFile.isFile) return null
        val factory = KeyFactory.getInstance(ALGORITHM, PROVIDER)
        return KeyPair(
            factory.generatePublic(X509EncodedKeySpec(publicKeyFile.readBytes())),
            factory.generatePrivate(PKCS8EncodedKeySpec(privateKeyFile.readBytes())),
        )
    }

    private fun generate(): KeyPair = KeyPairGenerator.getInstance(ALGORITHM, PROVIDER).generateKeyPair()

    private fun save(keyPair: KeyPair) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create $directory" }
        writeAtomically(publicKeyFile, keyPair.public.encoded)
        writeAtomically(privateKeyFile, keyPair.private.encoded)
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(target)) { "Cannot write $target" }
    }

    companion object {
        private const val ALGORITHM = "Ed25519"
        private const val PROVIDER = "BC"
        private const val DEFAULT_COMMENT = "linkdesk"

        fun toAuthorizedKeysLine(publicKey: PublicKey, comment: String): String {
            val blob = Buffer.PlainBuffer().putPublicKey(publicKey).compactData
            return "${KeyType.fromKey(publicKey)} ${Base64.getEncoder().encodeToString(blob)} $comment"
        }
    }
}
