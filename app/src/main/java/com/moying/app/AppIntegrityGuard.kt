/*
 * Dual-channel APK authenticity & anti-repackaging guard for Moying Studio.
 *
 * Cross-checks:
 * 1. Android PackageManager signing certificate SHA-256 (rejects multi-signer injection);
 * 2. Direct binary read of base.apk ZIP APK Signature Scheme v2/v3 signing block (with v1 PKCS#7 fallback)
 *    to detect Java-layer PackageManager signature-hook repackaging;
 * 3. Expected official package name and non-debuggable release flag.
 *
 * Official releases inject the expected certificate fingerprint via local signing.properties / CI secrets
 * as XOR-masked blobs. Community self-builds without private signing config run cleanly as COMMUNITY_BUILD.
 */
package com.moying.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.util.zip.ZipFile

internal enum class AppIntegrityStatus {
    OFFICIAL_VERIFIED,
    COMMUNITY_BUILD,
    TAMPERED,
}

internal data class AppIntegrityReport(
    val status: AppIntegrityStatus,
    val reasons: List<String> = emptyList(),
    val certFingerprintHex: String = "",
) {
    val shortFingerprint: String
        get() {
            val upper = certFingerprintHex.uppercase()
            return if (upper.length >= 12) "${upper.take(6)}…${upper.takeLast(6)}" else upper
        }

    val statusLabel: String
        get() = when (status) {
            AppIntegrityStatus.OFFICIAL_VERIFIED -> "官方正版签名已校验"
            AppIntegrityStatus.COMMUNITY_BUILD -> "开源自编译版"
            AppIntegrityStatus.TAMPERED -> "非官方改包 · 校验未通过"
        }
}

