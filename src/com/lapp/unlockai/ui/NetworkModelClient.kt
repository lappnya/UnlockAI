package com.lapp.unlockai.ui

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import javax.net.ssl.SSLException

/**
 * 直连 OpenAI Chat Completions 与 Anthropic Messages 协议的 HTTPS 客户端。
 * 仅在 com.lapp.unlockai 应用进程内运行，API Key 绝不跨进程传递或输出到日志。
 */
object NetworkModelClient {

    private const val ANTHROPIC_VERSION = "2023-06-01"
    private const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4_096
    private const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
    private const val DEFAULT_STREAM_CONNECT_TIMEOUT_MS = 10_000
    private const val DEFAULT_STREAM_MAX_TOTAL_MS = 300_000
    private const val MAX_ERROR_PREVIEW_CHARS = 240

    data class CompletionResult(
        val success: Boolean,
        val text: String = "",
        val latencyMs: Long = 0L,
        val httpCode: Int = 0,
        val errorMessage: String = "",
        val endpoint: String = ""
    )

    /**
     * 校验接口地址是否满足 HTTPS 安全要求；通过返回 null，不通过返回中文错误说明。
     */
    fun validateHttpsUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return "接口地址不能为空"
        }
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            return "出于隐私安全要求，不支持明文 http://，请改用 https:// 加密地址"
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return "接口地址必须以 https:// 开头"
        }
        return try {
            val uri = URI(trimmed)
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
                "接口地址格式无效，请检查域名是否完整"
            } else {
                null
            }
        } catch (_: Throwable) {
            "接口地址格式无法解析"
        }
    }

    /**
     * 根据所选协议与 Base URL 拼接真实请求地址。
     */
    fun resolveEndpoint(protocol: NetworkApiProtocol, baseUrl: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        return when (protocol) {
            NetworkApiProtocol.OPENAI -> {
                if (cleanBase.endsWith("/chat/completions", ignoreCase = true)) {
                    cleanBase
                } else {
                    "$cleanBase/chat/completions"
                }
            }
            NetworkApiProtocol.ANTHROPIC -> {
                if (cleanBase.endsWith("/messages", ignoreCase = true)) {
                    cleanBase
                } else {
                    "$cleanBase/messages"
                }
            }
        }
    }

    /**
     * 发送一条轻量探测请求，验证当前协议、接口地址、API Key 与模型是否可用。
     */
    fun testConnection(
        protocol: NetworkApiProtocol,
        baseUrl: String,
        apiKey: String,
        modelName: String,
        timeoutMs: Int = 30_000,
        disableThinking: Boolean = true
    ): CompletionResult {
        return requestChatCompletionStream(
            protocol = protocol,
            baseUrl = baseUrl,
            apiKey = apiKey,
            modelName = modelName,
            systemPrompt = "你是连接测试助手。",
            userPrompt = "请只回复：OK",
            maxTokens = null,
            idleTimeoutMs = timeoutMs,
            disableThinking = disableThinking
        )
    }

    /**
     * 向指定协议发起同步 HTTPS 对话请求。调用方需自行保证在非主线程执行。
     */
    fun requestChatCompletion(
        protocol: NetworkApiProtocol,
        baseUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String?,
        userPrompt: String,
        maxTokens: Int? = null,
        timeoutMs: Int = 15_000,
        disableThinking: Boolean = true
    ): CompletionResult {
        val startTime = System.currentTimeMillis()
        val urlProblem = validateHttpsUrl(baseUrl)
        if (urlProblem != null) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = urlProblem
            )
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "API Key 尚未填写"
            )
        }
        val cleanModel = modelName.trim()
        if (cleanModel.isEmpty()) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "模型名称不能为空"
            )
        }

        val endpoint = resolveEndpoint(protocol, baseUrl)
        val totalBudgetMs = timeoutMs.coerceAtLeast(1_500)
        val requestBody = buildRequestBody(
            protocol = protocol,
            modelName = cleanModel,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = maxTokens,
            disableThinking = disableThinking
        )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                connectTimeout = totalBudgetMs.coerceAtMost(DEFAULT_CONNECT_TIMEOUT_MS)
                readTimeout = totalBudgetMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                when (protocol) {
                    NetworkApiProtocol.OPENAI -> {
                        setRequestProperty("Authorization", "Bearer $cleanKey")
                    }
                    NetworkApiProtocol.ANTHROPIC -> {
                        setRequestProperty("x-api-key", cleanKey)
                        setRequestProperty("anthropic-version", ANTHROPIC_VERSION)
                    }
                }
            }

            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(requestBody.toString())
                writer.flush()
            }

            val remainingMs = (totalBudgetMs - elapsedSince(startTime)).toInt().coerceAtLeast(500)
            conn.readTimeout = remainingMs

            val httpCode = conn.responseCode
            val rawResponse = readResponseBody(
                if (httpCode in 200..299) conn.inputStream else conn.errorStream
            )

            if (httpCode in 200..299) {
                val content = extractReplyText(protocol, rawResponse)
                if (content.isNotEmpty()) {
                    CompletionResult(
                        success = true,
                        text = content,
                        latencyMs = elapsedSince(startTime),
                        httpCode = httpCode,
                        endpoint = endpoint
                    )
                } else {
                    CompletionResult(
                        success = false,
                        latencyMs = elapsedSince(startTime),
                        httpCode = httpCode,
                        errorMessage = diagnoseEmptyReply(protocol, rawResponse),
                        endpoint = endpoint
                    )
                }
            } else {
                val detail = extractErrorDetail(rawResponse)
                CompletionResult(
                    success = false,
                    latencyMs = elapsedSince(startTime),
                    httpCode = httpCode,
                    errorMessage = formatHttpError(httpCode, detail),
                    endpoint = endpoint
                )
            }
        } catch (_: SocketTimeoutException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "请求超时（超过 ${totalBudgetMs / 1000.0} 秒未收到完整响应）",
                endpoint = endpoint
            )
        } catch (_: UnknownHostException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "域名无法解析，请检查接口地址或手机网络连接",
                endpoint = endpoint
            )
        } catch (e: SSLException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "HTTPS 证书或安全连接校验失败：${sanitizeExceptionMessage(e)}",
                endpoint = endpoint
            )
        } catch (e: Throwable) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "网络请求失败：${sanitizeExceptionMessage(e)}",
                endpoint = endpoint
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * 向指定协议发起流式（SSE）同步 HTTPS 请求。
     * 只要服务端持续输出思考内容或正文文本，就不断刷新无输出超时计时；
     * 仅在连续超过 idleTimeoutMs 未收到有效输出增量（或异常中断）时判定超时。
     */
    fun requestChatCompletionStream(
        protocol: NetworkApiProtocol,
        baseUrl: String,
        apiKey: String,
        modelName: String,
        systemPrompt: String?,
        userPrompt: String,
        maxTokens: Int? = null,
        idleTimeoutMs: Int = 30_000,
        maxTotalMs: Int = DEFAULT_STREAM_MAX_TOTAL_MS,
        disableThinking: Boolean = true
    ): CompletionResult {
        val startTime = System.currentTimeMillis()
        val urlProblem = validateHttpsUrl(baseUrl)
        if (urlProblem != null) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = urlProblem
            )
        }
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "API Key 尚未填写"
            )
        }
        val cleanModel = modelName.trim()
        if (cleanModel.isEmpty()) {
            return CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "模型名称不能为空"
            )
        }

        val endpoint = resolveEndpoint(protocol, baseUrl)
        val idleBudgetMs = idleTimeoutMs.coerceAtLeast(5_000)
        val totalCapMs = maxTotalMs.coerceAtLeast(idleBudgetMs * 2)
        val requestBody = buildRequestBody(
            protocol = protocol,
            modelName = cleanModel,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = maxTokens,
            stream = true,
            disableThinking = disableThinking
        )

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doInput = true
                doOutput = true
                useCaches = false
                instanceFollowRedirects = false
                connectTimeout = idleBudgetMs.coerceAtMost(DEFAULT_STREAM_CONNECT_TIMEOUT_MS)
                readTimeout = idleBudgetMs
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "text/event-stream, application/json")
                setRequestProperty("Cache-Control", "no-cache")
                when (protocol) {
                    NetworkApiProtocol.OPENAI -> {
                        setRequestProperty("Authorization", "Bearer $cleanKey")
                    }
                    NetworkApiProtocol.ANTHROPIC -> {
                        setRequestProperty("x-api-key", cleanKey)
                        setRequestProperty("anthropic-version", ANTHROPIC_VERSION)
                    }
                }
            }

            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(requestBody.toString())
                writer.flush()
            }

            val httpCode = conn.responseCode
            if (httpCode !in 200..299) {
                val rawErr = readResponseBody(conn.errorStream)
                return CompletionResult(
                    success = false,
                    latencyMs = elapsedSince(startTime),
                    httpCode = httpCode,
                    errorMessage = formatHttpError(httpCode, extractErrorDetail(rawErr)),
                    endpoint = endpoint
                )
            }

            val contentType = conn.contentType?.lowercase().orEmpty()
            if (!contentType.contains("text/event-stream") && contentType.contains("application/json")) {
                val rawResponse = readResponseBody(conn.inputStream)
                val content = extractReplyText(protocol, rawResponse)
                return if (content.isNotEmpty()) {
                    CompletionResult(
                        success = true,
                        text = content,
                        latencyMs = elapsedSince(startTime),
                        httpCode = httpCode,
                        endpoint = endpoint
                    )
                } else {
                    CompletionResult(
                        success = false,
                        latencyMs = elapsedSince(startTime),
                        httpCode = httpCode,
                        errorMessage = diagnoseEmptyReply(protocol, rawResponse),
                        endpoint = endpoint
                    )
                }
            }

            val contentBuilder = StringBuilder()
            var sawThinking = false
            var lastActivityMs = System.currentTimeMillis()

            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (elapsedSince(startTime) > totalCapMs) {
                        return CompletionResult(
                            success = false,
                            latencyMs = elapsedSince(startTime),
                            httpCode = httpCode,
                            errorMessage = "云端流式响应总耗时超过 ${totalCapMs / 1000} 秒上限",
                            endpoint = endpoint
                        )
                    }
                    if (elapsedSince(lastActivityMs) > idleBudgetMs) {
                        return CompletionResult(
                            success = false,
                            latencyMs = elapsedSince(startTime),
                            httpCode = httpCode,
                            errorMessage = "模型停止输出超过 ${idleBudgetMs / 1000} 秒（空闲超时）",
                            endpoint = endpoint
                        )
                    }

                    val trimmed = line.trim()
                    if (trimmed.isEmpty() || trimmed.startsWith(":")) {
                        continue
                    }
                    if (!trimmed.startsWith("data:")) {
                        continue
                    }
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload.isEmpty()) {
                        continue
                    }
                    if (payload == "[DONE]") {
                        break
                    }

                    val root = try {
                        JSONObject(payload)
                    } catch (_: Throwable) {
                        continue
                    }

                    if (root.has("error") && root.opt("error") != JSONObject.NULL) {
                        val detail = extractErrorDetail(payload)
                        if (detail.isNotEmpty()) {
                            return CompletionResult(
                                success = false,
                                latencyMs = elapsedSince(startTime),
                                httpCode = httpCode,
                                errorMessage = "服务端流式返回错误：$detail",
                                endpoint = endpoint
                            )
                        }
                    }

                    when (protocol) {
                        NetworkApiProtocol.OPENAI -> {
                            val choices = root.optJSONArray("choices")
                            val first = if (choices != null && choices.length() > 0) {
                                choices.optJSONObject(0)
                            } else {
                                null
                            }
                            val delta = first?.optJSONObject("delta")
                            if (delta != null) {
                                val reasoning = extractOpenAiDeltaReasoning(delta)
                                if (reasoning.isNotEmpty()) {
                                    sawThinking = true
                                    lastActivityMs = System.currentTimeMillis()
                                }
                                val chunk = extractOpenAiDeltaContent(delta)
                                if (chunk.isNotEmpty()) {
                                    contentBuilder.append(chunk)
                                    lastActivityMs = System.currentTimeMillis()
                                }
                            }
                        }

                        NetworkApiProtocol.ANTHROPIC -> {
                            val eventType = root.optNonNullString("type")
                            if (eventType == "message_stop") {
                                break
                            }
                            if (eventType == "error") {
                                return CompletionResult(
                                    success = false,
                                    latencyMs = elapsedSince(startTime),
                                    httpCode = httpCode,
                                    errorMessage = "服务端流式返回错误：${extractErrorDetail(payload)}",
                                    endpoint = endpoint
                                )
                            }
                            if (eventType == "content_block_delta") {
                                val delta = root.optJSONObject("delta")
                                val deltaType = delta?.optNonNullString("type").orEmpty()
                                when (deltaType) {
                                    "thinking_delta" -> {
                                        if (delta?.optNonNullString("thinking").orEmpty().isNotEmpty()) {
                                            sawThinking = true
                                            lastActivityMs = System.currentTimeMillis()
                                        }
                                    }
                                    "text_delta" -> {
                                        val chunk = delta?.optNonNullString("text").orEmpty()
                                        if (chunk.isNotEmpty()) {
                                            contentBuilder.append(chunk)
                                            lastActivityMs = System.currentTimeMillis()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val stripped = stripThinkingMarkup(contentBuilder.toString())
            if (stripped.strippedThinking) {
                sawThinking = true
            }
            val finalText = stripped.cleanedText
            if (finalText.isNotEmpty()) {
                CompletionResult(
                    success = true,
                    text = finalText,
                    latencyMs = elapsedSince(startTime),
                    httpCode = httpCode,
                    endpoint = endpoint
                )
            } else if (sawThinking) {
                CompletionResult(
                    success = false,
                    latencyMs = elapsedSince(startTime),
                    httpCode = httpCode,
                    errorMessage = "模型仅输出了思考过程，未生成最终正文",
                    endpoint = endpoint
                )
            } else {
                CompletionResult(
                    success = false,
                    latencyMs = elapsedSince(startTime),
                    httpCode = httpCode,
                    errorMessage = "流式响应结束，但未收到有效正文内容",
                    endpoint = endpoint
                )
            }
        } catch (_: SocketTimeoutException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "模型停止输出超过 ${idleBudgetMs / 1000} 秒（空闲超时）",
                endpoint = endpoint
            )
        } catch (_: UnknownHostException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "域名无法解析，请检查接口地址或手机网络连接",
                endpoint = endpoint
            )
        } catch (e: SSLException) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "HTTPS 证书或安全连接校验失败：${sanitizeExceptionMessage(e)}",
                endpoint = endpoint
            )
        } catch (e: Throwable) {
            CompletionResult(
                success = false,
                latencyMs = elapsedSince(startTime),
                errorMessage = "流式请求失败：${sanitizeExceptionMessage(e)}",
                endpoint = endpoint
            )
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun JSONObject.optNonNullString(key: String): String {
        return (opt(key) as? String).orEmpty()
    }

    private fun extractOpenAiDeltaReasoning(delta: JSONObject): String {
        val rc = delta.optNonNullString("reasoning_content")
        if (rc.isNotEmpty()) return rc
        return delta.optNonNullString("reasoning")
    }

    private fun extractOpenAiDeltaContent(delta: JSONObject): String {
        val contentObj = delta.opt("content")
        if (contentObj is String) {
            return contentObj
        }
        if (contentObj is JSONArray) {
            val sb = StringBuilder()
            for (i in 0 until contentObj.length()) {
                val part = contentObj.optJSONObject(i) ?: continue
                val text = part.optNonNullString("text")
                if (text.isNotEmpty()) {
                    sb.append(text)
                }
            }
            return sb.toString()
        }
        return ""
    }

    private fun buildRequestBody(
        protocol: NetworkApiProtocol,
        modelName: String,
        systemPrompt: String?,
        userPrompt: String,
        maxTokens: Int?,
        stream: Boolean = false,
        disableThinking: Boolean = true
    ): JSONObject {
        val cleanSystem = systemPrompt?.trim().orEmpty()
        return when (protocol) {
            NetworkApiProtocol.OPENAI -> {
                val messages = JSONArray()
                if (cleanSystem.isNotEmpty()) {
                    messages.put(
                        JSONObject()
                            .put("role", "system")
                            .put("content", cleanSystem)
                    )
                }
                messages.put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", userPrompt)
                )

                val body = JSONObject()
                    .put("model", modelName)
                    .put("messages", messages)

                if (disableThinking) {
                    body.put("thinking", JSONObject().put("type", "disabled"))
                }

                if (maxTokens != null && maxTokens > 0) {
                    if (isOpenAiReasoningModel(modelName)) {
                        body.put("max_completion_tokens", maxTokens)
                    } else {
                        body.put("max_tokens", maxTokens)
                    }
                }
                if (!isOpenAiReasoningModel(modelName)) {
                    body.put("temperature", 0.2)
                }
                if (stream) {
                    body.put("stream", true)
                }
                body
            }

            NetworkApiProtocol.ANTHROPIC -> {
                val messages = JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", userPrompt)
                )
                val resolvedMaxTokens = if (maxTokens != null && maxTokens > 0) {
                    maxTokens
                } else {
                    ANTHROPIC_DEFAULT_MAX_TOKENS
                }
                val body = JSONObject()
                    .put("model", modelName)
                    .put("messages", messages)
                    .put("max_tokens", resolvedMaxTokens)
                    .put("temperature", 0.2)
                if (disableThinking) {
                    body.put("thinking", JSONObject().put("type", "disabled"))
                }
                if (cleanSystem.isNotEmpty()) {
                    body.put("system", cleanSystem)
                }
                if (stream) {
                    body.put("stream", true)
                }
                body
            }
        }
    }

    private fun isOpenAiReasoningModel(modelName: String): Boolean {
        val lower = modelName.trim().lowercase()
        return lower.startsWith("o1") ||
            lower.startsWith("o3") ||
            lower.startsWith("o4") ||
            lower.startsWith("gpt-5")
    }

    private data class ThinkingStripResult(
        val cleanedText: String,
        val strippedThinking: Boolean
    )

    private val pairedThinkRegex = Regex("(?is)<think>.*?</think>")
    private val unclosedThinkRegex = Regex("(?is)<think>.*$")
    private val orphanCloseThinkRegex = Regex("(?is)^.*</think>")

    private fun stripThinkingMarkup(rawText: String): ThinkingStripResult {
        if (rawText.isEmpty()) return ThinkingStripResult("", false)
        var text = rawText
        var stripped = false
        if (pairedThinkRegex.containsMatchIn(text)) {
            text = pairedThinkRegex.replace(text, "")
            stripped = true
        }
        if (unclosedThinkRegex.containsMatchIn(text)) {
            text = unclosedThinkRegex.replace(text, "")
            stripped = true
        }
        if (orphanCloseThinkRegex.containsMatchIn(text)) {
            text = orphanCloseThinkRegex.replace(text, "")
            stripped = true
        }
        return ThinkingStripResult(text.trim(), stripped)
    }

    private fun extractReplyText(protocol: NetworkApiProtocol, rawResponse: String): String {
        if (rawResponse.isBlank()) return ""
        return try {
            val root = JSONObject(rawResponse)
            val rawText = when (protocol) {
                NetworkApiProtocol.OPENAI -> extractOpenAiText(root)
                NetworkApiProtocol.ANTHROPIC -> extractAnthropicText(root)
            }
            stripThinkingMarkup(rawText).cleanedText
        } catch (_: Throwable) {
            ""
        }
    }

    private fun extractOpenAiText(root: JSONObject): String {
        val choices = root.optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val first = choices.optJSONObject(0) ?: return ""
        val message = first.optJSONObject("message") ?: return ""

        val contentObj = message.opt("content")
        if (contentObj is String) {
            return contentObj.trim()
        }
        if (contentObj is JSONArray) {
            val sb = StringBuilder()
            for (i in 0 until contentObj.length()) {
                val part = contentObj.optJSONObject(i) ?: continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
            return sb.toString().trim()
        }
        return ""
    }

    private fun extractAnthropicText(root: JSONObject): String {
        val contentArr = root.optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val block = contentArr.optJSONObject(i) ?: continue
            if (block.optString("type") == "text") {
                val text = block.optString("text", "")
                if (text.isNotEmpty()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(text)
                }
            }
        }
        return sb.toString().trim()
    }

    private fun diagnoseEmptyReply(protocol: NetworkApiProtocol, rawResponse: String): String {
        if (rawResponse.isBlank()) {
            return "服务端返回 HTTP 200，但响应体为空"
        }
        return try {
            val root = JSONObject(rawResponse)
            when (protocol) {
                NetworkApiProtocol.OPENAI -> {
                    val choices = root.optJSONArray("choices")
                    val first = if (choices != null && choices.length() > 0) {
                        choices.optJSONObject(0)
                    } else {
                        null
                    }
                    val finishReason = first?.optNonNullString("finish_reason")?.trim().orEmpty()
                    val msg = first?.optJSONObject("message")
                    val hasInlineThink = stripThinkingMarkup(extractOpenAiText(root)).strippedThinking
                    val hasReasoning = !msg?.optNonNullString("reasoning_content")?.trim().isNullOrEmpty() ||
                        !msg?.optNonNullString("reasoning")?.trim().isNullOrEmpty() ||
                        hasInlineThink
                    when {
                        hasReasoning && finishReason == "length" ->
                            "模型在思考过程消耗完所有输出额度（finish_reason=length），未生成正文"
                        hasReasoning ->
                            "模型仅返回了思考过程，未包含正文 content"
                        finishReason.isNotEmpty() ->
                            "服务端返回成功，但正文 content 为空（finish_reason=$finishReason）"
                        else ->
                            "服务端返回成功，但未解析出有效正文内容"
                    }
                }
                NetworkApiProtocol.ANTHROPIC -> {
                    val hasInlineThink = stripThinkingMarkup(extractAnthropicText(root)).strippedThinking
                    val stopReason = root.optNonNullString("stop_reason").trim()
                    when {
                        hasInlineThink ->
                            "模型仅返回了思考过程，未包含正文内容"
                        stopReason.isNotEmpty() ->
                            "服务端返回成功，但正文文本为空（stop_reason=$stopReason）"
                        else ->
                            "服务端返回成功，但未解析出有效正文内容"
                    }
                }
            }
        } catch (_: Throwable) {
            "服务端返回成功，但响应不是标准 JSON 格式：${truncateMessage(rawResponse)}"
        }
    }

    private fun extractErrorDetail(rawResponse: String): String {
        if (rawResponse.isBlank()) return ""
        return try {
            val root = JSONObject(rawResponse)
            val errObj = root.optJSONObject("error")
            val msg = when {
                errObj != null -> {
                    val m = errObj.optString("message", "").trim()
                    val t = errObj.optString("type", "").trim()
                    if (m.isNotEmpty()) m else t
                }
                root.has("message") -> root.optString("message", "").trim()
                root.has("error") -> root.optString("error", "").trim()
                else -> ""
            }
            truncateMessage(msg)
        } catch (_: Throwable) {
            truncateMessage(rawResponse.trim())
        }
    }

    private fun formatHttpError(httpCode: Int, detail: String): String {
        val summary = when (httpCode) {
            400 -> "请求参数不被服务端接受（HTTP 400）"
            401 -> "API Key 无效或未通过认证（HTTP 401）"
            403 -> "当前 API Key 无权限访问该接口或模型（HTTP 403）"
            404 -> "接口路径或模型不存在（HTTP 404），请检查接口地址与模型名"
            429 -> "请求过于频繁或账户额度不足（HTTP 429）"
            in 500..599 -> "模型服务端内部异常（HTTP $httpCode）"
            else -> "服务端返回异常状态（HTTP $httpCode）"
        }
        return if (detail.isNotEmpty()) "$summary\n详情：$detail" else summary
    }

    private fun readResponseBody(stream: InputStream?): String {
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            reader.readText()
        }
    }

    private fun truncateMessage(msg: String): String {
        val clean = msg.replace('\r', ' ').replace('\n', ' ').trim()
        return if (clean.length > MAX_ERROR_PREVIEW_CHARS) {
            clean.substring(0, MAX_ERROR_PREVIEW_CHARS) + "…"
        } else {
            clean
        }
    }

    private fun sanitizeExceptionMessage(e: Throwable): String {
        val raw = e.message?.trim().orEmpty()
        return if (raw.isEmpty()) e.javaClass.simpleName else truncateMessage(raw)
    }

    private fun elapsedSince(startMs: Long): Long {
        return (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
    }

    data class SavedConfigResolution(
        val valid: Boolean,
        val protocol: NetworkApiProtocol,
        val baseUrl: String = "",
        val apiKey: String = "",
        val modelName: String = "",
        val errorCode: String = "",
        val errorMessage: String = "",
        val disableThinking: Boolean = true
    )

    fun resolveSavedNetworkConfig(ctx: Context): SavedConfigResolution {
        val protocol = UnlockAiPrefs.getNetworkProtocol(ctx)
        val baseUrl = UnlockAiPrefs.getNetworkBaseUrl(ctx, protocol)
        val apiKey = UnlockAiPrefs.getNetworkApiKey(ctx, protocol)
        val modelName = UnlockAiPrefs.getNetworkModelName(ctx, protocol)
        val disableThinking = UnlockAiPrefs.isNetworkDisableThinking(ctx)
        val urlError = validateHttpsUrl(baseUrl)
        if (urlError != null) {
            return SavedConfigResolution(false, protocol, baseUrl, apiKey, modelName, urlError, urlError, disableThinking)
        }
        if (apiKey.isEmpty() || modelName.isEmpty()) {
            val msg = if (apiKey.isEmpty()) "API Key 尚未填写" else "模型名称不能为空"
            return SavedConfigResolution(false, protocol, baseUrl, apiKey, modelName, "network_model_not_configured", msg, disableThinking)
        }
        return SavedConfigResolution(true, protocol, baseUrl, apiKey, modelName, disableThinking = disableThinking)
    }

    data class HealthInInsightResult(
        val success: Boolean,
        val title: String = "",
        val body: String = "",
        val rawFormattedText: String = "",
        val latencyMs: Long = 0L,
        val errorMessage: String = ""
    )

    private val codeFenceRegex = Regex("(?is)^```[a-zA-Z0-9_-]*\\s*(.*?)\\s*```$")
    private val titleTagRegex = Regex("(?is)<title>(.*?)</title>")

    fun generateHealthInInsight(
        ctx: Context,
        healthContext: String,
        timeoutMs: Int = UnlockAiPrefs.getHealthInCloudTimeoutSec(ctx) * 1000,
        promptTemplateOverride: String? = null
    ): HealthInInsightResult {
        val cleanContext = healthContext.trim()
        if (cleanContext.isEmpty()) {
            return HealthInInsightResult(success = false, errorMessage = "empty_health_context")
        }
        val config = resolveSavedNetworkConfig(ctx)
        if (!config.valid) {
            return HealthInInsightResult(success = false, errorMessage = config.errorMessage)
        }

        val template = promptTemplateOverride?.takeIf { it.isNotBlank() }
            ?: UnlockAiPrefs.getHealthInCloudPromptTemplate(ctx)
        val fullPrompt = UnlockAiPrefs.formatHealthInPrompt(ctx, template, cleanContext)

        val result = requestChatCompletionStream(
            protocol = config.protocol,
            baseUrl = config.baseUrl,
            apiKey = config.apiKey,
            modelName = config.modelName,
            systemPrompt = null,
            userPrompt = fullPrompt,
            maxTokens = null,
            idleTimeoutMs = timeoutMs,
            disableThinking = config.disableThinking
        )
        if (!result.success) {
            return HealthInInsightResult(
                success = false,
                latencyMs = result.latencyMs,
                errorMessage = result.errorMessage
            )
        }

        val (title, body) = parseHealthInTitleAndBody(result.text)
        if (title.isEmpty() && body.isEmpty()) {
            return HealthInInsightResult(
                success = false,
                latencyMs = result.latencyMs,
                errorMessage = "empty_healthin_insight"
            )
        }
        val resolvedTitle = title.ifEmpty { "健康洞察" }
        val resolvedBody = body.ifEmpty { resolvedTitle }
        return HealthInInsightResult(
            success = true,
            title = resolvedTitle,
            body = resolvedBody,
            rawFormattedText = "<title>$resolvedTitle</title>\n$resolvedBody",
            latencyMs = result.latencyMs
        )
    }

    internal fun parseHealthInTitleAndBody(raw: String): Pair<String, String> {
        var text = raw.trim()
        val fenceMatch = codeFenceRegex.matchEntire(text)
        if (fenceMatch != null) {
            text = fenceMatch.groupValues[1].trim()
        }
        if (text.isEmpty()) return "" to ""

        val titleMatch = titleTagRegex.find(text)
        if (titleMatch != null) {
            val extractedTitle = cleanTitleFragment(titleMatch.groupValues[1])
            val remainingBody = (text.substring(0, titleMatch.range.first) +
                text.substring(titleMatch.range.last + 1)).trim()
            return extractedTitle to remainingBody
        }

        val closeTagIdx = text.indexOf("</title>", ignoreCase = true)
        if (closeTagIdx >= 0) {
            val rawTitle = text.substring(0, closeTagIdx).replace(Regex("(?i)<title>"), "")
            val remainingBody = text.substring(closeTagIdx + "</title>".length).trim()
            return cleanTitleFragment(rawTitle) to remainingBody
        }

        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size >= 2 && lines[0].length <= 28) {
            val firstLineTitle = cleanTitleFragment(lines[0])
            val restBody = lines.drop(1).joinToString("\n").trim()
            if (firstLineTitle.isNotEmpty() && restBody.isNotEmpty()) {
                return firstLineTitle to restBody
            }
        }
        return "健康洞察" to text
    }

    private fun cleanTitleFragment(raw: String): String {
        return raw.replace('\r', ' ')
            .replace('\n', ' ')
            .replace(Regex("[*#`]+"), "")
            .replace(Regex("^(标题|Title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(40)
    }
}
