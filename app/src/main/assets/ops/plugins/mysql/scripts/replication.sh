# 复制详情：从库状态 + 本机 binlog 位点
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
echo "### 从库状态"
out=$(my_sqlv 'SHOW REPLICA STATUS\G' 15 2>/dev/null || my_sqlv 'SHOW SLAVE STATUS\G' 15)
if [ -n "$out" ]; then printf '%s\n' "$out"; else echo "本实例不是从库"; fi
echo
echo "### 本机 binlog 位点"
my_sqlv 'SHOW BINARY LOG STATUS\G' 10 2>/dev/null || my_sqlv 'SHOW MASTER STATUS\G' 10 2>/dev/null || echo "未开启 binlog"
echo
echo "### 已连接的从库"
my_sql "SELECT id, user, host, time, state FROM information_schema.processlist WHERE command LIKE 'Binlog Dump%'" 10
