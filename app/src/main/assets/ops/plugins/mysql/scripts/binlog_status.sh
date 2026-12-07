# binlog 占用与保留策略
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
on=$(my_sql "SELECT @@log_bin" 10) || { echo "无法登录：$(my_err)"; exit 1; }
if [ "$on" != 1 ]; then echo "未开启 binlog"; exit 0; fi
echo "### 保留策略"
my_sql "SHOW GLOBAL VARIABLES WHERE Variable_name IN ('binlog_expire_logs_seconds','expire_logs_days','max_binlog_size','binlog_format','sync_binlog')" 10
echo
echo "### binlog 文件"
logs=$(my_sql "SHOW BINARY LOGS" 15)
printf '%s\n' "$logs" | tail -n 30
cnt=$(printf '%s\n' "$logs" | grep -c .)
total=$(printf '%s\n' "$logs" | awk -F'\t' '{s+=$2} END{print s+0}')
echo
echo "共 $cnt 个，合计 $(my_human "$total")。空间紧张时可用「清理 binlog」删除 N 天前的文件（先确认所有从库已追上）。"
