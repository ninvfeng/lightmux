# 启动 MySQL：宿主机走 systemd，容器走 docker start；启动前先校验配置
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT

my_detect || lm_die "未检测到 MySQL / MariaDB" 20
if my_running && my_wait_ready 4; then lm_result ok "MySQL 已在运行"; exit 10; fi

if [ "$MY_MODE" = host ]; then
  lm_step "校验配置文件"
  if out=$(my_validate_config); then lm_log "配置校验通过"; else [ $? -eq 1 ] && lm_die "配置有错误，未启动：$out" 20; lm_warn "无法校验配置，继续启动"; fi
  [ -n "$MY_SVC" ] || lm_die "没有找到 systemd 服务（mysqld / mysql / mariadb），请手动启动" 20
  lm_step "启动 $MY_SVC"
  lm_run systemctl start "$MY_SVC" || lm_die "启动失败，请查看日志：journalctl -u $MY_SVC -n 50"
else
  lm_step "启动容器 $MY_CTR"
  lm_run docker start "$MY_CTR" || lm_die "容器启动失败"
fi

lm_is_dry && { lm_result ok "预演结束"; exit 0; }
lm_step "等待 MySQL 就绪（最多 90 秒）"
my_wait_ready 90 || lm_die "进程已启动但 90 秒内无法登录，请查看日志（可能在做崩溃恢复）"
lm_result ok "MySQL 已启动"
