# 安全重启：校验配置 → 检查磁盘与长事务 → 重启 → 等待可登录。配置有错绝不重启。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT

my_detect || lm_die "未检测到 MySQL / MariaDB" 20
lm_log "部署形态：$(my_mode_label)"

lm_step "校验配置文件"
if out=$(my_validate_config); then
  lm_log "配置校验通过"
else
  [ $? -eq 1 ] && lm_die "配置有错误，未执行重启：$out" 20
  lm_warn "找不到 mysqld，跳过配置校验"
fi
lm_progress 20

lm_step "重启前检查"
dd=$(my_sql "SELECT @@datadir" 5 2>/dev/null)
if [ -n "$dd" ]; then
  dfp=$(my_exec df -P "$dd" 2>/dev/null | awk 'NR==2{gsub(/%/,"",$5); print $5}')
  lm_log "数据目录 $dd 分区已用 ${dfp:-?}%"
  [ "${dfp:-0}" -ge 98 ] 2>/dev/null && lm_die "数据目录分区几乎写满（${dfp}%），重启后可能无法启动，请先清理空间" 20
fi
trx=$(my_sql "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_started < NOW() - INTERVAL 60 SECOND" 5 2>/dev/null)
[ "${trx:-0}" -gt 0 ] 2>/dev/null && lm_warn "有 ${trx} 个运行超过 60 秒的事务，重启会回滚它们"
lm_progress 40

if [ "$MY_MODE" = docker ]; then
  lm_step "重启容器 $MY_CTR"
  lm_run docker restart -t 60 "$MY_CTR" || lm_die "容器重启失败"
else
  [ -n "$MY_SVC" ] || lm_die "没有找到 systemd 服务，请手动重启" 20
  lm_step "重启 $MY_SVC"
  lm_run systemctl restart "$MY_SVC" || lm_die "重启失败，请查看日志：journalctl -u $MY_SVC -n 50"
fi
lm_progress 70

lm_is_dry && { lm_result ok "预演结束，未做任何改动"; exit 0; }
lm_step "等待 MySQL 就绪（最多 120 秒）"
my_wait_ready 120 || lm_die "重启后 120 秒内无法登录，请查看日志（大库崩溃恢复可能较慢）"
lm_progress 100
lm_result ok "MySQL 已安全重启"
