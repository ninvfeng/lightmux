# 平滑重载配置：先校验语法，通过后才 reload
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
SVC=$(nginx_service)

lm_step "校验配置文件语法"
lm_run "$BIN" -t || lm_die "配置语法校验失败，已中止重载" 20

if ! nginx_running; then
  lm_die "Nginx 当前未运行，请先启动服务" 20
fi

lm_step "平滑重载 Nginx 配置"
if [ "$LM_INIT" = systemd ] && systemctl is-active --quiet "$SVC" 2>/dev/null; then
  lm_run systemctl reload "$SVC" || lm_die "平滑重载失败"
else
  lm_run "$BIN" -s reload || lm_die "平滑重载失败"
fi

lm_result ok "Nginx 配置已平滑重载"
