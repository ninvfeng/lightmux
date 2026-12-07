# 面板刷新：部署形态、版本、内存、碎片率、连接、持久化、复制、Key 数量。只读，几秒内完成。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap 'rd_cleanup; rm -f "$INFO"' EXIT

lm_kv os "$LM_OS_NAME · $LM_ARCH"
dash_kv() { for __k in version mem frag conn persist repl keys ops uptime; do lm_kv "$__k" "${1:--}"; done; }

if ! rd_detect; then
  lm_absent "未检测到 Redis（宿主机与 Docker 容器均无）"
  lm_kv mode "未部署"; lm_kv mode_status unknown
  dash_kv
  lm_check info installed "未检测到 Redis / Valkey" "宿主机没有 redis-server，也没有 Redis 系容器。如果是自定义部署，可在「配置连接」里指定地址。"
  exit 0
fi
lm_kv mode "$(rd_mode_label)"; lm_kv mode_status info

# ---- 检测到的全部实例 ----
if [ -n "$RD_PID$RD_SVC$RD_BIN" ]; then
  hs="已停止"; hst=warn
  if [ -n "$RD_PID" ] || { [ -n "$RD_SVC" ] && systemctl is-active --quiet "$RD_SVC" 2>/dev/null; }; then hs="运行中"; hst=ok; fi
  cur=""; [ "$RD_MODE" = host ] && cur="✓ 当前"
  lm_row instances name="宿主机${RD_SVC:+ ($RD_SVC)}" kind="systemd / 二进制" state_text="$hs" current="$cur" target=host state="$hst"
fi
rd_containers | while IFS='|' read -r cn ci cs; do
  [ -n "$cn" ] || continue
  st=warn; [ "$cs" = running ] && st=ok
  cur=""; [ "$RD_MODE" = docker ] && [ "$cn" = "$RD_CTR" ] && cur="✓ 当前"
  lm_row instances name="$cn" kind="容器 · $ci" state_text="$cs" current="$cur" target="$cn" state="$st"
done

# ---- 进程 / 容器 ----
if [ "$RD_MODE" = docker ]; then
  cst=$(rd_ctr_state)
  if [ -z "$cst" ]; then
    lm_kv state "容器不存在"; lm_kv state_status fail; dash_kv
    lm_check fail running "找不到容器 $RD_CTR" "可能已被删除或改名，请在「检测到的实例」里重新选择" select_target "自动选择" target=auto
    exit 0
  fi
  c_status=$(printf '%s' "$cst" | cut -d'|' -f1); c_health=$(printf '%s' "$cst" | cut -d'|' -f2)
  c_restarts=$(printf '%s' "$cst" | cut -d'|' -f3); c_oom=$(printf '%s' "$cst" | cut -d'|' -f4)
  if [ "$c_status" != running ]; then
    lm_kv state "容器$c_status"; lm_kv state_status fail; dash_kv
    detail=$(lm_t 8 docker logs --tail 3 "$RD_CTR" 2>&1 | tail -n 2 | cut -c1-200)
    [ "$c_oom" = true ] && detail="容器曾被 OOM Kill。$detail"
    lm_check fail running "Redis 容器未运行（$c_status）" "$detail" start "启动容器"
    exit 0
  fi
  [ "$c_health" = unhealthy ] && lm_check warn health "容器健康检查失败（unhealthy）" "" logs "查看日志"
  if [ "${c_restarts:-0}" -gt 3 ] 2>/dev/null; then
    lm_check warn restarts "容器已重启 $c_restarts 次" "频繁重启多为内存超限被 OOM Kill 或持久化文件损坏" logs "查看日志"
  fi
else
  if ! rd_running; then
    lm_kv state "未运行"; lm_kv state_status fail; dash_kv
    last=""
    if [ -n "$RD_SVC" ] && lm_has journalctl; then last=$(journalctl -u "$RD_SVC" -n 3 --no-pager -o cat 2>/dev/null | tail -n 2); fi
    lm_check fail running "Redis 服务未运行" "$last" start "启动服务"
    exit 0
  fi
  if [ -n "$RD_SVC" ]; then
    en=$(systemctl is-enabled "$RD_SVC" 2>/dev/null)
    case "$en" in enabled|static|alias|indirect|"") ;; *) lm_check warn autostart "未设置开机自启" "systemctl is-enabled $RD_SVC: $en" enable "设为开机自启" ;; esac
  fi
fi