internal object AppIntegrityGuard {
    private const val ZIP_EOCD_MAGIC = 0x06054b50
    private const val APK_SIG_BLOCK_V2_ID = 0x7109871a
    private const val APK_SIG_BLOCK_V3_ID = 0xf05368c0.toInt()
    private const val MAX_SIG_BLOCK_BYTES = 8L * 1024L * 1024L
    private val APK_SIG_BLOCK_MAGIC = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)

    @Volatile
    private var cachedReport: AppIntegrityReport? = null

    fun verify(context: Context): AppIntegrityReport {
        cachedReport?.let { return it }
        val appContext = context.applicationContext
        val expectedCert = xorDecodeHexToBytes(BuildConfig.INTEGRITY_CERT_BLOB, BuildConfig.INTEGRITY_MASK)
        val expectedPkg = xorDecodeHexToBytes(BuildConfig.INTEGRITY_PKG_BLOB, BuildConfig.INTEGRITY_MASK)
            .toString(Charsets.UTF_8)
        val enforced = BuildConfig.OFFICIAL_RELEASE_ENFORCED && expectedCert.size == 32

        val pmResult = readPackageManagerCertSha256(appContext)
        val apkPath = appContext.applicationInfo.sourceDir
            ?.takeIf { it.isNotBlank() }
            ?: appContext.applicationInfo.publicSourceDir.orEmpty()
        val rawApkCerts = if (apkPath.isNotBlank()) readRawApkCertSha256s(File(apkPath)) else emptyList()
        val isDebuggable = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val report = evaluateIntegrity(
            enforced = enforced,
            actualPackageName = appContext.packageName,
            expectedPackageName = expectedPkg,
            isDebuggable = isDebuggable,
            pmCertSha256 = pmResult.certSha256,
            pmMultipleSigners = pmResult.multipleSigners,
            rawApkCertSha256s = rawApkCerts,
            expectedCertSha256 = expectedCert,
        )
        cachedReport = report
        return report
    }

    internal fun evaluateIntegrity(
        enforced: Boolean,
        actualPackageName: String,
        expectedPackageName: String,
        isDebuggable: Boolean,
        pmCertSha256: ByteArray?,
        pmMultipleSigners: Boolean,
        rawApkCertSha256s: List<ByteArray>,
        expectedCertSha256: ByteArray,
    ): AppIntegrityReport {
        val displayCert = (rawApkCertSha256s.firstOrNull() ?: pmCertSha256)?.let(::bytesToLowerHex).orEmpty()
        if (!enforced) {
            return AppIntegrityReport(
                status = AppIntegrityStatus.COMMUNITY_BUILD,
                reasons = emptyList(),
                certFingerprintHex = displayCert,
            )
        }

        val reasons = mutableListOf<String>()
        if (expectedPackageName.isNotBlank() && actualPackageName != expectedPackageName) {
            reasons += "应用包名已被修改"
        }
        if (isDebuggable) {
            reasons += "正式包被篡改为可调试模式"
        }
        if (pmMultipleSigners) {
            reasons += "检测到多签名证书注入"
        }
        if (pmCertSha256 == null || !constantTimeEquals(pmCertSha256, expectedCertSha256)) {
            reasons += "系统签名证书与官方指纹不符"
        }
        if (rawApkCertSha256s.isEmpty() || rawApkCertSha256s.any { !constantTimeEquals(it, expectedCertSha256) }) {
            reasons += "安装包底层签名块与官方正版不一致"
        }
        if (pmCertSha256 != null && rawApkCertSha256s.isNotEmpty() &&
            rawApkCertSha256s.any { !constantTimeEquals(pmCertSha256, it) }
        ) {
            reasons += "检测到签名接口 Hook 伪造"
        }

        return if (reasons.isEmpty()) {
            AppIntegrityReport(
                status = AppIntegrityStatus.OFFICIAL_VERIFIED,
                reasons = emptyList(),
                certFingerprintHex = displayCert,
            )
        } else {
            AppIntegrityReport(
                status = AppIntegrityStatus.TAMPERED,
                reasons = reasons.distinct(),
                certFingerprintHex = displayCert,
            )
        }
    }

    internal fun xorDecodeHexToBytes(hex: String, mask: Int): ByteArray {
        val clean = hex.trim()
        if (clean.isEmpty() || clean.length % 2 != 0) return ByteArray(0)
        val count = clean.length / 2
        val out = ByteArray(count)
        for (idx in 0 until count) {
            val encoded = clean.substring(idx * 2, idx * 2 + 2).toIntOrNull(16) ?: return ByteArray(0)
            val key = (mask + idx * 17 + (idx and 3) * 13) and 0xFF
            out[idx] = (encoded xor key).toByte()
        }
        return out
    }

    internal fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size || a.isEmpty()) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or ((a[i].toInt() and 0xFF) xor (b[i].toInt() and 0xFF))
        }
        return diff == 0
    }

    internal fun bytesToLowerHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    internal fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private data class PmCertResult(
        val certSha256: ByteArray?,
        val multipleSigners: Boolean,
    )

    private fun readPackageManagerCertSha256(context: Context): PmCertResult = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo ?: return PmCertResult(null, false)
            val multiple = signingInfo.hasMultipleSigners()
            val signers = signingInfo.apkContentsSigners
            val cert = if (!multiple && signers != null && signers.size == 1) {
                sha256(signers[0].toByteArray())
            } else null
            PmCertResult(cert, multiple || (signers?.size ?: 0) > 1)
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            val sigs = info.signatures
            val multiple = (sigs?.size ?: 0) > 1
            val cert = if (!multiple && sigs != null && sigs.size == 1) {
                sha256(sigs[0].toByteArray())
            } else null
            PmCertResult(cert, multiple)
        }
    }.getOrElse { PmCertResult(null, false) }

    /**
     * 直接解析磁盘上 base.apk 的二进制签名块：
     * 优先解析 APK Signature Scheme v2/v3（Android 11+ 必选，彻底绕过 Java PackageManager Hook）；
     * 若仅存在 v1 JAR 签名则回退解析 META-INF PKCS#7 证书块。
     */
    internal fun readRawApkCertSha256s(apkFile: File): List<ByteArray> {
        if (!apkFile.isFile || !apkFile.canRead()) return emptyList()
        val v2v3 = runCatching { extractApkV2V3SigningCertSha256s(apkFile) }.getOrDefault(emptyList())
        if (v2v3.isNotEmpty()) return v2v3
        return runCatching { extractApkV1CertSha256s(apkFile) }.getOrDefault(emptyList())
    }

    internal fun extractApkV2V3SigningCertSha256s(apkFile: File): List<ByteArray> {
        RandomAccessFile(apkFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen < 22L) return emptyList()
            val tailLen = minOf(fileLen, 65535L + 22L).toInt()
            val tail = ByteArray(tailLen)
            raf.seek(fileLen - tailLen)
            raf.readFully(tail)
            val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

            var eocdPos = -1
            for (pos in tailLen - 22 downTo 0) {
                if (tailBuf.getInt(pos) == ZIP_EOCD_MAGIC) {
                    val commentLen = tailBuf.getShort(pos + 20).toInt() and 0xFFFF
                    if (pos + 22 + commentLen == tailLen) {
                        eocdPos = pos
                        break
                    }
                }
            }
            if (eocdPos < 0) return emptyList()

            val centralDirOffset = tailBuf.getInt(eocdPos + 16).toLong() and 0xFFFFFFFFL
            if (centralDirOffset < 32L || centralDirOffset > fileLen - 22L) return emptyList()

            val footer = ByteArray(24)
            raf.seek(centralDirOffset - 24L)
            raf.readFully(footer)
            for (i in APK_SIG_BLOCK_MAGIC.indices) {
                if (footer[8 + i] != APK_SIG_BLOCK_MAGIC[i]) return emptyList()
            }
            val blockSize = ByteBuffer.wrap(footer, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            if (blockSize < 24L || blockSize > MAX_SIG_BLOCK_BYTES) return emptyList()
            val totalBlockBytes = blockSize + 8L
            val blockStart = centralDirOffset - totalBlockBytes
            if (blockStart < 0L) return emptyList()

            val block = ByteArray(totalBlockBytes.toInt())
            raf.seek(blockStart)
            raf.readFully(block)
            return parseApkSigningBlockCertSha256s(block)
        }
    }

    internal fun parseApkSigningBlockCertSha256s(block: ByteArray): List<ByteArray> {
        if (block.size < 32) return emptyList()
        val buf = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.getLong(0)
        val footerSize = buf.getLong(block.size - 24)
        if (headerSize != footerSize || headerSize + 8L != block.size.toLong()) return emptyList()

        val certs = mutableListOf<ByteArray>()
        val pairsEnd = block.size - 24
        var cursor = 8
        while (cursor + 12 <= pairsEnd) {
            val pairLen = buf.getLong(cursor)
            cursor += 8
            if (pairLen < 4L || pairLen > (pairsEnd - cursor).toLong()) break
            val id = buf.getInt(cursor)
            val valueStart = cursor + 4
            val valueLen = (pairLen - 4L).toInt()
            if (id == APK_SIG_BLOCK_V2_ID || id == APK_SIG_BLOCK_V3_ID) {
                val parsed = parseSchemeV2OrV3Signers(block, valueStart, valueLen)
                if (parsed.isEmpty()) return emptyList()
                certs.addAll(parsed)
            }
            cursor += pairLen.toInt()
        }
        return certs
    }

    private fun parseSchemeV2OrV3Signers(data: ByteArray, offset: Int, length: Int): List<ByteArray> {
        if (length < 4 || offset < 0 || offset + length > data.size) return emptyList()
        val buf = ByteBuffer.wrap(data, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        val signersBytes = readLengthPrefixedSlice(buf) ?: return emptyList()
        val out = mutableListOf<ByteArray>()
        while (signersBytes.hasRemaining()) {
            val signer = readLengthPrefixedSlice(signersBytes) ?: return emptyList()
            val signedData = readLengthPrefixedSlice(signer) ?: return emptyList()
            // Skip digests length-prefixed sequence
            readLengthPrefixedSlice(signedData) ?: return emptyList()
            val certSeq = readLengthPrefixedSlice(signedData) ?: return emptyList()
            val firstCert = readLengthPrefixedSlice(certSeq) ?: return emptyList()
            val certDer = ByteArray(firstCert.remaining())
            firstCert.get(certDer)
            if (certDer.isEmpty()) return emptyList()
            out += sha256(certDer)
        }
        return out
    }

    private fun readLengthPrefixedSlice(buf: ByteBuffer): ByteBuffer? {
        if (buf.remaining() < 4) return null
        val len = buf.int
        if (len < 0 || len > buf.remaining()) return null
        val oldLimit = buf.limit()
        val start = buf.position()
        buf.limit(start + len)
        val slice = buf.slice().order(ByteOrder.LITTLE_ENDIAN)
        buf.limit(oldLimit)
        buf.position(start + len)
        return slice
    }

    private fun extractApkV1CertSha256s(apkFile: File): List<ByteArray> {
        val certs = mutableListOf<ByteArray>()
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name.uppercase()
                if (!entry.isDirectory && name.startsWith("META-INF/") &&
                    (name.endsWith(".RSA") || name.endsWith(".DSA") || name.endsWith(".EC"))
                ) {
                    zip.getInputStream(entry).use { input ->
                        val cf = CertificateFactory.getInstance("X.509")
                        val path = cf.generateCertPath(input, "PKCS7")
                        val first = path.certificates.firstOrNull()?.encoded
                        if (first != null && first.isNotEmpty()) {
                            certs += sha256(first)
                        }
                    }
                }
            }
        }
        return certs
    }
}

