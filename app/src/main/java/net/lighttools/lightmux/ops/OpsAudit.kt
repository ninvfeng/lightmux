package net.lighttools.lightmux.ops

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 本地审计日志：每个**会改动系统**的任务结束时追加一行 JSON（检查类只读动作不记，否则刷新一次面板就是一行）。
 *
 * 记什么：时间、主机（地址与端口）、插件@版本+指纹、动作、是否预演、参数摘要（密码已打码）、
 * 来源（面板 / 一键修复 / AI）、结果与退出码、耗时。企业要的「谁、什么时候、对哪台机器、做了什么」都在里面。
 */
class OpsAudit(context: Context) {

    private val file = File(context.filesDir, "ops/audit.jsonl")

    @Synchronized
    fun record(job: OpsJob, state: JobState) {
        runCatching {
            file.parentFile?.mkdirs()
            val line = Json.stringify(
                linkedMapOf(
                    "ts" to job.startedAt,
                    "durationMs" to (System.currentTimeMillis() - job.startedAt),
                    "host" to job.host.name,
                    "endpoint" to job.host.endpoint,
                    "plugin" to job.plugin.id,
                    "version" to job.plugin.version,
                    "fingerprint" to job.plugin.fingerprint,
                    "action" to job.action.id,
                    "risk" to job.action.risk.id,
                    "dryRun" to job.dryRun,
                    "origin" to job.origin,
                    "params" to job.paramSummary.associate { it.first to it.second },
                    "phase" to state.phase.name,
                    "exitCode" to state.exitCode,
                    "result" to state.report.result?.message,
                )
            )
            file.appendText(line + "\n")
            trim()
        }.onFailure { Log.w("OpsAudit", "write failed", it) }
    }

    /** 最近的记录在前，导出 / 复制用。 */
    @Synchronized
    fun readAll(): List<String> = runCatching { file.readLines().filter { it.isNotBlank() }.reversed() }.getOrDefault(emptyList())

    private fun trim() {
        if (file.length() < MAX_BYTES) return
        val lines = file.readLines()
        file.writeText(lines.takeLast(lines.size / 2).joinToString("\n", postfix = "\n"))
    }

    private companion object {
        const val MAX_BYTES = 1024 * 1024
    }
}
