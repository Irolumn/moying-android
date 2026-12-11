package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class TvBoxConfigNormalizerTest {

    @Test
    fun cleanSingleUrlAndMultiUrls_handlesTrailingPunctuationAndBatches() {
        assertEquals("https://xh.159e.cn/", TvBoxConfigNormalizer.cleanSingleUrlCandidate("  https://xh.159e.cn/， "))
        val batch = TvBoxConfigNormalizer.extractMultiSubscriptionUrls(
            """
            https://xh.159e.cn/
            https://6.180189.com/?source=json&token=9DZ3NAF7，
            """.trimIndent(),
        )
        assertEquals(
            listOf("https://xh.159e.cn/", "https://6.180189.com/?source=json&token=9DZ3NAF7"),
            batch,
        )
        assertNull(TvBoxConfigNormalizer.extractMultiSubscriptionUrls("CCTV1,http://example.com/1.m3u8\nCCTV2,http://example.com/2.m3u8"))
    }

    @Test
    fun sanitizeTvBoxJson_stripsInlineCommentsAndTrailingCommasWhilePreservingUrls() {
        val raw = """
            // 顶部注释
            {
              "spider": "./lib/a.jar", // 行尾注释
              /* 块注释 */
              "sites": [
                {"name": "示例源", "type": 1, "api": "https://api.example.com/vod//list",},
              ],
            }
        """.trimIndent()
        val cleaned = TvBoxConfigNormalizer.sanitizeTvBoxJson(raw)
        assertTrue(cleaned.contains("\"https://api.example.com/vod//list\""))
        assertTrue(!cleaned.contains("顶部注释"))
        assertTrue(!cleaned.contains("行尾注释"))
        assertTrue(!cleaned.contains("块注释"))
        assertTrue(!cleaned.contains(",}"))
        assertTrue(!cleaned.contains(",]"))
    }

    @Test
    fun decodeObfuscatedConfig_decodesStarBase64AndAes2423() {
        val json = """{"sites":[{"name":"Test","type":1,"api":"https://example.com/vod"}]}"""
        val b64 = "PNG_STUB**" + Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        assertEquals(json, TvBoxConfigNormalizer.decodeObfuscatedConfig(b64))

        // 构造标准 2423...2324...<13字节IV> AES-128-CBC TVBox 加密样本
        val key = "moyingkey"
        val iv = "1700000000000"
        val keyBytes = key.padEnd(16, '0').toByteArray(Charsets.UTF_8)
        val ivBytes = iv.padEnd(16, '0').toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        val encrypted = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val hex = buildString {
            append("2423")
            key.toByteArray(Charsets.UTF_8).forEach { append("%02x".format(it)) }
            append("2324")
            encrypted.forEach { append("%02x".format(it)) }
            iv.toByteArray(Charsets.UTF_8).forEach { append("%02x".format(it)) }
        }
        assertEquals(json, TvBoxConfigNormalizer.decodeObfuscatedConfig(hex))
    }
}
