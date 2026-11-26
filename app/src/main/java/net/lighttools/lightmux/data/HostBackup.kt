package net.lighttools.lightmux.data

import java.util.UUID

/** 导出文件里的认证字段（明文，不含设备 Keystore 密文）。 */
data class ExportAuth(
    val type: String,
    val keyId: String? = null,
    val password: String? = null,
    val pem: String? = null,
    val passphrase: String? = null,
)

/** 导出文件里的一台主机。 */
data class ExportHost(
    val id: String,
    val name: String,
    val hostname: String,
    val port: Int = 22,
    val username: String,
    val auth: ExportAuth,
    val loginCommand: String? = null,
    val proxyJumpId: String? = null,
)

/** 导出文件里的一把密钥库私钥（明文，导入另一台设备时再用新设备的 Keystore 加密落盘）。 */
data class ExportKey(
    val id: String,
    val name: String,
    val pem: String,
    val passphrase: String? = null,
)

/** 一份完整的导出包。 */
data class HostBackupBundle(
    val version: Int = HostBackup.CURRENT_VERSION,
    val includeCredentials: Boolean,
    val hosts: List<ExportHost>,
    val keys: List<ExportKey>,
)

/** 解析导出文件失败的原因。 */
enum class BackupParseError {
    Unreadable,
    InvalidFormat,
    UnsupportedVersion,
    Empty,
}

/** 导入前的计算结果：该写入哪些密钥和主机，以及统计数。 */
data class ImportPlan(
    val keysToUpsert: List<SshKey>,
    val hostsToUpsert: List<Host>,
    val importedCount: Int,
    val overwrittenCount: Int,
    val skippedCount: Int,
    val keysAddedCount: Int,
)

/**
 * 主机列表导入/导出的**纯逻辑**（无 Android 与 `org.json` 依赖，可完整单测）。
 *
 * 导出时把选中的主机（以及可选的凭据与被引用的密钥库私钥）组装成跨设备可移植的 [HostBackupBundle]；
 * 导入时处理密钥去重、ID 冲突重映射与主机覆盖/跳过策略，保证另一台手机导入后无需手工补配即可直连。
 */
object HostBackup {

    const val FORMAT = "lightmux-hosts"
    const val CURRENT_VERSION = 1

    /**
     * 按 [selectedIds] 组装导出包，保留原主机列表顺序。
     *
     * @param includeCredentials true 时携带密码、内联私钥及被引用密钥库私钥；
     *                           false 时剥离所有敏感凭据，只保留连接元数据与认证类型。
     */
    fun buildExport(
        hosts: List<Host>,
        selectedIds: Set<String>,
        allKeys: List<SshKey>,
        includeCredentials: Boolean,
    ): HostBackupBundle {
        val chosen = hosts.filter { it.id in selectedIds }
        val keysById = allKeys.associateBy { it.id }
        val bundledKeys = LinkedHashMap<String, ExportKey>()

        val exportHosts = chosen.map { host ->
            val auth = encodeAuth(host.auth, keysById, bundledKeys, includeCredentials)
            ExportHost(
                id = host.id,
                name = host.name,
                hostname = host.hostname,
                port = host.port,
                username = host.username,
                auth = auth,
                loginCommand = host.loginCommand,
                proxyJumpId = host.proxyJumpId,
            )
        }

        return HostBackupBundle(
            version = CURRENT_VERSION,
            includeCredentials = includeCredentials,
            hosts = exportHosts,
            keys = bundledKeys.values.toList(),
        )
    }

    /**
     * 找出已选主机中依赖了「未选中跳板机」的条目（hostId → 跳板机）。
     * 用于在导出界面提醒用户，避免导出后跳板链在目标设备上悬空。
     */
    fun missingJumpHosts(selectedIds: Set<String>, allHosts: List<Host>): Map<String, Host> {
        val byId = allHosts.associateBy { it.id }
        val result = LinkedHashMap<String, Host>()
        for (host in allHosts) {
            if (host.id !in selectedIds) continue
            val jumpId = host.proxyJumpId ?: continue
            if (jumpId in selectedIds) continue
            val jump = byId[jumpId] ?: continue
            result[host.id] = jump
        }
        return result
    }

