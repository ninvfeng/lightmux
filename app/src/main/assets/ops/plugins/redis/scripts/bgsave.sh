# 立即做一次 RDB 快照并等待完成
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || lm_die "未检测到 Redis" 20
rd_init
rd_ping || lm_die "无法连接 Redis：$(rd_err)" 20
prog=$(rd_cli INFO persistence | awk -F: '$1=="rdb_bgsave_in_progress"{print $2}')
[ "$prog" = 1 ] && lm_log "已有快照在进行，等待它完成"
dir=$(rd_cfg dir)
[ -n "$dir" ] && lm_log "数据目录 $dir：$(rd_exec df -h "$dir" 2>/dev/null | awk 'NR==2{print "已用 " $5 "，剩余 " $4}')"
before=$(rd_cli LASTSAVE)
lm_step "BGSAVE"
if [ "$prog" != 1 ]; then
  lm_run rd_cli BGSAVE || lm_die "BGSAVE 失败"
fi
lm_is_dry && { lm_result ok "预演结束"; exit 0; }
n=0
while [ "$n" -lt 900 ]; do
  sleep 2; n=$((n + 2))
  prog=$(rd_cli INFO persistence | awk -F: '$1=="rdb_bgsave_in_progress"{print $2}')
  [ "$prog" = 0 ] && break
  [ $((n % 20)) -eq 0 ] && lm_log "进行中…（${n}s）"
done
st=$(rd_cli INFO persistence | awk -F: '$1=="rdb_last_bgsave_status"{print $2}')
after=$(rd_cli LASTSAVE)
[ "$st" = ok ] && [ "$after" != "$before" ] || lm_die "快照失败（状态 $st），请查看日志：多为磁盘满、目录无写权限或 fork 内存不足"
lm_result ok "快照完成（耗时约 ${n}s）"
