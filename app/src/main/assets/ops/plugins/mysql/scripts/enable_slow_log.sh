# 开启慢查询日志。MySQL 8 用 SET PERSIST 写入 mysqld-auto.cnf，重启后仍生效；MariaDB / 5.7 只能运行时生效。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || lm_die "未检测到 MySQL / MariaDB" 20
lqt=${LM_PARAM_LONG_QUERY_TIME:-1}

cur=$(my_sql "SELECT @@slow_query_log, @@long_query_time" 10) || lm_die "无法登录：$(my_err)" 20
on=$(printf '%s' "$cur" | cut -f1); clqt=$(printf '%s' "$cur" | cut -f2)
if [ "$on" = 1 ] && awk -v a="$clqt" -v b="$lqt" 'BEGIN{exit !(a+0==b+0)}'; then
  lm_result ok "慢查询日志已开启（阈值 ${lqt}s）"; exit 10
fi

ver=$(my_sql "SELECT VERSION()" 10)
scope=GLOBAL
case "$ver" in *MariaDB*) ;; 8.*|9.*) scope=PERSIST ;; esac

lm_step "开启慢查询日志（阈值 ${lqt}s，SET $scope）"
lm_run my_sql "SET $scope slow_query_log=ON; SET $scope long_query_time=$lqt" 10 || lm_die "设置失败：$(my_err)"
[ "$scope" = GLOBAL ] && lm_warn "该版本只能运行时生效，重启后会恢复。需要长期开启请在 my.cnf [mysqld] 段加 slow_query_log=1 与 long_query_time=$lqt"
file=$(my_sql "SELECT @@slow_query_log_file" 10)
lm_result ok "已开启慢查询日志，文件：$file"
