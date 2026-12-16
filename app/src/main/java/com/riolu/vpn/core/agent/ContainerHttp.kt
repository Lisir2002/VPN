package com.riolu.vpn.core.agent

import java.util.Base64

/** 容器内一次 HTTP 请求的结果 */
data class ContainerHttpResponse(
    val status: Int,
    val location: String?,
    val body: String,
)

/**
 * 在容器里发 HTTP 请求的脚本构造与输出解析。
 *
 * 优先使用容器里的 curl，缺失时退回 busybox wget；应用进程不再直接用 OkHttp 发工具请求，
 * 只负责传入地址、方法、正文与请求头，并解析容器返回的状态码、跳转地址与正文。
 */
object ContainerHttp {

    const val MAX_REQUEST_BODY_BYTES = 48 * 1024
    const val MAX_RESPONSE_BYTES = 480 * 1024

    private const val STATUS_MARKER = "__RIOLU_STATUS__"
    private const val LOCATION_MARKER = "__RIOLU_LOCATION__"
    private const val BODY_MARKER = "__RIOLU_BODY__"
    private const val ERROR_MARKER = "__RIOLU_ERROR__"

    private val HEADER_NAME = Regex("^[A-Za-z0-9-]+$")

    /** 校验请求头，返回错误说明；合法返回 null */
    fun validateHeaders(headers: Map<String, String>): String? {
        for ((name, value) in headers) {
            if (!HEADER_NAME.matches(name)) return "请求头名称不合法：" + name
            if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
                return "请求头内容包含非法换行：" + name
            }
            if (name.length + value.length > 8192) return "请求头过长：" + name
        }
        return null
    }

    fun buildCommand(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
    ): String {
        val verb = method.trim().uppercase()
        val headerArgs = headers.entries.joinToString(" ") { (name, value) ->
            "--header " + ContainerFiles.quote("$name: $value")
        }
        val headerPart = if (headerArgs.isBlank()) "" else "$headerArgs "
        val requestBody = if (verb == "POST" && !body.isNullOrEmpty()) {
            val encoded = Base64.getEncoder().encodeToString(body.toByteArray(Charsets.UTF_8))
            "printf '%s' ${ContainerFiles.quote(encoded)} | /bin/base64 -d > \"\$d/request\" || exit 1\n"
        } else {
            ""
        }
        val bodyInit = if (verb == "POST" && body.isNullOrEmpty()) ": > \"\$d/request\"\n" else requestBody
        val curlBody = if (verb == "POST") "--data-binary @\"\$d/request\" " else ""
        val wgetBody = if (verb == "POST") "--post-file \"\$d/request\" " else ""
        return """
            set +e
            d=${'$'}(mktemp -d /tmp/riolu-http.XXXXXX 2>/dev/null) || exit 1
            trap 'rm -rf "${'$'}d"' EXIT
            $bodyInit
            if [ -x /usr/bin/curl ]; then
              /usr/bin/curl -sS --connect-timeout 10 --max-time 25 -D "${'$'}d/headers" -o "${'$'}d/out" $headerPart$curlBody${ContainerFiles.quote(url)}
              rc=${'$'}?
            else
              /usr/bin/wget -S -O "${'$'}d/out" -T 25 $headerPart$wgetBody${ContainerFiles.quote(url)} 2>"${'$'}d/headers"
              rc=${'$'}?
            fi
            status=${'$'}(sed -n 's/^[[:space:]]*HTTP\/[0-9.]*[[:space:]]*\([0-9][0-9][0-9]\).*/\1/p' "${'$'}d/headers" | tail -n 1)
            location=${'$'}(sed -n 's/^[[:space:]]*[Ll][Oo][Cc][Aa][Tt][Ii][Oo][Nn]:[[:space:]]*//p' "${'$'}d/headers" | tail -n 1 | tr -d '\r')
            if [ -z "${'$'}status" ]; then
              echo "$ERROR_MARKER"
              tail -c 600 "${'$'}d/headers"
              exit 1
            fi
            printf '$STATUS_MARKER%s\n' "${'$'}status"
            printf '$LOCATION_MARKER%s\n' "${'$'}location"
            printf '$BODY_MARKER\n'
            if [ -f "${'$'}d/out" ]; then head -c $MAX_RESPONSE_BYTES "${'$'}d/out"; fi
            exit ${'$'}rc
        """.trimIndent()
    }

    /** 解析容器脚本输出；缺少状态行时返回 null，由调用方读取错误详情 */
    fun parseOutput(raw: String): ContainerHttpResponse? {
        if (raw.contains(ERROR_MARKER)) return null
        val bodyIndex = raw.indexOf(BODY_MARKER)
        if (bodyIndex < 0) return null
        val headerPart = raw.substring(0, bodyIndex)
        val status = headerPart.lineSequence()
            .firstOrNull { it.startsWith(STATUS_MARKER) }
            ?.removePrefix(STATUS_MARKER)
            ?.trim()
            ?.toIntOrNull()
            ?: return null
        val location = headerPart.lineSequence()
            .firstOrNull { it.startsWith(LOCATION_MARKER) }
            ?.removePrefix(LOCATION_MARKER)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val body = raw.substring(bodyIndex + BODY_MARKER.length).let { text ->
            when {
                text.startsWith("\r\n") -> text.substring(2)
                text.startsWith("\n") -> text.substring(1)
                else -> text
            }
        }
        return ContainerHttpResponse(status, location, body)
    }
}