# 当前会话：非 Sleep 的按运行时长倒序，再按来源统计连接数
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
echo "### 活跃会话（非 Sleep，按时长倒序）"
echo "ID	用户	来源	库	命令	秒	状态	SQL"
my_sql "SELECT id, user, SUBSTRING_INDEX(host,':',1), IFNULL(db,'-'), command, time, IFNULL(NULLIF(state,''),'-'), LEFT(REPLACE(IFNULL(info,'-'),CHAR(10),' '),160) FROM information_schema.processlist WHERE command<>'Sleep' AND id<>CONNECTION_ID() ORDER BY time DESC LIMIT 50" 15 || { echo "查询失败：$(my_err)"; exit 1; }
echo
echo "### 连接来源统计（含 Sleep）"
echo "用户	来源	连接数	其中Sleep"
my_sql "SELECT user, SUBSTRING_INDEX(host,':',1) h, COUNT(*) c, SUM(command='Sleep') FROM information_schema.processlist GROUP BY user, h ORDER BY c DESC LIMIT 20" 15
echo
echo "### 运行中的事务"
my_sql "SELECT trx_mysql_thread_id, trx_state, trx_started, TIMESTAMPDIFF(SECOND, trx_started, NOW()), trx_rows_locked, LEFT(IFNULL(trx_query,''),120) FROM information_schema.innodb_trx ORDER BY trx_started LIMIT 20" 15 2>/dev/null
