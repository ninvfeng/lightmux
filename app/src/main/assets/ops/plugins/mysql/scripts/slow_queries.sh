# 慢 SQL 分析：performance_schema 按总耗时排行（MySQL 5.7+），再附慢日志末尾
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
n=${LM_PARAM_TOP:-15}

echo "### 按总耗时排行的 SQL（performance_schema，自上次重启以来）"
echo "次数	总耗时(s)	平均(s)	扫描行数	SQL"
if ! my_sql "SELECT COUNT_STAR, ROUND(SUM_TIMER_WAIT/1000000000000,2), ROUND(AVG_TIMER_WAIT/1000000000000,3), SUM_ROWS_EXAMINED, LEFT(REPLACE(DIGEST_TEXT,CHAR(10),' '),200) FROM performance_schema.events_statements_summary_by_digest WHERE DIGEST_TEXT IS NOT NULL ORDER BY SUM_TIMER_WAIT DESC LIMIT $n" 20; then
  echo "（performance_schema 不可用：$(my_err)。MariaDB 默认关闭 performance_schema，可直接看下方慢日志）"
fi

on=$(my_sql "SELECT @@slow_query_log" 5 2>/dev/null)
f=$(my_sql "SELECT @@slow_query_log_file" 5 2>/dev/null)
dd=$(my_sql "SELECT @@datadir" 5 2>/dev/null)
echo
if [ "$on" != 1 ]; then echo "### 慢查询日志未开启（可在面板点「开启慢日志」）"; exit 0; fi
case "$f" in /*) ;; *) f="${dd%/}/$f" ;; esac
echo "### 慢日志最近记录：$f"
my_exec tail -n 80 "$f" 2>&1
