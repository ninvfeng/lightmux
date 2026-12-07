# 触发 AOF 重写，压缩 AOF 文件
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || lm_die "未检测到 Redis" 20
rd_init
rd_ping || lm_die "无法连接 Redis：$(rd_err)" 20
aof=$(rd_cli INFO persistence | awk -F: '$1=="aof_enabled"{print $2}')
[ "$aof" = 1 ] || { lm_result ok "未开启 AOF，无需重写"; exit 10; }
lm_step "BGREWRITEAOF"
lm_run rd_cli BGREWRITEAOF || lm_die "触发失败"
lm_is_dry && { lm_result ok "预演结束"; exit 0; }
n=0
while [ "$n" -lt 900 ]; do
  sleep 2; n=$((n + 2))
  prog=$(rd_cli INFO persistence | awk -F: '$1=="aof_rewrite_in_progress"{print $2}')
  sched=$(rd_cli INFO persistence | awk -F: '$1=="aof_rewrite_scheduled"{print $2}')
  [ "$prog" = 0 ] && [ "$sched" = 0 ] && break
done
st=$(rd_cli INFO persistence | awk -F: '$1=="aof_last_bgrewrite_status"{print $2}')
[ "$st" = ok ] || lm_die "AOF 重写失败（状态 $st），请查看日志"
lm_result ok "AOF 重写完成"