    /** 导入包里哪些主机 ID 在当前设备上已经存在。 */
    fun conflictingHostIds(bundle: HostBackupBundle, existingHosts: List<Host>): Set<String> {
        val existingIds = existingHosts.mapTo(HashSet()) { it.id }
        return bundle.hosts.mapNotNullTo(HashSet()) { host ->
            host.id.takeIf { it.isNotBlank() && it in existingIds }
        }
    }

    /**
     * 计算导入计划。
     *
     * 密钥合并策略：
     * 1. 目标设备已有内容完全相同（PEM + 口令一致且未损坏）的密钥 → 直接复用旧密钥 ID，避免重复副本；
     * 2. 导入密钥的 ID 在目标设备不存在 → 保留原 ID；
     * 3. 导入密钥的 ID 与目标设备另一把不同内容的密钥冲突 → 分配新 UUID 并重映射主机的 `keyId`，绝不覆盖旧密钥。
     *
     * 只写入被至少一台待导入主机实际引用的新密钥，防止跳过全部主机后残留无主密钥。
     */
    fun planImport(
        bundle: HostBackupBundle,
        existingHosts: List<Host>,
        existingKeys: List<SshKey>,
        overwriteExisting: Boolean,
        newId: () -> String = { UUID.randomUUID().toString() },
    ): ImportPlan {
        val existingHostIds = existingHosts.mapTo(HashSet()) { it.id }
        val existingKeyById = existingKeys.associateBy { it.id }

        // 先为导入包里的有效密钥确定目标 ID 与候选对象
        val keyIdMap = HashMap<String, String>()
        val candidateNewKeys = LinkedHashMap<String, SshKey>()

        for (rawKey in bundle.keys) {
            if (rawKey.id.isBlank() || rawKey.pem.isBlank()) continue
            val sameContent = existingKeys.firstOrNull {
                !it.broken && it.pem == rawKey.pem && it.passphrase == rawKey.passphrase
            }
            if (sameContent != null) {
                keyIdMap[rawKey.id] = sameContent.id
                continue
            }
            val targetId = if (rawKey.id in existingKeyById || rawKey.id in candidateNewKeys) {
                newId()
            } else {
                rawKey.id
            }
            keyIdMap[rawKey.id] = targetId
            candidateNewKeys[targetId] = SshKey(
                id = targetId,
                name = rawKey.name.trim().ifBlank { "Imported Key" },
                pem = rawKey.pem,
                passphrase = rawKey.passphrase?.takeIf { it.isNotEmpty() },
            )
        }

        val hostsToUpsert = ArrayList<Host>()
        val usedNewKeyIds = HashSet<String>()
        var importedCount = 0
        var overwrittenCount = 0
        var skippedCount = 0

        for (rawHost in bundle.hosts) {
            val hostname = rawHost.hostname.trim()
            val username = rawHost.username.trim()
            if (hostname.isBlank() || username.isBlank() || rawHost.port !in 1..65535) continue

            val hostId = rawHost.id.trim().ifBlank { newId() }
            val exists = hostId in existingHostIds
            if (exists && !overwriteExisting) {
                skippedCount++
                continue
            }

            val auth = decodeAuth(
                raw = rawHost.auth,
                keyIdMap = keyIdMap,
                existingKeyById = existingKeyById,
                candidateNewKeys = candidateNewKeys,
                usedNewKeyIds = usedNewKeyIds,
            )

            hostsToUpsert += Host(
                id = hostId,
                name = rawHost.name.trim().ifBlank { hostname },
                hostname = hostname,
                port = rawHost.port,
                username = username,
                auth = auth,
                loginCommand = rawHost.loginCommand?.trim()?.ifBlank { null },
                proxyJumpId = rawHost.proxyJumpId?.trim()?.ifBlank { null },
            )
            if (exists) overwrittenCount++ else importedCount++
        }

        val keysToUpsert = candidateNewKeys.values.filter { it.id in usedNewKeyIds }
        return ImportPlan(
            keysToUpsert = keysToUpsert,
            hostsToUpsert = hostsToUpsert,
            importedCount = importedCount,
            overwrittenCount = overwrittenCount,
            skippedCount = skippedCount,
            keysAddedCount = keysToUpsert.size,
        )
    }

