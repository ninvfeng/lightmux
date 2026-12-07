# 启动 Redis：宿主机走 systemd，容器走 docker start，并等待 PING 通
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || lm_die "未检测到 Redis" 20
rd_init
if rd_running && rd_ping; then lm_result ok "Redis 已在运行"; exit 10; fi
if [ "$RD_MODE" = docker ]; then
  lm_step "启动容器 $RD_CTR"
  lm_run docker start "$RD_CTR" || lm_die "容器启动失败"
else
  [ -n "$RD_SVC" ] || lm_die "没有找到 systemd 服务（redis-server / redis），请手动启动" 20
  lm_step "启动 $RD_SVC"
  lm_run systemctl start "$RD_SVC" || lm_die "启动失败，请查看日志：journalctl -u $RD_SVC -n 50"
fi
lm_is_dry && { lm_result ok "预演结束"; exit 0; }
lm_step "等待 Redis 就绪（最多 120 秒，含加载持久化数据）"
rd_wait_ready 120 || lm_die "进程已启动但 120 秒内 PING 不通，请查看日志"
lm_result ok "Redis 已启动"
