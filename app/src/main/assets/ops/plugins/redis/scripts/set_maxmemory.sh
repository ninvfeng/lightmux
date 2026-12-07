# 设置内存上限与淘汰策略。CONFIG SET 立即生效；勾选持久化时再 CONFIG REWRITE 写回配置文件。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
size=$(printf '%s' "${LM_PARAM_SIZE:-}" | tr 'A-Z' 'a-z')
policy=${LM_PARAM_POLICY:-allkeys-lru}
case "$size" in
  *[0-9]gb|*[0-9]mb|*[0-9]kb|*[0-9]) ;;
  *) lm_die "内存上限格式不对：如 2gb、512mb" 20 ;;
esac
rd_detect || lm_die "未检测到 Redis" 20
rd_init
rd_ping || lm_die "无法连接 Redis：$(rd_err)" 20

bytes=$(printf '%s' "$size" | awk '{ n=$0+0; if ($0 ~ /gb$/) n*=1073741824; else if ($0 ~ /mb$/) n*=1048576; else if ($0 ~ /kb$/) n*=1024; printf "%.0f", n }')
used=$(rd_cli INFO memory | awk -F: '$1=="used_memory"{print $2}')
cur=$(rd_cfg maxmemory); curp=$(rd_cfg maxmemory-policy)
[ -n "$cur" ] || lm_die "CONFIG 命令不可用（可能被 rename-command 禁用），请直接改配置文件后重启" 20
if [ "$cur" = "$bytes" ] && [ "$curp" = "$policy" ]; then lm_result ok "已是 $size / $policy"; exit 10; fi
lm_log "当前：maxmemory=$(rd_human "$cur") policy=$curp · 已用 $(rd_human "$used")"
if [ "$bytes" -gt 0 ] && [ "$bytes" -le "${used:-0}" ]; then
  [ "$policy" = noeviction ] && lm_die "新上限小于已用内存，且策略为 noeviction：设置后所有写入会立即失败" 20
  lm_warn "新上限小于已用内存，设置后会立即开始按 $policy 淘汰 Key"
fi
lm_step "CONFIG SET maxmemory $size / maxmemory-policy $policy"
lm_run rd_cli CONFIG SET maxmemory "$bytes" || lm_die "设置失败"
lm_run rd_cli CONFIG SET maxmemory-policy "$policy" || lm_die "设置淘汰策略失败"
if [ "${LM_PARAM_PERSIST:-true}" = true ]; then
  lm_step "CONFIG REWRITE 写回配置文件"
  if lm_is_dry; then lm_log "+ CONFIG REWRITE"
  else
    out=$(rd_cli CONFIG REWRITE 2>&1)
    case "$out" in
      OK*) lm_log "已写回配置文件" ;;
      *) lm_warn "写回失败（$out）：运行时已生效，重启后会恢复。容器部署请在启动参数里加 --maxmemory $size --maxmemory-policy $policy" ;;
    esac
  fi
fi
lm_result ok "内存上限已设为 $size，淘汰策略 $policy"
