# 供 AI 诊断采集上下文（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT

echo "=== 系统 ==="
echo "$LM_OS_NAME ($LM_OS_ID $LM_OS_VERSION) $LM_ARCH init=$LM_INIT"
if ! my_detect; then echo "未检测到 MySQL / MariaDB"; exit 0; fi
echo "部署形态：$(my_mode_label) bin=${MY_BIN:-无} pid=${MY_PID:-无}"
echo "=== 检测到的容器 ==="
my_containers

if [ "$MY_MODE" = docker ]; then
  echo "=== docker inspect（状态）==="
  lm_t 8 docker inspect -f 'status={{.State.Status}} health={{if .State.Health}}{{.State.Health.Status}}{{end}} restarts={{.RestartCount}} oom={{.State.OOMKilled}} exit={{.State.ExitCode}} started={{.State.StartedAt}} image={{.Config.Image}}' "$MY_CTR" 2>&1
  echo "=== 容器日志（最近 60 行）==="
  lm_t 10 docker logs --tail 60 "$MY_CTR" 2>&1
elif [ -n "$MY_SVC" ]; then
  echo "=== systemctl status $MY_SVC ==="
  systemctl status "$MY_SVC" --no-pager -l 2>&1 | head -n 20
  echo "=== journal（最近 40 行）==="
  journalctl -u "$MY_SVC" -n 40 --no-pager -o cat 2>&1
fi

echo "=== 关键状态与变量 ==="
my_sql "SHOW GLOBAL STATUS WHERE Variable_name IN ('Uptime','Threads_connected','Threads_running','Max_used_connections','Aborted_connects','Aborted_clients','Slow_queries','Questions','Innodb_buffer_pool_reads','Innodb_buffer_pool_read_requests','Innodb_row_lock_waits','Innodb_row_lock_time_avg','Created_tmp_disk_tables','Table_locks_waited'); SHOW GLOBAL VARIABLES WHERE Variable_name IN ('version','max_connections','innodb_buffer_pool_size','slow_query_log','long_query_time','datadir','log_error','read_only','log_bin','binlog_expire_logs_seconds','expire_logs_days','innodb_flush_log_at_trx_commit','sync_binlog','max_allowed_packet','wait_timeout');" 2>&1 || echo "登录失败：$(my_err)"

echo "=== 复制状态 ==="
my_sqlv 'SHOW REPLICA STATUS\G' 2>/dev/null || my_sqlv 'SHOW SLAVE STATUS\G' 2>/dev/null | grep -E 'Running|Behind|Error|Host' | head -n 20

echo "=== 运行中的会话（非 Sleep，前 15）==="
my_sql "SELECT id,user,host,db,command,time,state,LEFT(REPLACE(IFNULL(info,''),CHAR(10),' '),150) FROM information_schema.processlist WHERE command<>'Sleep' ORDER BY time DESC LIMIT 15" 2>&1

echo "=== InnoDB 锁等待 ==="
my_sql "SELECT COUNT(*) FROM information_schema.innodb_trx" 2>/dev/null | sed 's/^/活跃事务数：/'
my_sql "SELECT trx_id,trx_state,trx_started,trx_mysql_thread_id,LEFT(IFNULL(trx_query,''),120) FROM information_schema.innodb_trx ORDER BY trx_started LIMIT 5" 2>/dev/null

echo "=== 磁盘 ==="
dd=$(my_sql "SELECT @@datadir" 2>/dev/null)
[ -n "$dd" ] && my_exec df -h "$dd" 2>&1

echo "=== 错误日志（最近 40 行 ERROR / Warning）==="
if [ "$MY_MODE" = docker ]; then
  lm_t 10 docker logs --tail 500 "$MY_CTR" 2>&1 | grep -E 'ERROR|Warning' | tail -n 40
else
  lf=$(my_sql "SELECT @@log_error" 2>/dev/null)
  case "$lf" in ./*|[!/]*) lf="${dd%/}/${lf#./}" ;; esac
  if [ -r "$lf" ]; then tail -n 500 "$lf" | grep -E 'ERROR|Warning' | tail -n 40
  elif [ -n "$MY_SVC" ]; then journalctl -u "$MY_SVC" -n 300 --no-pager -o cat 2>/dev/null | grep -E 'ERROR|Warning' | tail -n 40; fi
fi
exit 0