/** 非官方篡改/重打包顶部常驻警示条（仅在正式版签名或包名校验失败时显示，正版与开源自编译版完全零打扰）。 */
@Composable
internal fun TamperedBuildWarningBanner(
    report: AppIntegrityReport,
    modifier: Modifier = Modifier,
) {
    if (report.status != AppIntegrityStatus.TAMPERED) return
    val shape = RoundedCornerShape(Theme.Radius.Control)
    Box(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall)
            .clip(shape)
            .background(Theme.Colors.Danger.copy(alpha = 0.94f))
            .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.32f), shape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            AppText(
                "⚠ 检测到非官方改包 · 墨映官方永久免费无广告",
                style = Theme.Type.Label,
                color = Theme.Colors.OnDanger,
                maxLines = 1,
            )
            AppText(
                "此安装包已被修改或重新签名，请勿向任何渠道付费，前往 github.com/Irolumn/moying-android 获取正版。",
                style = Theme.Type.Micro,
                color = Theme.Colors.OnDanger.copy(alpha = 0.92f),
                maxLines = 2,
            )
        }
    }
}

/** 「关于墨映」卡片内的正版校验状态行与非商业开源许可摘要。 */
@Composable
internal fun AboutAuthenticityBlock(
    report: AppIntegrityReport,
    modifier: Modifier = Modifier,
) {
    val badgeBg = when (report.status) {
        AppIntegrityStatus.OFFICIAL_VERIFIED -> Theme.Colors.Success.copy(alpha = 0.16f)
        AppIntegrityStatus.COMMUNITY_BUILD -> Theme.Colors.AccentSurface.copy(alpha = 0.72f)
        AppIntegrityStatus.TAMPERED -> Theme.Colors.Danger.copy(alpha = 0.18f)
    }
    val badgeFg = when (report.status) {
        AppIntegrityStatus.OFFICIAL_VERIFIED -> Theme.Colors.Success
        AppIntegrityStatus.COMMUNITY_BUILD -> Theme.Colors.Accent
        AppIntegrityStatus.TAMPERED -> Theme.Colors.Danger
    }
    val badgePrefix = when (report.status) {
        AppIntegrityStatus.OFFICIAL_VERIFIED -> "✓ "
        AppIntegrityStatus.COMMUNITY_BUILD -> "◇ "
        AppIntegrityStatus.TAMPERED -> "⚠ "
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(badgeBg)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                AppText(
                    badgePrefix + report.statusLabel,
                    style = Theme.Type.Micro,
                    color = badgeFg,
                    maxLines = 1,
                )
            }
            if (report.shortFingerprint.isNotBlank()) {
                AppText(
                    "指纹 ${report.shortFingerprint}",
                    style = Theme.Type.NumericMicro,
                    color = Theme.Colors.Muted,
                    maxLines = 1,
                )
            }
        }
        AppText(
            if (report.status == AppIntegrityStatus.TAMPERED) {
                "校验异常：${report.reasons.joinToString("；")}。墨映官方永久免费无广告，切勿向任何渠道付费购买。"
            } else {
                "许可协议：PolyForm Noncommercial 1.0.0（仅供个人与非商业使用，禁止二创盈利、套壳插广告与冒用「墨映」商标分发）。"
            },
            style = Theme.Type.Micro,
            color = if (report.status == AppIntegrityStatus.TAMPERED) Theme.Colors.Danger else Theme.Colors.Muted,
        )
    }
}
