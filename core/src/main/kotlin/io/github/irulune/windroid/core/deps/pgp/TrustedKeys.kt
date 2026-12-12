package io.github.irulune.windroid.core.deps.pgp

import java.util.Base64

/**
 * Signing keys that are compiled into the app. They are the trust anchors for downloaded
 * indexes, so they must never be loaded from a file that a catalog update could replace.
 */
object TrustedKeys {
    const val TERMUX_AUTOBUILDS_ID = "termux-autobuilds"

    /** "Termux Releases (Termux automatic builds)", RSA 4096, no expiry. Signs packages.termux.dev. */
    const val TERMUX_AUTOBUILDS_FINGERPRINT = "CC72CF8BA7DBFA0182877D045A897D96E57CF20C"

    private val termuxBlock: String = listOf(
        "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",
        "9CjjagNJIXlMxS5Q980="
    ).joinToString("")

    val termuxAutobuilds: PgpPublicKey by lazy {
        val keys = OpenPgp.parsePublicKeys(Base64.getDecoder().decode(termuxBlock))
        keys.firstOrNull { it.fingerprint == TERMUX_AUTOBUILDS_FINGERPRINT }
            ?: throw IllegalStateException("The embedded Termux signing key does not match its pinned fingerprint")
    }

    fun byId(id: String): PgpPublicKey? = when (id) {
        TERMUX_AUTOBUILDS_ID -> termuxAutobuilds
        else -> null
    }
}
