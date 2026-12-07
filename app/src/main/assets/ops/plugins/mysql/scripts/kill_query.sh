# 终止某个会话正在执行的 SQL（KILL QUERY，只中止语句，不断开连接）
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
id=${LM_PARAM_ID:-}
case "$id" in ''|*[!0-9]*) lm_die "会话 ID 必须是数字" 20 ;; esac
my_detect || lm_die "未检测到 MySQL / MariaDB" 20

info=$(my_sql "SELECT user, host, db, command, time, LEFT(REPLACE(IFNULL(info,''),CHAR(10),' '),200) FROM information_schema.processlist WHERE id=$id" 10) || lm_die "无法登录：$(my_err)" 20
[ -n "$info" ] || { lm_result ok "会话 $id 已不存在"; exit 10; }
lm_log "会话 $id：$info"
lm_step "KILL QUERY $id"
lm_run my_sql "KILL QUERY $id" 10 || lm_die "终止失败：$(my_err)"
lm_result ok "已终止会话 $id 的当前语句"
