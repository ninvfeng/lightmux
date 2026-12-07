# 供 AI 诊断采集上下文（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
echo "=== 系统 ==="
echo "$LM_OS_NAME ($LM_OS_ID $LM_OS_VERSION) $LM_ARCH init=$LM_INIT"
free -m 2>/dev/null | head -n 3
if ! rd_detect; then echo "未检测到 Redis"; exit 0; fi
rd_init
echo "部署形态：$(rd_mode_label) 地址 $RD_HOSTN:$RD_PORTN 密码：$([ -n "$RD_PW" ] && echo 已配置 || echo 无)"
echo "=== 检测到的容器 ==="
rd_containers
if [ "$RD_MODE" = docker ]; then
  echo "=== docker inspect（状态）==="
  lm_t 8 docker inspect -f 'status={{.State.Status}} health={{if .State.Health}}{{.State.Health.Status}}{{end}} restarts={{.RestartCount}} oom={{.State.OOMKilled}} exit={{.State.ExitCode}} memlimit={{.HostConfig.Memory}} image={{.Config.Image}}' "$RD_CTR" 2>&1
  echo "=== 容器日志（最近 60 行）==="
  lm_t 10 docker logs --tail 60 "$RD_CTR" 2>&1
else
  [ -n "$RD_SVC" ] && { echo "=== systemctl status $RD_SVC ==="; systemctl status "$RD_SVC" --no-pager -l 2>&1 | head -n 15; }
  lf=$(rd_cfg logfile)
  if [ -n "$lf" ] && [ -r "$lf" ]; then echo "=== $lf（最近 60 行）==="; tail -n 60 "$lf"
  elif [ -n "$RD_SVC" ]; then echo "=== journal（最近 60 行）==="; journalctl -u "$RD_SVC" -n 60 --no-pager -o cat 2>&1; fi
  echo "vm.overcommit_memory=$(cat /proc/sys/vm/overcommit_memory 2>/dev/null) THP=$(cat /sys/kernel/mm/transparent_hugepage/enabled 2>/dev/null)"
fi
echo "=== INFO（server/clients/memory/persistence/stats/replication/keyspace）==="
for s in server clients memory persistence stats replication keyspace; do
  rd_cli INFO "$s" 2>&1 | grep -vE '^(#|$)' | grep -vE '^(executable|config_file|run_id|redis_git|redis_build|os|arch_bits|gcc|process_supervised|listener|io_threads|mem_allocator|monotonic|multiplexing|atomicvar|tcp_port|server_time|hz|configured_hz|lru_clock)'
done
echo "=== 关键配置 ==="
for k in maxmemory maxmemory-policy save appendonly appendfsync maxclients timeout bind protected-mode dir; do
  printf '%s = %s\n' "$k" "$(rd_cfg "$k")"
done
echo "=== 慢日志（最近 10 条）==="
rd_cli SLOWLOG GET 10 2>&1 | head -n 80
exit 0
