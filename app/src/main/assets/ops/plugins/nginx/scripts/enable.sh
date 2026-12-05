# 设为开机自启（幂等）
. "$LM_PLUGIN_DIR/scripts/common.sh"

[ "$LM_INIT" = systemd ] || lm_die "当前系统不是 systemd，无法设置开机自启" 20
SVC=$(nginx_service)

if [ "$(systemctl is-enabled "$SVC" 2>/dev/null)" = enabled ]; then
  lm_result ok "$SVC 已是开机自启"
  exit 10
fi

lm_run systemctl enable "$SVC" || lm_die "设置开机自启失败"
lm_result ok "已将 $SVC 设为开机自启"