    private fun encodeAuth(
        auth: AuthMethod,
        keysById: Map<String, SshKey>,
        bundledKeys: MutableMap<String, ExportKey>,
        includeCredentials: Boolean,
    ): ExportAuth = when (auth) {
        is AuthMethod.Password -> ExportAuth(
            type = StoreCodec.TYPE_PASSWORD,
            password = if (includeCredentials && !auth.credentialLost && auth.password.isNotEmpty()) {
                auth.password
            } else {
                null
            },
        )

        is AuthMethod.PrivateKey -> {
            if (!includeCredentials) {
                ExportAuth(type = StoreCodec.TYPE_KEY)
            } else if (auth.keyId != null) {
                val key = keysById[auth.keyId]
                if (key != null && !key.broken) {
                    bundledKeys.putIfAbsent(
                        key.id,
                        ExportKey(
                            id = key.id,
                            name = key.name,
                            pem = key.pem,
                            passphrase = key.passphrase,
                        ),
                    )
                    ExportAuth(type = StoreCodec.TYPE_KEY, keyId = key.id)
                } else {
                    // 密钥库里已经没这把钥匙或密文坏了，别把断掉的引用带到新手机上
                    ExportAuth(type = StoreCodec.TYPE_KEY)
                }
            } else if (!auth.credentialLost && auth.pem.isNotEmpty()) {
                ExportAuth(
                    type = StoreCodec.TYPE_KEY,
                    pem = auth.pem,
                    passphrase = auth.passphrase,
                )
            } else {
                ExportAuth(type = StoreCodec.TYPE_KEY)
            }
        }

        AuthMethod.Agent -> ExportAuth(type = StoreCodec.TYPE_AGENT)
        AuthMethod.None -> ExportAuth(type = StoreCodec.TYPE_NONE)
    }

    private fun decodeAuth(
        raw: ExportAuth,
        keyIdMap: Map<String, String>,
        existingKeyById: Map<String, SshKey>,
        candidateNewKeys: Map<String, SshKey>,
        usedNewKeyIds: MutableSet<String>,
    ): AuthMethod = when (raw.type) {
        StoreCodec.TYPE_KEY -> {
            val mappedKeyId = raw.keyId?.let { origId ->
                keyIdMap[origId] ?: origId.takeIf { it in existingKeyById }
            }
            if (mappedKeyId != null) {
                val key = candidateNewKeys[mappedKeyId] ?: existingKeyById[mappedKeyId]
                if (mappedKeyId in candidateNewKeys) usedNewKeyIds += mappedKeyId
                AuthMethod.PrivateKey(
                    pem = key?.pem.orEmpty(),
                    passphrase = key?.passphrase,
                    keyId = mappedKeyId,
                )
            } else {
                AuthMethod.PrivateKey(
                    pem = raw.pem.orEmpty(),
                    passphrase = raw.passphrase?.takeIf { it.isNotEmpty() },
                    keyId = null,
                )
            }
        }

        StoreCodec.TYPE_AGENT -> AuthMethod.Agent
        StoreCodec.TYPE_NONE -> AuthMethod.None
        else -> AuthMethod.Password(password = raw.password.orEmpty())
    }
}
