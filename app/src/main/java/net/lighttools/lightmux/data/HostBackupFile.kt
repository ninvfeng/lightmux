package net.lighttools.lightmux.data

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class BackupParseException(val error: BackupParseError) : Exception(error.name)

/**
 * 主机导入/导出文件的 JSON 编解码与 SAF 读写。
 *
 * 这里只做薄薄的一层 `org.json` 字段搬运与流读写，合并、重映射与校验逻辑全部留在
 * 纯 Kotlin 的 [HostBackup] 里（原因同 [HostStore] / [StoreCodec]）。
 */
object HostBackupFile {

    private const val TAG = "HostBackupFile"
    const val DEFAULT_FILE_NAME = "lightmux-hosts.json"

    /** 几十上百台主机加私钥也就几十 KB，设 4MB 上限防止误选大文件撑爆内存。 */
    private const val MAX_BYTES = 4 * 1024 * 1024

    suspend fun write(
        resolver: ContentResolver,
        uri: Uri,
        bundle: HostBackupBundle,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = encodeJson(bundle).toByteArray(Charsets.UTF_8)
            val stream = resolver.openOutputStream(uri, "wt")
                ?: resolver.openOutputStream(uri)
                ?: error("Cannot open output stream")
            stream.use { it.write(payload) }
        }.onFailure { Log.w(TAG, "export failed", it) }
    }

    suspend fun read(
        resolver: ContentResolver,
        uri: Uri,
    ): Result<HostBackupBundle> = withContext(Dispatchers.IO) {
        val bytes = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(MAX_BYTES + 1)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read > MAX_BYTES) null else buffer.copyOf(read)
            }
        }.onFailure { Log.w(TAG, "cannot read backup file", it) }.getOrNull()
            ?: return@withContext Result.failure(BackupParseException(BackupParseError.Unreadable))

        if (bytes.isEmpty()) {
            return@withContext Result.failure(BackupParseException(BackupParseError.InvalidFormat))
        }
        decodeJson(String(bytes, Charsets.UTF_8))
    }

    internal fun encodeJson(bundle: HostBackupBundle): String {
        val keysArray = JSONArray()
        bundle.keys.forEach { key ->
            keysArray.put(
                JSONObject().apply {
                    put("id", key.id)
                    put("name", key.name)
                    put("pem", key.pem)
                    putOpt("passphrase", key.passphrase)
                }
            )
        }
        val hostsArray = JSONArray()
        bundle.hosts.forEach { host ->
            hostsArray.put(
                JSONObject().apply {
                    put("id", host.id)
                    put("name", host.name)
                    put("hostname", host.hostname)
                    put("port", host.port)
                    put("username", host.username)
                    putOpt("loginCommand", host.loginCommand)
                    putOpt("proxyJumpId", host.proxyJumpId)
                    put(
                        "auth",
                        JSONObject().apply {
                            put("type", host.auth.type)
                            putOpt("keyId", host.auth.keyId)
                            putOpt("password", host.auth.password)
                            putOpt("pem", host.auth.pem)
                            putOpt("passphrase", host.auth.passphrase)
                        }
                    )
                }
            )
        }
        return JSONObject().apply {
            put("format", HostBackup.FORMAT)
            put("v", bundle.version)
            put("includeCredentials", bundle.includeCredentials)
            put("keys", keysArray)
            put("hosts", hostsArray)
        }.toString(2)
    }

    internal fun decodeJson(raw: String): Result<HostBackupBundle> {
        val root = runCatching { JSONObject(raw) }.getOrNull()
            ?: return Result.failure(BackupParseException(BackupParseError.InvalidFormat))

        if (root.optString("format") != HostBackup.FORMAT) {
            return Result.failure(BackupParseException(BackupParseError.InvalidFormat))
        }
        val version = root.optInt("v", 0)
        if (version <= 0) {
            return Result.failure(BackupParseException(BackupParseError.InvalidFormat))
        }
        if (version > HostBackup.CURRENT_VERSION) {
            return Result.failure(BackupParseException(BackupParseError.UnsupportedVersion))
        }

        val hostsArray = root.optJSONArray("hosts")
            ?: return Result.failure(BackupParseException(BackupParseError.InvalidFormat))

        val keys = mutableListOf<ExportKey>()
        root.optJSONArray("keys")?.let { array ->
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val pem = obj.optString("pem")
                if (id.isEmpty() || pem.isBlank()) continue
                keys += ExportKey(
                    id = id,
                    name = obj.optString("name"),
                    pem = pem,
                    passphrase = obj.optStringOrNull("passphrase"),
                )
            }
        }

        val hosts = mutableListOf<ExportHost>()
        for (i in 0 until hostsArray.length()) {
            val obj = hostsArray.optJSONObject(i) ?: continue
            val hostname = obj.optString("hostname").trim()
            val username = obj.optString("username").trim()
            val port = obj.optInt("port", 22)
            if (hostname.isEmpty() || username.isEmpty() || port !in 1..65535) continue
            val authObj = obj.optJSONObject("auth")
            val auth = ExportAuth(
                type = authObj?.optString("type").orEmpty().ifBlank { StoreCodec.TYPE_PASSWORD },
                keyId = authObj?.optStringOrNull("keyId"),
                password = authObj?.optStringOrNull("password"),
                pem = authObj?.optStringOrNull("pem"),
                passphrase = authObj?.optStringOrNull("passphrase"),
            )
            hosts += ExportHost(
                id = obj.optString("id").trim(),
                name = obj.optString("name").trim().ifBlank { hostname },
                hostname = hostname,
                port = port,
                username = username,
                auth = auth,
                loginCommand = obj.optStringOrNull("loginCommand"),
                proxyJumpId = obj.optStringOrNull("proxyJumpId"),
            )
        }

        if (hosts.isEmpty()) {
            return Result.failure(BackupParseException(BackupParseError.Empty))
        }

        val includeCredentials = root.optBoolean(
            "includeCredentials",
            keys.isNotEmpty() || hosts.any {
                it.auth.password != null || it.auth.pem != null || it.auth.keyId != null
            },
        )
        return Result.success(
            HostBackupBundle(
                version = version,
                includeCredentials = includeCredentials,
                hosts = hosts,
                keys = keys,
            )
        )
    }

    private fun JSONObject.optStringOrNull(name: String): String? =
        if (isNull(name)) null else optString(name).ifEmpty { null }
}
