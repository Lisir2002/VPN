package com.riolu.vpn.vpn

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ManifestVerifierTest {

    private fun privateKey(seed: Int): Ed25519PrivateKeyParameters =
        Ed25519PrivateKeyParameters(
            ByteArray(32) { index -> ((index * 7 + seed) and 0xff).toByte() },
            0,
        )

    private fun publicKeyBase64(key: Ed25519PrivateKeyParameters): String =
        Base64.getEncoder().encodeToString(key.generatePublicKey().encoded)

    private fun sign(key: Ed25519PrivateKeyParameters, message: ByteArray): String {
        val signer = Ed25519Signer()
        signer.init(true, key)
        signer.update(message, 0, message.size)
        return Base64.getEncoder().encodeToString(signer.generateSignature())
    }

    @Test
    fun 正确签名通过() {
        val key = privateKey(1)
        val message = "{\"tag\":\"v0.0.1-rc36\"}".toByteArray()
        assertTrue(ManifestVerifier.verifyWithKey(message, sign(key, message), publicKeyBase64(key)))
    }

    @Test
    fun 篡改原文后验签失败() {
        val key = privateKey(2)
        val message = "{\"tag\":\"v0.0.1-rc36\"}".toByteArray()
        val signature = sign(key, message)
        val tampered = "{\"tag\":\"v0.0.1-rc99\"}".toByteArray()
        assertFalse(ManifestVerifier.verifyWithKey(tampered, signature, publicKeyBase64(key)))
    }

    @Test
    fun 使用其它公钥时验签失败() {
        val signerKey = privateKey(3)
        val otherKey = privateKey(4)
        val message = "manifest".toByteArray()
        assertFalse(
            ManifestVerifier.verifyWithKey(
                message,
                sign(signerKey, message),
                publicKeyBase64(otherKey),
            ),
        )
    }

    @Test
    fun 签名长度不对或格式非法时失败() {
        val key = privateKey(5)
        val message = "manifest".toByteArray()
        val raw = Base64.getDecoder().decode(sign(key, message))
        assertEquals(64, raw.size)
        val shortSig = Base64.getEncoder().encodeToString(raw.copyOfRange(0, 63))
        assertFalse(ManifestVerifier.verifyWithKey(message, shortSig, publicKeyBase64(key)))
        assertFalse(ManifestVerifier.verifyWithKey(message, "not-base64!!", publicKeyBase64(key)))
        assertFalse(ManifestVerifier.verifyWithKey(message, "", publicKeyBase64(key)))
    }

    @Test
    fun 内置生产公钥长度为32字节() {
        assertEquals(32, Base64.getDecoder().decode(ManifestVerifier.MANIFEST_PUBLIC_KEY_BASE64).size)
    }
}
