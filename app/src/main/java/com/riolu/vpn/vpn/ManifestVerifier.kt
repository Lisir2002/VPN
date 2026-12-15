package com.riolu.vpn.vpn

import com.riolu.vpn.log.RioluLogger
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.util.Base64

/**
 * 发布清单数字签名验签（Ed25519）。
 *
 * 清单（kernel.json / version.json / fonts/fonts.json）解析使用前，必须先用
 * 内置公钥对下载原文验签：签名是与清单同线路下发的旁路文件 `<清单 URL>.sig`，
 * 内容为 base64 单行的 64 字节 Ed25519 签名。验签不过一律拒绝使用，镜像只当传输通道。
 *
 * 算法实现用 BouncyCastle（bcprov-jdk18on，纯 Java）：java.security 的原生
 * Ed25519 要 API 33+，本工程 minSdk 26，用不上。签名脚本见 scripts/sign-manifest.py。
 */
object ManifestVerifier {

    private const val TAG = "ManifestVerifier"

    /**
     * 清单签名公钥：base64 单行裸公钥（32 字节）。
     *
     * 正式发布公钥 2026-12-15（scripts/sign-manifest.py generate-key 生成，
     * 私钥只留发布机，keys/ 不入库）。密钥轮换时才替换本常量：
     * 生成新密钥对 → 粘贴脚本打印的常量 → 用新私钥重签全部清单并随包上传 `.sig`。
     * 详见 scripts/README-signing.md。
     */
    const val MANIFEST_PUBLIC_KEY_BASE64: String = "gb1U2I4ZFqW5CAeHEofsbMrOi/0jo0xW/CCP+Vw2pYY="

    /** Ed25519 裸公钥长度（字节） */
    private const val PUBLIC_KEY_BYTES = 32

    /** Ed25519 签名长度（字节） */
    private const val SIGNATURE_BYTES = 64

    /**
     * 对清单下载原文做 Ed25519 验签。
     *
     * @param originalBytes 清单原文的原始下载字节（不要用转码后的字符串再取字节）
     * @param sigText 旁路签名文件的内容：base64 单行 64 字节签名
     * @return 验签通过返回 true；签名缺失、格式不对、长度不对或验签失败一律 false
     */
    fun verify(originalBytes: ByteArray, sigText: String): Boolean =
        verifyWithKey(originalBytes, sigText, MANIFEST_PUBLIC_KEY_BASE64)

    /** 使用指定 base64 裸公钥验签，供密钥轮换与单元测试使用 */
    internal fun verifyWithKey(
        originalBytes: ByteArray,
        sigText: String,
        publicKeyBase64: String,
    ): Boolean {
        val signature = decodeBase64(sigText.trim())
        if (signature == null || signature.size != SIGNATURE_BYTES) {
            RioluLogger.w(TAG, "签名缺失或格式不对，验签失败")
            return false
        }
        val publicKey = decodeBase64(publicKeyBase64)
        if (publicKey == null || publicKey.size != PUBLIC_KEY_BYTES) {
            RioluLogger.w(TAG, "内置公钥格式不对，验签失败")
            return false
        }
        val ok = runCatching {
            val params = Ed25519PublicKeyParameters(publicKey, 0)
            val signer = Ed25519Signer()
            signer.init(false, params)
            signer.update(originalBytes, 0, originalBytes.size)
            signer.verifySignature(signature)
        }.getOrElse { error ->
            RioluLogger.w(TAG, "验签异常：${error.message}")
            false
        }
        if (!ok) RioluLogger.w(TAG, "验签未通过，拒绝使用该清单")
        return ok
    }

    /** base64 解码；空串与非法字符都算失败 */
    private fun decodeBase64(text: String): ByteArray? {
        if (text.isEmpty()) return null
        return runCatching { Base64.getDecoder().decode(text) }.getOrNull()
    }
}
