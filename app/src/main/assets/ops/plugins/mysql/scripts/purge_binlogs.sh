# 清理 N 天前的 binlog。从库没追上时绝不清理：被删掉的 binlog 从库再也拿不到，复制会断。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
days=${LM_PARAM_DAYS:-7}
case "$days" in ''|*[!0-9]*) lm_die "天数必须是数字" 20 ;; esac
[ "$days" -ge 1 ] || lm_die "至少保留 1 天" 20
my_detect || lm_die "未检测到 MySQL / MariaDB" 20

on=$(my_sql "SELECT @@log_bin" 10) || lm_die "无法登录：$(my_err)" 20
[ "$on" = 1 ] || { lm_result ok "未开启 binlog，无需清理"; exit 10; }

lm_step "检查从库"
replicas=$(my_sql "SELECT COUNT(*) FROM information_schema.processlist WHERE command LIKE 'Binlog Dump%'" 10)
lm_log "当前连接的从库：${replicas:-0} 个"
if [ "${replicas:-0}" -gt 0 ] && [ "${LM_PARAM_FORCE:-false}" != true ]; then
  lm_die "有 ${replicas} 个从库在拉取 binlog。请先在每个从库确认延迟为 0，再勾选「已确认从库同步」重试" 20
fi

before=$(my_sql "SHOW BINARY LOGS" 15 | awk -F'\t' '{s+=$2; n++} END{print n+0 "|" s+0}')
lm_log "清理前：$(printf '%s' "$before" | cut -d'|' -f1) 个，$(my_human "$(printf '%s' "$before" | cut -d'|' -f2)")"
lm_step "PURGE BINARY LOGS BEFORE NOW() - INTERVAL $days DAY"
lm_run my_sql "PURGE BINARY LOGS BEFORE NOW() - INTERVAL $days DAY" 120 || lm_die "清理失败：$(my_err)"
lm_is_dry && { lm_result ok "预演结束"; exit 0; }
after=$(my_sql "SHOW BINARY LOGS" 15 | awk -F'\t' '{s+=$2; n++} END{print n+0 "|" s+0}')
lm_result ok "清理完成：剩余 $(printf '%s' "$after" | cut -d'|' -f1) 个，$(my_human "$(printf '%s' "$after" | cut -d'|' -f2)")"
