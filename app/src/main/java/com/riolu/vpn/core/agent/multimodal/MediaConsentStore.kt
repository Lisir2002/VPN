package com.riolu.vpn.core.agent.multimodal

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 供应商维度的图片降级授权与审计记录。
 *
 * 授权按供应商 id 持久化；审计只存错误分类、附件引用与摘要哈希等元信息，不写图片正文、base64、
 * 密钥或 Authorization。授权可从设置侧清除；审计条目带上限，超出后丢弃最旧记录。
 */
class MediaConsentStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun storedDecision(supplierId: String): MediaConsentDecision? {
        val raw = prefs.getString(consentKey(supplierId), null) ?: return null
        return runCatching { MediaConsentDecision.valueOf(raw) }.getOrNull()
    }

    /** 记录用户选择；仅“始终允许”写入供应商持久化授权，其余不改变既有授权 */
    fun recordDecision(supplierId: String, decision: MediaConsentDecision) {
        if (MediaConsentPolicy.persistForSupplier(decision)) {
            prefs.edit().putString(consentKey(supplierId), decision.name).apply()
        } else if (decision == MediaConsentDecision.Deny) {
            prefs.edit().remove(consentKey(supplierId)).apply()
        }
    }

    fun appendAudit(event: MediaConsentAudit) {
        val array = readAuditArray()
        array.put(event.toJson())
        while (array.length() > MAX_AUDIT) array.remove(0)
        prefs.edit().putString(KEY_AUDIT, array.toString()).apply()
    }

    fun auditHistory(): List<MediaConsentAudit> = readAuditArray().let { array ->
        (0 until array.length()).mapNotNull { index ->
            runCatching { array.getJSONObject(index).toAudit() }.getOrNull()
        }
    }

    /** 清除全部供应商降级授权；审计元信息保留，便于事后排查 */
    fun clearConsent() {
        prefs.all.keys.filter { it.startsWith(KEY_CONSENT_PREFIX) }.forEach { prefs.edit().remove(it).apply() }
    }

    private fun readAuditArray(): JSONArray {
        val raw = prefs.getString(KEY_AUDIT, null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    private fun consentKey(supplierId: String) = "$KEY_CONSENT_PREFIX$supplierId"

    private fun MediaConsentAudit.toJson(): JSONObject = JSONObject().apply {
        put("supplierId", supplierId)
        put("model", model)
        put("protocol", protocol)
        put("errorCode", errorCode ?: JSONObject.NULL)
        put("errorKind", errorKind.name)
        put("attachmentIds", JSONArray(attachmentIds))
        put("attachmentSha256", JSONArray(attachmentSha256))
        put("decision", decision.name)
        put("timestampMs", timestampMs)
    }

    private fun JSONObject.toAudit(): MediaConsentAudit {
        val ids = getJSONArray("attachmentIds")
        val hashes = getJSONArray("attachmentSha256")
        val errorCode = if (isNull("errorCode")) null else getInt("errorCode")
        return MediaConsentAudit(
            supplierId = getString("supplierId"),
            model = getString("model"),
            protocol = getString("protocol"),
            errorCode = errorCode,
            errorKind = MediaErrorKind.valueOf(getString("errorKind")),
            attachmentIds = (0 until ids.length()).map { ids.getString(it) },
            attachmentSha256 = (0 until hashes.length()).map { hashes.getString(it) },
            decision = MediaConsentDecision.valueOf(getString("decision")),
            timestampMs = getLong("timestampMs"),
        )
    }

    private companion object {
        const val PREFS = "riolu_media_consent"
        const val KEY_CONSENT_PREFIX = "consent:"
        const val KEY_AUDIT = "audit"
        const val MAX_AUDIT = 200
    }
}