# ---- 连接与认证 ----
rd_init
lm_kv endpoint "$RD_HOSTN:$RD_PORTN"
INFO="$RD_TMP/.lm_rd_info.$$"
rd_cli INFO > "$INFO"
if ! grep -q '^redis_version:' "$INFO"; then
  msg=$(head -c 200 "$INFO" | tr '\n' ' ')
  [ -z "$msg" ] && msg=$(rd_err)
  lm_kv state "运行中 · 无法连接"; lm_kv state_status warn; dash_kv "未知"
  case "$msg" in
    *NOAUTH*|*WRONGPASS*|*invalid*password*|*AUTH*)
      lm_check fail login "认证失败，无法读取指标" "$msg。请在「配置连接」里填写密码" set_credentials "配置连接" ;;
    *redis-cli*)
      lm_check warn login "找不到 redis-cli，无法读取指标" "宿主机请安装 redis-tools（Debian/Ubuntu）或 redis（RHEL 系）" ;;
    *)
      lm_check fail login "无法连接 $RD_HOSTN:$RD_PORTN" "${msg:-连接超时}。如端口或地址不是默认值，请在「配置连接」里填写" set_credentials "配置连接" ;;
  esac
  exit 0
fi
iv() { awk -F: -v k="$1" '$1==k{ sub(/^[^:]*:/, ""); print; exit }' "$INFO"; }

ver=$(iv redis_version); vk=$(iv valkey_version)
if [ -n "$vk" ]; then lm_kv version "Valkey $vk"; else lm_kv version "Redis $ver"; fi
up=$(iv uptime_in_seconds)
lm_kv uptime "$(awk -v s="${up:-0}" 'BEGIN{ d=int(s/86400); h=int((s%86400)/3600); m=int((s%3600)/60); if (d>0) printf "%d天%d小时", d, h; else if (h>0) printf "%d小时%d分", h, m; else printf "%d分", m }')"
lm_kv state "运行中"; lm_kv state_status ok
lm_check ok running "Redis 运行中" "版本 ${vk:-$ver} · $RD_HOSTN:$RD_PORTN · 已运行 $(awk -v s="${up:-0}" 'BEGIN{printf "%.1f", s/86400}') 天"
lm_kv ops "$(iv instantaneous_ops_per_sec) ops/s"
[ "$(iv loading)" = 1 ] && lm_check warn loading "正在加载持久化数据" "加载完成前大部分命令会返回 LOADING 错误"

# ---- 内存 ----
used=$(iv used_memory); rss=$(iv used_memory_rss); maxm=$(iv maxmemory); sysm=$(iv total_system_memory)
policy=$(iv maxmemory_policy)
[ -z "$maxm" ] && maxm=$(rd_cfg maxmemory)
if [ "${maxm:-0}" -gt 0 ] 2>/dev/null; then
  pct=$(awk -v a="$used" -v b="$maxm" 'BEGIN{printf "%d", a*100/b}')
  lm_kv mem "$(rd_human "$used") / $(rd_human "$maxm")（${pct}%）"
  if [ "$pct" -ge 90 ]; then
    lm_kv mem_status fail
    if [ "$policy" = noeviction ]; then
      lm_check fail mem "内存使用率 ${pct}%，淘汰策略为 noeviction" "写满后所有写命令会报 OOM 错误。建议调大 maxmemory 或改为 allkeys-lru（纯缓存场景）" set_maxmemory "调整内存上限"
    else
      lm_check warn mem "内存使用率 ${pct}%（策略 $policy）" "接近上限后会频繁淘汰 Key，命中率下降" set_maxmemory "调整内存上限"
    fi
  elif [ "$pct" -ge 80 ]; then
    lm_kv mem_status warn
    lm_check warn mem "内存使用率 ${pct}%" "maxmemory $(rd_human "$maxm") · 策略 $policy" set_maxmemory "调整内存上限"
  else
    lm_kv mem_status ok
    lm_check ok mem "内存使用率 ${pct}%" "$(rd_human "$used") / $(rd_human "$maxm") · 策略 $policy"
  fi
else
  spct=$(awk -v a="${rss:-0}" -v b="${sysm:-0}" 'BEGIN{ if (b>0) printf "%d", a*100/b; else print 0 }')
  lm_kv mem "$(rd_human "$used") · 未设上限"
  if [ "${sysm:-0}" -gt 0 ] && [ "$spct" -ge 70 ]; then
    lm_kv mem_status fail
    lm_check fail mem "未设置 maxmemory，已占系统内存 ${spct}%" "继续增长会触发系统 OOM Kill，导致 Redis 被杀、数据丢失" set_maxmemory "设置内存上限"
  else
    lm_kv mem_status info
    lm_check info maxmemory "未设置 maxmemory 内存上限" "当前占系统内存 ${spct}%。生产环境建议设为物理内存的 50%~70%，避免被 OOM Kill" set_maxmemory "设置内存上限"
  fi
