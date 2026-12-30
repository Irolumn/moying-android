package com.moying.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AppIntegrityGuardTest {

    private fun encodeWithRollingMask(raw: ByteArray, mask: Int): String =
        raw.mapIndexed { idx, b ->
            val key = (mask + idx * 17 + (idx and 3) * 13) and 0xFF
            "%02x".format((b.toInt() and 0xFF) xor key)
        }.joinToString("")

    private fun lenPrefixed(payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(4 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }

    private fun buildSyntheticApkSigningBlock(schemeId: Int, fakeCertDer: ByteArray): ByteArray {
        val digests = lenPrefixed(byteArrayOf(1, 2, 3, 4))
        val certs = lenPrefixed(lenPrefixed(fakeCertDer))
        val signedData = lenPrefixed(digests + certs)
        val signer = lenPrefixed(signedData)
        val signers = lenPrefixed(signer)
        val pairLen = 4L + signers.size.toLong()

        val pairs = ByteArrayOutputStream().apply {
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(pairLen).array())
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(schemeId).array())
            write(signers)
        }.toByteArray()

        val blockSize = pairs.size.toLong() + 24L
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(blockSize).array())
        out.write(pairs)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(blockSize).array())
        out.write("APK Sig Block 42".toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    @Test
    fun xorDecodeHexToBytes_roundTripsPackageNameAndCertFingerprint() {
        val mask = 0x5D
        val pkgBytes = "com.moying.app".toByteArray(Charsets.UTF_8)
        val encodedPkg = encodeWithRollingMask(pkgBytes, mask)
        assertArrayEquals(pkgBytes, AppIntegrityGuard.xorDecodeHexToBytes(encodedPkg, mask))

        val certBytes = ByteArray(32) { (it * 7 + 3).toByte() }
        val encodedCert = encodeWithRollingMask(certBytes, mask)
        assertArrayEquals(certBytes, AppIntegrityGuard.xorDecodeHexToBytes(encodedCert, mask))
        assertEquals(0, AppIntegrityGuard.xorDecodeHexToBytes("zz", mask).size)
        assertEquals(0, AppIntegrityGuard.xorDecodeHexToBytes("abc", mask).size)
    }

    @Test
    fun constantTimeEquals_detectsSingleBitDifferences() {
        val a = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val b = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val c = byteArrayOf(0x12, 0x34, 0x56, 0x79)
        assertTrue(AppIntegrityGuard.constantTimeEquals(a, b))
        assertFalse(AppIntegrityGuard.constantTimeEquals(a, c))
        assertFalse(AppIntegrityGuard.constantTimeEquals(a, byteArrayOf(0x12)))
        assertFalse(AppIntegrityGuard.constantTimeEquals(ByteArray(0), ByteArray(0)))
    }

    @Test
    fun parseApkSigningBlock_extractsExactSha256FromV2AndV3Schemes() {
        val fakeCert = "Moying-Official-Cert-DER-Bytes-2026".toByteArray(Charsets.UTF_8)
        val expectedHash = AppIntegrityGuard.sha256(fakeCert)

        val v2Block = buildSyntheticApkSigningBlock(0x7109871a, fakeCert)
        val v2Hashes = AppIntegrityGuard.parseApkSigningBlockCertSha256s(v2Block)
        assertEquals(1, v2Hashes.size)
        assertArrayEquals(expectedHash, v2Hashes[0])

        val v3Block = buildSyntheticApkSigningBlock(0xf05368c0.toInt(), fakeCert)
        val v3Hashes = AppIntegrityGuard.parseApkSigningBlockCertSha256s(v3Block)
        assertEquals(1, v3Hashes.size)
        assertArrayEquals(expectedHash, v3Hashes[0])
    }

    @Test
    fun evaluateIntegrity_handlesOfficialCommunityHookedAndRepackagedCases() {
        val official = AppIntegrityGuard.sha256("official".toByteArray())
        val attacker = AppIntegrityGuard.sha256("attacker".toByteArray())

        // 1. Official verified release
        val ok = AppIntegrityGuard.evaluateIntegrity(
            enforced = true,
            actualPackageName = "com.moying.app",
            expectedPackageName = "com.moying.app",
            isDebuggable = false,
            pmCertSha256 = official,
            pmMultipleSigners = false,
            rawApkCertSha256s = listOf(official),
            expectedCertSha256 = official,
        )
        assertEquals(AppIntegrityStatus.OFFICIAL_VERIFIED, ok.status)
        assertTrue(ok.reasons.isEmpty())

        // 2. Open-source community self-build (enforced = false)
        val community = AppIntegrityGuard.evaluateIntegrity(
            enforced = false,
            actualPackageName = "com.custom.fork",
            expectedPackageName = "com.moying.app",
            isDebuggable = true,
            pmCertSha256 = attacker,
            pmMultipleSigners = false,
            rawApkCertSha256s = listOf(attacker),
            expectedCertSha256 = ByteArray(0),
        )
        assertEquals(AppIntegrityStatus.COMMUNITY_BUILD, community.status)

        // 3. Simulated PackageManager signature-hook killer: PM lies and returns official, raw APK reveals attacker
        val hooked = AppIntegrityGuard.evaluateIntegrity(
            enforced = true,
            actualPackageName = "com.moying.app",
            expectedPackageName = "com.moying.app",
            isDebuggable = false,
            pmCertSha256 = official,
            pmMultipleSigners = false,
            rawApkCertSha256s = listOf(attacker),
            expectedCertSha256 = official,
        )
        assertEquals(AppIntegrityStatus.TAMPERED, hooked.status)
        assertTrue(hooked.reasons.any { it.contains("Hook") })

        // 4. Renamed & debuggable repackage with multi-signer injection
        val repackaged = AppIntegrityGuard.evaluateIntegrity(
            enforced = true,
            actualPackageName = "com.pirate.ads.moying",
            expectedPackageName = "com.moying.app",
            isDebuggable = true,
            pmCertSha256 = attacker,
            pmMultipleSigners = true,
            rawApkCertSha256s = listOf(attacker),
            expectedCertSha256 = official,
        )
        assertEquals(AppIntegrityStatus.TAMPERED, repackaged.status)
        assertTrue(repackaged.reasons.any { it.contains("包名") })
        assertTrue(repackaged.reasons.any { it.contains("调试") })
        assertTrue(repackaged.reasons.any { it.contains("多签名") })
    }
}
