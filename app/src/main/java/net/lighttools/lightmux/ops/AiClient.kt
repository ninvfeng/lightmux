package net.lighttools.lightmux.ops

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import net.lighttools.lightmux.data.Secrets
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * AI 接口配置：任何 OpenAI 兼容的 `/chat/completions`（DeepSeek、通义、Kimi、企业内网部署的 vLLM / Ollama…）。
 *
 * 不内置任何厂商、不预置 Key：私有化现场多半只允许走客户自己的模型。
 * API Key 经 Keystore 加密落盘，和主机密码同一套（[Secrets]）。
 */
data class AiConfig(val baseUrl: String = "", val model: String = "", val apiKey: String = "") {
    val ready get() = baseUrl.isNotBlank() && model.isNotBlank()
}

private val Context.aiDataStore: DataStore<Preferences> by preferencesDataStore(name = "ops_ai")

class AiConfigStore(context: Context) {

    private val store = context.applicationContext.aiDataStore

    val config: Flow<AiConfig> = store.data.map { p ->
        AiConfig(
            baseUrl = p[KEY_URL].orEmpty(),
            model = p[KEY_MODEL].orEmpty(),
            apiKey = p[KEY_KEY]?.let { Secrets.decryptOrNull(it) }.orEmpty(),
        )
    }

    suspend fun snapshot(): AiConfig = config.first()

    suspend fun save(cfg: AiConfig) {
        store.edit { p ->
            p[KEY_URL] = cfg.baseUrl.trim()
            p[KEY_MODEL] = cfg.model.trim()
            if (cfg.apiKey.isBlank()) p.remove(KEY_KEY) else p[KEY_KEY] = Secrets.encrypt(cfg.apiKey.trim())
        }
    }

    private companion object {
        val KEY_URL = stringPreferencesKey("base_url")
        val KEY_MODEL = stringPreferencesKey("model")
        val KEY_KEY = stringPreferencesKey("api_key")
    }
}

/**
 * 极简的 chat completions 客户端。用 `HttpURLConnection` 而不是 OkHttp：
 * 一次 POST 一个 JSON，为它往 APK 里塞几百 KB 不值（包体是卖点）。
 *
 * 明文 HTTP 只放行 127.0.0.1：内网模型服务可以先用本 App 的端口转发映射到本机再填进来，
 * 这样既不放开全局明文，流量也走 SSH 隧道。
 */
object AiClient {

    class AiException(message: String) : IOException(message)

    suspend fun chat(cfg: AiConfig, system: String, user: String): String = withContext(Dispatchers.IO) {
        val url = URL(endpoint(cfg.baseUrl))
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            // 推理模型想得久，两分钟是给它的余量；再长用户也不会盯着等
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (cfg.apiKey.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
            val body = Json.stringify(
                mapOf(
                    "model" to cfg.model,
                    "temperature" to 0.2,
                    "messages" to listOf(
                        mapOf("role" to "system", "content" to system),
                        mapOf("role" to "user", "content" to user),
                    ),
                )
            )
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) throw AiException("HTTP $code：${text.take(300)}")
            extractContent(text) ?: throw AiException("返回里没有 choices[0].message.content：${text.take(300)}")
        } finally {
            conn.disconnect()
        }
    }

    /** 用户可能填 `https://api.x.com`、`.../v1` 或完整的 `.../chat/completions`，都认。 */
    fun endpoint(base: String): String {
        val b = base.trim().trimEnd('/')
        return when {
            b.endsWith("/chat/completions") -> b
            Regex("""/v\d+$""").containsMatchIn(b) -> "$b/chat/completions"
            else -> "$b/v1/chat/completions"
        }
    }

    fun extractContent(responseJson: String): String? {
        val obj = runCatching { Json.parseObject(responseJson) }.getOrNull() ?: return null
        val choice = obj.list("choices")?.firstOrNull() as? Map<*, *> ?: return null
        val message = choice["message"] as? Map<*, *> ?: return null
        return message["content"] as? String
    }
}
