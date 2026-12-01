. "$LM_PLUGIN_DIR/scripts/common.sh"
lm_has docker || lm_die "还没有安装 Docker" 20
if docker_ok; then lm_result ok "Docker 已在运行"; exit 10; fi
lm_step "启动 Docker"
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl reset-failed docker >/dev/null 2>&1
  lm_run systemctl start docker
else
  lm_die "没有 systemd，无法自动启动" 20
fi
sleep 2
if docker_ok; then lm_result ok "Docker 已启动"; exit 0; fi
lm_log "启动失败，最近日志："
journalctl -u docker -n 30 --no-pager -o cat 2>/dev/null
lm_die "Docker 启动失败，可用「AI 诊断」分析上面的日志"
