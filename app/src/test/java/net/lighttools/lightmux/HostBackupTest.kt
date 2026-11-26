package net.lighttools.lightmux

import net.lighttools.lightmux.data.AuthMethod
import net.lighttools.lightmux.data.ExportAuth
import net.lighttools.lightmux.data.ExportHost
import net.lighttools.lightmux.data.ExportKey
import net.lighttools.lightmux.data.Host
import net.lighttools.lightmux.data.HostBackup
import net.lighttools.lightmux.data.HostBackupBundle
import net.lighttools.lightmux.data.HostRoute
import net.lighttools.lightmux.data.SshKey
import net.lighttools.lightmux.data.StoreCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主机配置导入/导出的纯逻辑测试。
 */
class HostBackupTest {

    private val keyA = SshKey(
        id = "k1",
        name = "prod-ed25519",
        pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nAAA\n-----END OPENSSH PRIVATE KEY-----",
        passphrase = "secret",
    )

    private val keyUnused = SshKey(
        id = "k2",
        name = "unused",
        pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nBBB\n-----END OPENSSH PRIVATE KEY-----",
    )

    private val jumpHost = Host(
        id = "h-jump",
        name = "bastion",
        hostname = "bastion.example.com",
        port = 22,
        username = "ops",
        auth = AuthMethod.PrivateKey(pem = keyA.pem, passphrase = keyA.passphrase, keyId = keyA.id),
    )

    private val appHost = Host(
        id = "h-app",
        name = "app-1",
        hostname = "10.0.0.10",
        port = 2222,
        username = "ubuntu",
        auth = AuthMethod.Password("hunter2"),
        loginCommand = "tmux ls",
        proxyJumpId = jumpHost.id,
    )

    private val inlineKeyHost = Host(
        id = "h-inline",
        name = "dev",
        hostname = "192.168.1.20",
        port = 22,
        username = "root",
        auth = AuthMethod.PrivateKey(
            pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nCCC\n-----END OPENSSH PRIVATE KEY-----",
            passphrase = "p1",
            keyId = null,
        ),
    )

    private val noneHost = Host(
        id = "h-none",
        name = "gateway",
        hostname = "gw.example.com",
        port = 22,
        username = "token-user",
        auth = AuthMethod.None,
    )

    @Test
    fun `含凭据导出全部主机后导入新设备可直接连接`() {
        val allHosts = listOf(jumpHost, appHost, inlineKeyHost, noneHost)
        val bundle = HostBackup.buildExport(
            hosts = allHosts,
            selectedIds = allHosts.mapTo(HashSet()) { it.id },
            allKeys = listOf(keyA, keyUnused),
            includeCredentials = true,
        )

        assertTrue(bundle.includeCredentials)
        assertEquals(4, bundle.hosts.size)
        // 只打包被引用的钥匙，未被引用的 keyUnused 不应带出
        assertEquals(listOf(keyA.id), bundle.keys.map { it.id })

        // 导入到一台全新的手机
        val plan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = emptyList(),
            existingKeys = emptyList(),
            overwriteExisting = false,
        )

        assertEquals(4, plan.importedCount)
        assertEquals(0, plan.overwrittenCount)
        assertEquals(0, plan.skippedCount)
        assertEquals(1, plan.keysAddedCount)
        assertEquals(listOf(keyA), plan.keysToUpsert)

        val importedById = plan.hostsToUpsert.associateBy { it.id }
        assertEquals(jumpHost, importedById[jumpHost.id])
        assertEquals(appHost, importedById[appHost.id])
        assertEquals(inlineKeyHost, importedById[inlineKeyHost.id])
        assertEquals(noneHost, importedById[noneHost.id])

