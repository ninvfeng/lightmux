# 重启指定 systemd 服务
. "$LM_PLUGIN_DIR/scripts/common.sh"

unit=${LM_PARAM_UNIT:-}
[ -n "$unit" ] || lm_die "缺少服务名 unit" 20
[ "$LM_INIT" = systemd ] && lm_has systemctl || lm_die "当前系统不是 systemd" 20

lm_step "重启服务 $unit"
lm_run systemctl restart "$unit" || lm_die "重启 $unit 失败"

if ! lm_is_dry; then
  state=$(systemctl is-active "$unit" 2>/dev/null)
  if [ "$state" != active ]; then
    journalctl -u "$unit" -n 15 --no-pager 2>&1
    lm_die "服务 $unit 当前状态为 ${state:-未知}"
  fi
fi

lm_result ok "服务 $unit 已重启并恢复运行"
