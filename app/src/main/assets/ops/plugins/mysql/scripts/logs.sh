# 错误日志：容器看 docker logs，宿主机看 log_error 文件，写到 stderr 的看 journald
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
n=${LM_PARAM_LINES:-200}
kw=${LM_PARAM_KEYWORD:-}

out() { if [ -n "$kw" ]; then grep -i -- "$kw" | tail -n "$n"; else tail -n "$n"; fi; }

if [ "$MY_MODE" = docker ]; then
  echo "### docker logs $MY_CTR（最近 $n 行${kw:+，过滤 $kw}）"
  lm_t 15 docker logs --tail "$((n * 5))" "$MY_CTR" 2>&1 | out
  exit 0
fi
dd=$(my_sql "SELECT @@datadir" 5 2>/dev/null)
lf=$(my_sql "SELECT @@log_error" 5 2>/dev/null)
case "$lf" in ./*|[!/]*) [ -n "$lf" ] && [ "$lf" != stderr ] && lf="${dd%/}/${lf#./}" ;; esac
if [ -z "$lf" ] || [ ! -r "$lf" ]; then
  for c in /var/log/mysql/error.log /var/log/mysqld.log /var/log/mariadb/mariadb.log /var/log/mysql/mysqld.log; do
    [ -r "$c" ] && { lf=$c; break; }
  done
fi
if [ -n "$lf" ] && [ -r "$lf" ]; then
  echo "### $lf（最近 $n 行${kw:+，过滤 $kw}）"
  tail -n "$((n * 5))" "$lf" | out
elif [ -n "$MY_SVC" ] && lm_has journalctl; then
  echo "### journalctl -u $MY_SVC（最近 $n 行${kw:+，过滤 $kw}）"
  journalctl -u "$MY_SVC" -n "$((n * 5))" --no-pager -o short-iso 2>&1 | out
else
  echo "找不到错误日志文件"
fi
