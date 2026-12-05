# 收缩 systemd journald 日志空间（支持预演）
. "$LM_PLUGIN_DIR/scripts/common.sh"

keep=${LM_PARAM_KEEP_SIZE:-200M}

if ! lm_has journalctl || [ "$LM_INIT" != systemd ]; then
  lm_die "当前系统未启用 systemd journald" 20
fi

lm_step "检查当前日志占用"
before=$(journalctl --disk-usage 2>&1)
lm_log "清理前：$before"

lm_step "按上限 ${keep} 清理历史日志"
lm_run journalctl --vacuum-size="$keep" || lm_die "清理 journald 日志失败"

if ! lm_is_dry; then
  after=$(journalctl --disk-usage 2>&1)
  lm_log "清理后：$after"
fi

lm_result ok "系统日志已收缩至 ${keep} 以内"
