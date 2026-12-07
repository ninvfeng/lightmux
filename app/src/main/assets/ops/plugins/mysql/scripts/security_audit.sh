# 只读安全巡检：账号、网络暴露、危险参数、版本生命周期。不做任何修改。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }
ver=$(my_sql "SELECT VERSION()" 10) || { lm_check unknown login "无法登录，跳过安全巡检" "$(my_err)"; exit 0; }
echo "版本：$ver · 部署形态：$(my_mode_label)"

anon=$(my_sql "SELECT COUNT(*) FROM mysql.user WHERE user=''" 10 2>/dev/null)
if [ -z "$anon" ]; then lm_check unknown sec_anon "无权限读取 mysql.user，账号类检查跳过" "需要用 root 或有 mysql 库 SELECT 权限的账号"
elif [ "$anon" -gt 0 ]; then lm_check fail sec_anon "存在 ${anon} 个匿名账号" "任何人无需用户名即可登录。处理：DROP USER ''@'localhost'; DROP USER ''@'<主机名>';"
else lm_check ok sec_anon "没有匿名账号"; fi

empty=$(my_sql "SELECT CONCAT(user,'@',host) FROM mysql.user WHERE user<>'' AND (authentication_string='' OR authentication_string IS NULL) AND plugin NOT IN ('auth_socket','unix_socket') AND account_locked<>'Y'" 10 2>/dev/null \
  || my_sql "SELECT CONCAT(user,'@',host) FROM mysql.user WHERE user<>'' AND (authentication_string='' OR authentication_string IS NULL) AND plugin NOT IN ('auth_socket','unix_socket')" 10 2>/dev/null)
if [ -n "$empty" ]; then lm_check fail sec_empty_pw "存在空密码账号" "$(printf '%s' "$empty" | tr '\n' ' ')。处理：ALTER USER ... IDENTIFIED BY '强密码';"
elif [ -n "$anon" ]; then lm_check ok sec_empty_pw "没有空密码账号"; fi

rr=$(my_sql "SELECT host FROM mysql.user WHERE user='root' AND host NOT IN ('localhost','127.0.0.1','::1')" 10 2>/dev/null | tr '\n' ' ')
if [ -n "$rr" ]; then
  hint="建议禁用 root 远程登录，业务使用最小权限的独立账号"
  [ "$MY_MODE" = docker ] && hint="$hint（官方镜像默认创建 root@'%'，若容器端口只映射到 127.0.0.1 风险较低）"
  lm_check warn sec_root_remote "root 允许远程登录（$rr）" "$hint"
elif [ -n "$anon" ]; then lm_check ok sec_root_remote "root 仅限本机登录"; fi

wild=$(my_sql "SELECT CONCAT(user,'@',host) FROM mysql.user WHERE host='%' AND user<>'root' AND (Super_priv='Y' OR Grant_priv='Y' OR File_priv='Y')" 10 2>/dev/null | tr '\n' ' ')
[ -n "$wild" ] && lm_check warn sec_wild_priv "任意来源可登录的高权限账号：$wild" "拥有 SUPER / GRANT / FILE 权限的账号应限制来源 IP"

li=$(my_sql "SELECT @@local_infile" 5 2>/dev/null)
[ "$li" = 1 ] && lm_check warn sec_infile "local_infile 已开启" "可被利用读取客户端文件，不需要 LOAD DATA LOCAL 时设为 OFF"
sfp=$(my_sql "SELECT IFNULL(@@secure_file_priv,'NULL')" 5 2>/dev/null)
[ "$sfp" = "" ] && lm_check warn sec_file_priv "secure_file_priv 为空" "允许 SELECT ... INTO OUTFILE 写任意目录，建议设为专用目录或 NULL"

ba=$(my_sql "SELECT @@bind_address" 5 2>/dev/null)
port=$(my_sql "SELECT @@port" 5 2>/dev/null)
if [ "$MY_MODE" = docker ]; then
  pub=$(lm_t 8 docker port "$MY_CTR" 2>/dev/null | grep -E "^${port:-3306}/tcp" | grep -vE '127\.0\.0\.1|\[::1\]' | head -n 1)
  if [ -n "$pub" ]; then lm_check warn sec_expose "数据库端口对外映射：$pub" "确认防火墙 / 安全组只放行业务服务器；仅本机访问时映射到 127.0.0.1"
  else lm_check ok sec_expose "数据库端口未对外映射"; fi
else
  case "$ba" in
    ""|"*"|0.0.0.0|::) lm_check info sec_expose "监听所有网卡（bind_address=${ba:-*}，端口 $port）" "确认防火墙 / 安全组只放行业务服务器" ;;
    *) lm_check ok sec_expose "监听地址 $ba:$port" ;;
  esac
fi

ssl=$(my_sql "SELECT @@require_secure_transport" 5 2>/dev/null)
[ "$ssl" = 1 ] && lm_check ok sec_tls "已强制 TLS 连接" || lm_check info sec_tls "未强制 TLS 连接" "跨机房 / 公网访问时建议开启 require_secure_transport"

if ps -eo args 2>/dev/null | grep -v grep | grep -q -- '--skip-grant-tables'; then
  lm_check fail sec_skip_grant "检测到 --skip-grant-tables 启动参数" "任何人可免密登录！处理完密码问题后立即去掉该参数并重启"
fi
if [ "$MY_MODE" = host ] && [ -n "$MY_PID" ]; then
  u=$(ps -o user= -p "$MY_PID" 2>/dev/null | tr -d ' ')
  [ "$u" = root ] && lm_check warn sec_run_root "mysqld 以 root 用户运行" "应以 mysql 用户运行，降低被利用后的影响面"
fi

case "$ver" in
  *MariaDB*)
    mv=$(printf '%s' "$ver" | awk -F. '{printf "%d%02d", $1, $2}')
    if [ "$mv" -lt 1011 ]; then lm_check warn sec_eol "MariaDB $ver 已停止维护或临近停止" "建议规划升级到 10.11 / 11.4 LTS"; else lm_check ok sec_eol "MariaDB 版本在维护期内"; fi ;;
  5.*) lm_check warn sec_eol "MySQL $ver 已停止维护" "5.7 已于 2023-10 EOL，不再有安全补丁，建议升级到 8.4 LTS" ;;
  8.0.*) lm_check warn sec_eol "MySQL 8.0 已停止维护" "8.0 已于 2026-04 EOL，建议规划升级到 8.4 LTS" ;;
  *) lm_check ok sec_eol "MySQL 版本在维护期内" ;;
esac
exit 0
