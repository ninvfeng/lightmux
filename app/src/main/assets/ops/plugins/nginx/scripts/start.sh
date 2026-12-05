# 启动 Nginx / OpenResty（幂等 + 先校验配置）
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
SVC=$(nginx_service)

if nginx_running; then
  lm_result ok "Nginx 已在运行中"
  exit 10
fi

lm_step "校验配置文件语法"
lm_run "$BIN" -t || lm_die "配置语法校验失败，无法启动" 20

lm_step "启动 $SVC"
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl start "$SVC" || lm_die "启动失败"
else
  lm_run "$BIN" || lm_die "启动失败"
fi

lm_result ok "Nginx 已启动"
