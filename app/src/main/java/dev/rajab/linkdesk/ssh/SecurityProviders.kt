package dev.rajab.linkdesk.ssh

import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

object SecurityProviders {
    /**
     * Replaces Android's trimmed-down "BC" provider with the full Bouncy Castle one.
     *
     * sshj looks the provider up by the name "BC" and needs Ed25519 and X25519, which the
     * platform copy lacks. Call once, before creating any sshj object.
     */
    @Synchronized
    fun installBouncyCastle() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) is BouncyCastleProvider) return
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        Security.addProvider(BouncyCastleProvider())
    }
}
