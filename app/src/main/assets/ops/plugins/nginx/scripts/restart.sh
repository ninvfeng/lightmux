# 安全重启：先校验语法，配置有误时绝不重启
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
SVC=$(nginx_service)

lm_step "校验配置文件语法"
lm_run "$BIN" -t || lm_die "配置语法校验失败，未执行重启" 20

lm_step "重启 $SVC"
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl restart "$SVC" || lm_die "重启失败"
else
  lm_run "$BIN" -s stop || true
  lm_run "$BIN" || lm_die "启动失败"
fi

if ! lm_is_dry && ! nginx_running; then
  lm_die "重启命令已返回，但未检测到 Nginx 运行"
fi

lm_result ok "Nginx 已安全重启"
