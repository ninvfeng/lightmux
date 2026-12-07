# 日志：容器看 docker logs，宿主机看 logfile，未配置文件时看 journald
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
n=${LM_PARAM_LINES:-200}
kw=${LM_PARAM_KEYWORD:-}
out() { if [ -n "$kw" ]; then grep -i -- "$kw" | tail -n "$n"; else tail -n "$n"; fi; }
if [ "$RD_MODE" = docker ]; then
  echo "### docker logs $RD_CTR（最近 $n 行${kw:+，过滤 $kw}）"
  lm_t 15 docker logs --tail "$((n * 5))" "$RD_CTR" 2>&1 | out
  exit 0
fi
rd_init
lf=$(rd_cfg logfile)
[ -z "$lf" ] && lf=$(rd_cfg_get "$(rd_host_cfg)" logfile)
if [ -n "$lf" ] && [ -r "$lf" ]; then
  echo "### $lf（最近 $n 行${kw:+，过滤 $kw}）"
  tail -n "$((n * 5))" "$lf" | out
elif [ -n "$RD_SVC" ] && lm_has journalctl; then
  echo "### journalctl -u $RD_SVC（最近 $n 行${kw:+，过滤 $kw}）"
  journalctl -u "$RD_SVC" -n "$((n * 5))" --no-pager -o short-iso 2>&1 | out
else
  echo "找不到日志：logfile 未配置且没有 systemd 服务"
fi