fi

# ---- 碎片率：数据太小时比值没有意义，只在 RSS ≥ 64MB 时判断 ----
frag=$(iv mem_fragmentation_ratio)
lm_kv frag "${frag:-?}"
if [ -n "$frag" ] && [ "${rss:-0}" -ge 67108864 ] 2>/dev/null; then
  if awk -v f="$frag" 'BEGIN{exit !(f>=1.5)}'; then
    lm_kv frag_status warn
    ad=$(rd_cfg activedefrag)
    lm_check warn frag "内存碎片率偏高：$frag" "RSS $(rd_human "$rss") / 数据 $(rd_human "$used")。可开启 activedefrag（需 jemalloc）或在低峰期重启释放；当前 activedefrag=${ad:-未知}" memory_doctor "内存诊断"
  elif awk -v f="$frag" 'BEGIN{exit !(f<1)}'; then
    lm_kv frag_status warn
    lm_check warn frag "碎片率 $frag < 1，可能有内存被换出到 Swap" "Swap 会让 Redis 延迟剧增，建议关闭 Swap 或增加内存" memory_doctor "内存诊断"
  else
    lm_kv frag_status ok
  fi
else
  lm_kv frag_status info
fi

# ---- 连接 ----
clients=$(iv connected_clients); blocked=$(iv blocked_clients); rejected=$(iv rejected_connections)
maxc=$(iv maxclients); [ -z "$maxc" ] && maxc=$(rd_cfg maxclients)
cpct=$(awk -v a="${clients:-0}" -v b="${maxc:-0}" 'BEGIN{ if (b>0) printf "%d", a*100/b; else print 0 }')
lm_kv conn "${clients:-?} / ${maxc:-?}"
if [ "$cpct" -ge 80 ]; then
  lm_kv conn_status warn
  lm_check warn conn "连接数 ${clients}/${maxc}（${cpct}%）" "排查连接泄漏，或调大 maxclients（同时检查 ulimit -n）" clients "连接来源"
else
  lm_kv conn_status ok
fi
if [ "${rejected:-0}" -gt 0 ] 2>/dev/null; then
  lm_check warn rejected "累计拒绝 ${rejected} 个连接" "达到 maxclients 上限时新连接被拒绝" clients "连接来源"
fi
[ "${blocked:-0}" -gt 50 ] 2>/dev/null && lm_check info blocked "${blocked} 个客户端阻塞在 BLPOP 等命令" "队列消费者正常等待时可忽略"

# ---- 持久化 ----
save_cfg=$(rd_cfg save)
rdb_st=$(iv rdb_last_bgsave_status); aof_on=$(iv aof_enabled)
aof_w=$(iv aof_last_write_status); aof_rw=$(iv aof_last_bgrewrite_status)
last_save=$(iv rdb_last_save_time); changes=$(iv rdb_changes_since_last_save)
now=$(date +%s)
age_h=$(awk -v n="$now" -v l="${last_save:-0}" 'BEGIN{ if (l>0) printf "%d", (n-l)/3600; else print -1 }')
rdb_txt="RDB 关"; [ -n "$save_cfg" ] && rdb_txt="RDB ${rdb_st:-?}"
aof_txt="AOF 关"; [ "$aof_on" = 1 ] && aof_txt="AOF ${aof_w:-?}"
lm_kv persist "$rdb_txt · $aof_txt"
pst=ok
if [ "$rdb_st" = err ]; then
  pst=fail
  lm_check fail rdb "最近一次 RDB 快照失败" "多为磁盘满、目录无写权限或 fork 内存不足（检查 vm.overcommit_memory）。stop-writes-on-bgsave-error 开启时 Redis 会拒绝写入" bgsave "重试快照"
fi
if [ "$aof_on" = 1 ] && [ "$aof_w" = err ]; then
  pst=fail
  lm_check fail aof "AOF 写入失败" "多为磁盘满或权限问题，Redis 会拒绝写入，请先处理磁盘" logs "查看日志"
