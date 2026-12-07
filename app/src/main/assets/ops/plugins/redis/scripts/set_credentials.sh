# 配置连接：先用新参数试连接，成功才保存到 /etc/lightmux/ops/redis.conf（root 600）。密码不回显。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap 'rd_cleanup; rm -f "$NEW"' EXIT
target=$(rd_conf target)
if [ "${LM_PARAM_CLEAR:-false}" = true ]; then
  [ -e "$RD_CONF" ] || { lm_result ok "没有已保存的连接配置"; exit 10; }
  lm_step "清除已保存的连接配置"
  if ! lm_is_dry; then
    if [ -n "$target" ] && [ "$target" != auto ]; then
      umask 077; printf 'target=%s\n' "$target" > "$RD_CONF" || lm_die "写入失败"
    else
      rm -f "$RD_CONF" || lm_die "删除失败"
    fi
  fi
  lm_result ok "已清除，改回自动探测"
  exit 0
fi
umask 077
mkdir -p "$LM_OPS_CONF_DIR" || lm_die "无法创建 $LM_OPS_CONF_DIR" 20
NEW="$LM_OPS_CONF_DIR/.redis.conf.new"
{
  [ -n "$target" ] && printf 'target=%s\n' "$target"
  [ -n "${LM_PARAM_USER:-}" ] && printf 'user=%s\n' "$LM_PARAM_USER"
  [ -n "${LM_PARAM_PASSWORD:-}" ] && printf 'password=%s\n' "$LM_PARAM_PASSWORD"
  [ -n "${LM_PARAM_HOST:-}" ] && printf 'host=%s\n' "$LM_PARAM_HOST"
  [ -n "${LM_PARAM_PORT:-}" ] && printf 'port=%s\n' "$LM_PARAM_PORT"
  true
} > "$NEW" || lm_die "写入临时文件失败"

lm_step "用新参数试连接"
OLD=$RD_CONF; RD_CONF=$NEW
rd_detect || lm_die "未检测到 Redis" 20
rd_init
lm_log "部署形态：$(rd_mode_label) · $RD_HOSTN:$RD_PORTN"
rd_ping || lm_die "连接失败，未保存：$(rd_cli PING 2>&1 | head -n 1) $(rd_err)"
lm_log "PING 通"
RD_CONF=$OLD
lm_step "保存"
if lm_is_dry; then lm_log "预演：不保存"; else mv -f "$NEW" "$RD_CONF" || lm_die "保存失败"; chmod 600 "$RD_CONF"; fi
lm_result ok "已保存连接配置（$RD_CONF，仅 root 可读）"
