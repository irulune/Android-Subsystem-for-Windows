package io.github.irulune.windroid.core.deps

import io.github.irulune.windroid.core.deps.pgp.ClearSign
import io.github.irulune.windroid.core.deps.pgp.PgpException
import io.github.irulune.windroid.core.deps.pgp.TrustedKeys
import io.github.irulune.windroid.core.deps.repo.DependencyParser
import io.github.irulune.windroid.core.deps.repo.PackagesParser
import io.github.irulune.windroid.core.deps.repo.ReleaseInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DebianVersionTest {
    private fun v(s: String) = DebianVersion.parse(s)

    @Test fun ordersLikeDpkg() {
        assertTrue(v("1.0") < v("1.0.1"))
        assertTrue(v("1.0~rc1") < v("1.0"))
        assertTrue(v("1.0") < v("1.0-1"))
        assertTrue(v("1:0.1") > v("9.9"))
        assertTrue(v("26.3.1") > v("26.3"))
        assertTrue(v("11.16") > v("11.9"))
        assertTrue(v("2.1.24923-f09a19ce-2") > v("2.1.24923-f09a19ce-1"))
        assertTrue(v("1.0a") > v("1.0"))
        assertTrue(v("1.0+b1") > v("1.0"))
        assertEquals(0, v("1.00").compareTo(v("1.0")))
    }

    @Test fun checksRelations() {
        assertTrue(v("21.1.8").satisfies("<<", v("22")))
        assertFalse(v("22.0").satisfies("<<", v("22")))
        assertTrue(v("22").satisfies(">=", v("22")))
        assertTrue(v("22").satisfies("=", v("22")))
        assertFalse(v("21").satisfies(">>", v("22")))
        assertTrue(v("1").satisfies(null, null))
    }

    @Test fun rejectsGarbage() {
        assertNull(DebianVersion.parseOrNull(""))
        assertNull(DebianVersion.parseOrNull("x:1.0"))
    }
}

class IndexParsingTest {
    @Test fun parsesDependencyGroups() {
        val groups = DependencyParser.parse("fontconfig, libllvm (<< 22), vulkan-loader-generic | vulkan-loader-android, libx11 (>= 1.8.1-1)")
        assertEquals(4, groups.size)
        assertEquals("<<", groups[1][0].operator)
        assertEquals("22", groups[1][0].version)
        assertEquals(listOf("vulkan-loader-generic", "vulkan-loader-android"), groups[2].map { it.name })
        assertEquals("1.8.1-1", groups[3][0].version)
        assertTrue(DependencyParser.parse(null).isEmpty())
    }

    @Test fun readsTheRealPackageSample() {
        val packages = PackagesParser.parse(resource("/fixtures/Packages.sample"))
        val wine = packages.first { it.name == "hangover-wine" }
        assertEquals("aarch64", wine.architecture)
        assertTrue(wine.size > 100_000_000)
        assertEquals(64, wine.sha256.length)
        assertTrue(wine.installedSizeBytes > 1_000_000_000)
        assertTrue(wine.filename.endsWith(".deb"))
        assertTrue(wine.depends.any { group -> group.any { it.name == "vulkan-loader" } })
        assertTrue(packages.all { DebianVersion.parseOrNull(it.version) != null })
        assertNotNull(packages.firstOrNull { it.name == "hangover-wowbox64" })
    }

    @Test fun readsTheRealReleaseFile() {
        val info = ReleaseInfo.parse(resource("/fixtures/x11.InRelease"))
        assertNotNull(info.date)
        assertTrue("aarch64" in info.architectures)
        val entry = info.entry("main/binary-aarch64/Packages.gz")
        assertNotNull(entry)
        assertEquals(64, entry!!.sha256.length)
        assertTrue(entry.size > 1000)
    }

    @Test fun parsesBothDateForms() {
        assertNotNull(ReleaseInfo.parseDate("Tue, 8 Dec 2026 20:35:10 UTC"))
        assertNotNull(ReleaseInfo.parseDate("Tue, 8 Dec 2026 20:35:10 +0000"))
        assertNull(ReleaseInfo.parseDate("yesterday"))
    }
}

class SignatureTest {
    private val termux get() = TrustedKeys.termuxAutobuilds

    @Test fun embeddedKeyMatchesItsPinnedFingerprint() {
        assertEquals(TrustedKeys.TERMUX_AUTOBUILDS_FINGERPRINT, termux.fingerprint)
        assertEquals(4096, termux.modulus.bitLength())
    }

    @Test fun verifiesTheRealTermuxIndex() {
        val verified = ClearSign.verify(resource("/fixtures/x11.InRelease"), listOf(termux))
        assertEquals(TrustedKeys.TERMUX_AUTOBUILDS_FINGERPRINT, verified.signerFingerprint)
        assertTrue(verified.text.startsWith("Origin:") || verified.text.contains("Architectures:"))
        assertNotNull(ReleaseInfo.parse(verified.text).date)
    }

    @Test fun rejectsTheRealIndexWhenAnyByteChanges() {
        val doc = resource("/fixtures/x11.InRelease")
        val altered = doc.replaceFirst("Architectures:", "Architecturez:")
        assertFalse(altered == doc)
        expectFailure { ClearSign.verify(altered, listOf(termux)) }
    }

    @Test fun rejectsTheRealIndexForAnotherKey() {
        expectFailure { ClearSign.verify(resource("/fixtures/x11.InRelease"), listOf(TestPgp().publicKey)) }
    }

    @Test fun verifiesOwnSignaturesAndStripsEscapes() {
        val pgp = TestPgp()
        val text = "Date: Tue, 8 Dec 2026 20:35:10 UTC\n- starts with a dash   \nlast line\n"
        val verified = ClearSign.verify(pgp.clearSign(text), listOf(pgp.publicKey))
        assertEquals("Date: Tue, 8 Dec 2026 20:35:10 UTC\n- starts with a dash   \nlast line\n", verified.text)
        assertEquals(pgp.publicKey.fingerprint, verified.signerFingerprint)
    }

    @Test fun rejectsSignaturesFromUnknownSignersAndForgedText() {
        val signer = TestPgp()
        val other = TestPgp()
        expectFailure { ClearSign.verify(signer.clearSign("a\nb\n"), listOf(other.publicKey)) }
        expectFailure { ClearSign.verify(signer.clearSign("a\nb\n", signedText = "a\nc\n"), listOf(signer.publicKey)) }
    }

    @Test fun rejectsWeakHashesAndUnsignedDocuments() {
        val signer = TestPgp()
        expectFailure { ClearSign.verify(signer.clearSign("a\n", hashAlgorithm = 2), listOf(signer.publicKey)) }
        expectFailure { ClearSign.verify("Origin: x\n", listOf(signer.publicKey)) }
        expectFailure { ClearSign.verify("-----BEGIN PGP SIGNED MESSAGE-----\n\nOrigin: x\n", listOf(signer.publicKey)) }
    }

    @Test fun acceptsStrongerHashes() {
        val signer = TestPgp()
        ClearSign.verify(signer.clearSign("a\nb\n", hashAlgorithm = 10), listOf(signer.publicKey))
    }

    private fun expectFailure(block: () -> Unit) {
        try {
            block()
            fail("Expected a PgpException")
        } catch (e: PgpException) {
            // expected
        }
    }
}