        // 跳板链在新设备上完整可解析
        val route = HostRoute.resolve(importedById.getValue(appHost.id), plan.hostsToUpsert)
        assertEquals(HostRoute.Route.Via(listOf(jumpHost)), route)
    }

    @Test
    fun `只导出选中的部分主机且保持原顺序`() {
        val allHosts = listOf(jumpHost, appHost, inlineKeyHost, noneHost)
        val bundle = HostBackup.buildExport(
            hosts = allHosts,
            selectedIds = setOf(noneHost.id, appHost.id),
            allKeys = listOf(keyA),
            includeCredentials = true,
        )

        assertEquals(listOf(appHost.id, noneHost.id), bundle.hosts.map { it.id })
        assertTrue(bundle.keys.isEmpty())
    }

    @Test
    fun `不含凭据导出会剥离密码、内联私钥和密钥库引用`() {
        val allHosts = listOf(jumpHost, appHost, inlineKeyHost, noneHost)
        val bundle = HostBackup.buildExport(
            hosts = allHosts,
            selectedIds = allHosts.mapTo(HashSet()) { it.id },
            allKeys = listOf(keyA),
            includeCredentials = false,
        )

        assertFalse(bundle.includeCredentials)
        assertTrue(bundle.keys.isEmpty())

        val byId = bundle.hosts.associateBy { it.id }
        assertEquals(ExportAuth(type = StoreCodec.TYPE_KEY), byId.getValue(jumpHost.id).auth)
        assertEquals(ExportAuth(type = StoreCodec.TYPE_PASSWORD), byId.getValue(appHost.id).auth)
        assertEquals(ExportAuth(type = StoreCodec.TYPE_KEY), byId.getValue(inlineKeyHost.id).auth)
        assertEquals(ExportAuth(type = StoreCodec.TYPE_NONE), byId.getValue(noneHost.id).auth)

        val plan = HostBackup.planImport(bundle, emptyList(), emptyList(), overwriteExisting = false)
        val importedById = plan.hostsToUpsert.associateBy { it.id }
        assertEquals(AuthMethod.PrivateKey("", null, keyId = null), importedById.getValue(jumpHost.id).auth)
        assertEquals(AuthMethod.Password(""), importedById.getValue(appHost.id).auth)
        assertEquals(AuthMethod.None, importedById.getValue(noneHost.id).auth)
    }

    @Test
    fun `检测已选主机依赖了未选中的跳板机`() {
        val missing = HostBackup.missingJumpHosts(
            selectedIds = setOf(appHost.id),
            allHosts = listOf(jumpHost, appHost),
        )
        assertEquals(mapOf(appHost.id to jumpHost), missing)

        val complete = HostBackup.missingJumpHosts(
            selectedIds = setOf(appHost.id, jumpHost.id),
            allHosts = listOf(jumpHost, appHost),
        )
        assertTrue(complete.isEmpty())
    }

    @Test
    fun `目标设备已有相同内容私钥时复用旧密钥不产生重复`() {
        val bundle = HostBackup.buildExport(
            hosts = listOf(jumpHost),
            selectedIds = setOf(jumpHost.id),
            allKeys = listOf(keyA),
            includeCredentials = true,
        )
        val existingKey = keyA.copy(id = "local-k99", name = "already-here")

        val plan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = emptyList(),
            existingKeys = listOf(existingKey),
            overwriteExisting = false,
        )

        assertEquals(0, plan.keysAddedCount)
        assertTrue(plan.keysToUpsert.isEmpty())
        val auth = plan.hostsToUpsert.single().auth as AuthMethod.PrivateKey
        assertEquals("local-k99", auth.keyId)
        assertEquals(existingKey.pem, auth.pem)
    }

    @Test
    fun `导入密钥与目标设备同ID不同内容时重映射ID绝不覆盖旧密钥`() {
        val bundle = HostBackup.buildExport(
            hosts = listOf(jumpHost),
            selectedIds = setOf(jumpHost.id),
            allKeys = listOf(keyA),
            includeCredentials = true,
        )
        val collidingKey = SshKey(
            id = keyA.id,
            name = "other-key",
            pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nDIFFERENT\n-----END OPENSSH PRIVATE KEY-----",
        )

        val plan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = emptyList(),
            existingKeys = listOf(collidingKey),
            overwriteExisting = false,
            newId = { "remapped-key-1" },
        )

        assertEquals(1, plan.keysAddedCount)
        assertEquals("remapped-key-1", plan.keysToUpsert.single().id)
        assertEquals(keyA.pem, plan.keysToUpsert.single().pem)

        val auth = plan.hostsToUpsert.single().auth as AuthMethod.PrivateKey
        assertEquals("remapped-key-1", auth.keyId)
    }

    @Test
    fun `主机ID冲突时支持跳过与覆盖两种策略，且跳过全部主机时不留无主密钥`() {
        val bundle = HostBackup.buildExport(
            hosts = listOf(jumpHost, appHost),
            selectedIds = setOf(jumpHost.id, appHost.id),
            allKeys = listOf(keyA),
            includeCredentials = true,
        )

        assertEquals(setOf(jumpHost.id), HostBackup.conflictingHostIds(bundle, listOf(jumpHost)))

        // 跳过已有主机：jumpHost 被跳过，其专属密钥 keyA 也不应被写入
        val skipPlan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = listOf(jumpHost),
            existingKeys = emptyList(),
            overwriteExisting = false,
        )
        assertEquals(1, skipPlan.importedCount)
        assertEquals(0, skipPlan.overwrittenCount)
        assertEquals(1, skipPlan.skippedCount)
        assertEquals(0, skipPlan.keysAddedCount)
        assertEquals(listOf(appHost.id), skipPlan.hostsToUpsert.map { it.id })

        // 覆盖已有主机：两台都写入，keyA 也一并写入
        val overwritePlan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = listOf(jumpHost),
            existingKeys = emptyList(),
            overwriteExisting = true,
        )
        assertEquals(1, overwritePlan.importedCount)
        assertEquals(1, overwritePlan.overwrittenCount)
        assertEquals(0, overwritePlan.skippedCount)
        assertEquals(1, overwritePlan.keysAddedCount)
    }

    @Test
    fun `源设备已损坏的凭据不会以坏数据形式导出`() {
        val brokenKey = SshKey(id = "k-broken", name = "lost", pem = "", pemCipher = "v1:dead:beef")
        val brokenKeyHost = jumpHost.copy(
            auth = AuthMethod.PrivateKey("", null, keyId = brokenKey.id, credentialLost = true),
        )
        val brokenPwdHost = appHost.copy(
            auth = AuthMethod.Password("", credentialLost = true, cipher = "v1:dead:beef"),
        )

        val bundle = HostBackup.buildExport(
            hosts = listOf(brokenKeyHost, brokenPwdHost),
            selectedIds = setOf(brokenKeyHost.id, brokenPwdHost.id),
            allKeys = listOf(brokenKey),
            includeCredentials = true,
        )

        assertTrue(bundle.keys.isEmpty())
        assertNull(bundle.hosts[0].auth.keyId)
        assertNull(bundle.hosts[1].auth.password)
    }

    @Test
    fun `导入时忽略无效主机条目并为缺省ID生成新ID`() {
        val bundle = HostBackupBundle(
            includeCredentials = true,
            keys = listOf(ExportKey("k1", "k", keyA.pem)),
            hosts = listOf(
                ExportHost(
                    id = "",
                    name = "",
                    hostname = "ok.example.com",
                    port = 22,
                    username = "alice",
                    auth = ExportAuth(type = StoreCodec.TYPE_KEY, keyId = "k1"),
                ),
                ExportHost(
                    id = "bad-port",
                    name = "bad",
                    hostname = "bad.example.com",
                    port = 99999,
                    username = "bob",
                    auth = ExportAuth(type = StoreCodec.TYPE_NONE),
                ),
            ),
        )

        val plan = HostBackup.planImport(
            bundle = bundle,
            existingHosts = emptyList(),
            existingKeys = emptyList(),
            overwriteExisting = false,
            newId = { "generated-1" },
        )

        assertEquals(1, plan.importedCount)
        val imported = plan.hostsToUpsert.single()
        assertEquals("generated-1", imported.id)
        assertEquals("ok.example.com", imported.name)
        assertEquals(1, plan.keysAddedCount)
    }
}