fi
if [ "$aof_on" = 1 ] && [ "$aof_rw" = err ]; then
  [ "$pst" = ok ] && pst=warn
  lm_check warn aof_rewrite "AOF 重写失败" "AOF 文件会持续增大，请查看日志后重试" aof_rewrite "重试重写"
fi
if [ -z "$save_cfg" ] && [ "$aof_on" != 1 ]; then
  [ "$pst" = ok ] && pst=info
  lm_check info persist "未开启任何持久化" "纯缓存场景可忽略；存业务数据时重启会丢失全部数据，请开启 RDB 或 AOF" config_check "查看配置"
elif [ -n "$save_cfg" ] && [ "$aof_on" != 1 ] && [ "$age_h" -ge 24 ] && [ "${changes:-0}" -gt 0 ] 2>/dev/null; then
  [ "$pst" = ok ] && pst=warn
  lm_check warn rdb_age "已 ${age_h} 小时没有成功的 RDB 快照" "期间有 ${changes} 次修改未持久化，宕机会丢失" bgsave "立即快照"
elif [ "$pst" = ok ]; then
  lm_check ok persist "持久化正常" "$rdb_txt · $aof_txt$( [ "$age_h" -ge 0 ] && printf ' · 上次快照 %s 小时前' "$age_h")"
fi
lm_kv persist_status "$pst"

# ---- 复制 ----
role=$(iv role)
if [ "$role" = slave ] || [ "$role" = replica ]; then
  link=$(iv master_link_status); mh=$(iv master_host); mp=$(iv master_port); lag=$(iv master_last_io_seconds_ago)
  if [ "$link" = up ]; then
    lm_kv repl "从库 · 已连接"; lm_kv repl_status ok
    lm_check ok repl "主从复制正常" "主库 $mh:$mp · 最近通信 ${lag}s 前"
  else
    lm_kv repl "从库 · 链路断开"; lm_kv repl_status fail
    lm_check fail repl "与主库 $mh:$mp 的复制链路断开" "检查主库是否存活、网络与 masterauth 密码" logs "查看日志"
  fi
else
  ns=$(iv connected_slaves)
  if [ "${ns:-0}" -gt 0 ]; then lm_kv repl "主库 · ${ns} 个从库"; else lm_kv repl "单机 / 主库"; fi
  lm_kv repl_status info
fi

# ---- Key ----
total=0
grep -E '^db[0-9]+:' "$INFO" > "$INFO.ks"
while IFS= read -r line; do
  db=${line%%:*}
  k=$(printf '%s' "$line" | sed -n 's/.*keys=\([0-9]*\).*/\1/p')
  e=$(printf '%s' "$line" | sed -n 's/.*expires=\([0-9]*\).*/\1/p')
  total=$((total + ${k:-0}))
  lm_row keyspace db="$db" keys="${k:-0}" expires="${e:-0}" state=ok
done < "$INFO.ks"
rm -f "$INFO.ks"
lm_kv keys "$total"

hits=$(iv keyspace_hits); misses=$(iv keyspace_misses)
hr=$(awk -v h="${hits:-0}" -v m="${misses:-0}" 'BEGIN{ if (h+m>0) printf "%.1f", h*100/(h+m); else print "-" }')
lm_kv hit_rate "$hr"
evicted=$(iv evicted_keys)
if [ "${evicted:-0}" -gt 0 ] 2>/dev/null; then
  lm_check info evicted "累计淘汰 ${evicted} 个 Key" "内存达到上限后按 $policy 淘汰；存业务数据时淘汰意味着数据丢失" set_maxmemory "调整内存上限"
fi

# ---- 慢日志 ----
sl=$(rd_cli SLOWLOG LEN 2>/dev/null | head -n 1)
case "$sl" in ''|*[!0-9]*) ;; *)
  [ "$sl" -ge 50 ] && lm_check info slowlog "慢日志里有 ${sl} 条记录" "排查 KEYS、大 Key、HGETALL 等阻塞命令" slowlog "查看慢日志" ;;
esac

# ---- 内核参数（宿主机）：fork 做快照需要 overcommit ----
if [ "$RD_MODE" = host ] && [ -n "$save_cfg$aof_on" ]; then
  oc=$(cat /proc/sys/vm/overcommit_memory 2>/dev/null)
  [ "$oc" = 0 ] && [ "${used:-0}" -ge 1073741824 ] 2>/dev/null && lm_check info overcommit "vm.overcommit_memory=0" "大内存实例 fork 快照可能失败，Redis 官方建议设为 1"
fi

exit 0
