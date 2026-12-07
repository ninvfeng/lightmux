# MySQL / MariaDB 插件共用函数：部署形态探测（宿主机 systemd / Docker 容器）与免交互登录。
#
# 登录凭据按顺序尝试，全程不把密码放到命令行参数上（ps 能看到）：
#   1. 「配置登录账号」保存的 /etc/lightmux/ops/mysql.conf（root 600）
#   2. Docker 容器：容器环境变量 MYSQL_ROOT_PASSWORD / MARIADB_ROOT_PASSWORD（含 *_FILE）
#   3. 宿主机：root 的 unix_socket 免密 / ~/.my.cnf，失败再试 /etc/mysql/debian.cnf

LM_OPS_CONF_DIR=/etc/lightmux/ops
MY_CONF="$LM_OPS_CONF_DIR/mysql.conf"
MY_TMP="${LM_JOB_DIR:-${TMPDIR:-/tmp}}"
MY_ERRF="$MY_TMP/.lm_my_err.$$"

lm_t() {
  __sec=$1; shift
  if lm_has timeout; then timeout "$__sec" "$@"; else "$@"; fi
}

# 读保存的配置（key=value 一行一项）。不 source：密码里有 $ ` 也不会被当成代码执行
my_conf() {
  [ -r "$MY_CONF" ] || return 0
  sed -n "s/^$1=//p" "$MY_CONF" | head -n 1
}

# 进程是否跑在容器里：宿主机能看到容器内的 mysqld，按 cgroup 区分，免得把容器实例当成宿主机服务
my_in_container() {
  grep -qE 'docker|containerd|kubepods|libpod|lxc' "/proc/$1/cgroup" 2>/dev/null
}

my_host_pid() {
  for __n in mysqld mariadbd; do
    for __p in $(pgrep -x "$__n" 2>/dev/null); do
      if ! my_in_container "$__p"; then printf '%s\n' "$__p"; return 0; fi
    done
  done
  return 1
}

my_host_bin() {
  for __b in mysqld mariadbd /usr/sbin/mysqld /usr/sbin/mariadbd /usr/libexec/mysqld /usr/local/mysql/bin/mysqld; do
    if command -v "$__b" >/dev/null 2>&1; then command -v "$__b"; return 0; fi
    if [ -x "$__b" ]; then printf '%s\n' "$__b"; return 0; fi
  done
  return 1
}

my_host_service() {
  [ "$LM_INIT" = systemd ] || return 1
  for __s in mysqld mysql mariadb; do
    if systemctl list-unit-files "${__s}.service" 2>/dev/null | grep -q "^${__s}\.service"; then
      printf '%s\n' "$__s"; return 0
    fi
  done
  return 1
}

# 列出 MySQL 系容器：名字|镜像|状态。排除 exporter、管理面板这类「名字里带 mysql」但不是数据库的镜像
my_containers() {
  lm_has docker || return 0
  lm_t 8 docker ps -a --format '{{.Names}}|{{.Image}}|{{.State}}' 2>/dev/null \
    | grep -Ei '^[^|]*\|[^|]*(mysql|mariadb|percona)[^|]*\|' \
    | grep -Eiv '\|[^|]*(exporter|phpmyadmin|adminer|router|proxy|backup|shell)[^|]*\|'
}

# 探测部署形态，设置 MY_MODE（host / docker / none）、MY_CTR、MY_SVC、MY_BIN、MY_PID
my_detect() {
  MY_MODE=none; MY_CTR=""; MY_SVC=$(my_host_service); MY_BIN=$(my_host_bin); MY_PID=$(my_host_pid)
  __target=$(my_conf target)
  case "$__target" in
    ""|auto) ;;
    host) MY_MODE=host; return 0 ;;
    *) MY_MODE=docker; MY_CTR=$__target; return 0 ;;
  esac
  # 优先级：宿主机运行中 > 容器运行中 > 宿主机已安装 > 容器已停止
  if [ -n "$MY_PID" ] || { [ -n "$MY_SVC" ] && systemctl is-active --quiet "$MY_SVC" 2>/dev/null; }; then
    MY_MODE=host; return 0
  fi
  __running=$(my_containers | awk -F'|' '$3=="running"{print $1; exit}')
  if [ -n "$__running" ]; then MY_MODE=docker; MY_CTR=$__running; return 0; fi
  if [ -n "$MY_BIN" ] || [ -n "$MY_SVC" ]; then MY_MODE=host; return 0; fi
  __any=$(my_containers | awk -F'|' 'NR==1{print $1}')
  if [ -n "$__any" ]; then MY_MODE=docker; MY_CTR=$__any; return 0; fi
  return 1
}

my_mode_label() {
  case "$MY_MODE" in
    host) printf '宿主机%s\n' "${MY_SVC:+ · systemd $MY_SVC}" ;;
    docker) printf 'Docker · %s\n' "$MY_CTR" ;;
    *) printf '未部署\n' ;;
  esac
}

# option 文件里的值：含双引号就用单引号包，反斜杠按 MySQL 规则转义
my__quote() {
  __v=$(printf '%s' "$1" | sed 's/\\/\\\\/g')
  case "$__v" in
    *'"'*) printf "'%s'" "$__v" ;;
    *) printf '"%s"' "$__v" ;;
  esac
}

# 保存的账号 → [client] 段。没保存时输出空，由执行端兜底
my_cnf_text() {
  __u=$(my_conf user); __pw=$(my_conf password); __h=$(my_conf host); __P=$(my_conf port)
  [ -n "$__u$__pw$__h$__P" ] || return 0
  printf '[client]\n'
  [ -n "$__u" ] && printf 'user=%s\n' "$__u"
  [ -n "$__pw" ] && printf 'password=%s\n' "$(my__quote "$__pw")"
  [ -n "$__h" ] && printf 'host=%s\n' "$__h"
  [ -n "$__P" ] && printf 'port=%s\n' "$__P"
  return 0
}

# 在执行端（宿主机或容器内）跑的小脚本：stdin 是 option 文件内容，$1 是 SQL。
# 密码只落在 600 的临时文件里，用完即删。
MY_INNER='umask 077
f="${TMPDIR:-/tmp}/.lm_my_$$.cnf"
cat > "$f"
if [ ! -s "$f" ]; then
  pw="${MYSQL_ROOT_PASSWORD:-${MARIADB_ROOT_PASSWORD:-}}"
  if [ -z "$pw" ]; then
    for pf in "${MYSQL_ROOT_PASSWORD_FILE:-}" "${MARIADB_ROOT_PASSWORD_FILE:-}"; do
      if [ -n "$pf" ] && [ -r "$pf" ]; then pw=$(cat "$pf"); break; fi
    done
  fi
  if [ -n "$pw" ]; then
    q=$(printf "%s" "$pw" | sed "s/\\\\/\\\\\\\\/g")
    case "$q" in *\"*) printf "[client]\nuser=root\npassword=%s\n" "'"'"'$q'"'"'" ;; *) printf "[client]\nuser=root\npassword=\"%s\"\n" "$q" ;; esac > "$f"
  fi
fi
cli=$(command -v mariadb 2>/dev/null || command -v mysql 2>/dev/null)
if [ -z "$cli" ]; then echo "找不到 mysql / mariadb 客户端" >&2; rm -f "$f"; exit 127; fi
n=-N; [ "${2:-}" = v ] && n=--column-names
if [ -s "$f" ]; then "$cli" --defaults-extra-file="$f" --connect-timeout=5 "$n" -B -e "$1"; rc=$?
else "$cli" --connect-timeout=5 "$n" -B -e "$1"; rc=$?; fi
rm -f "$f"
exit $rc'

# 执行 SQL，结果（制表符分隔、无表头）输出到 stdout，错误写 $MY_ERRF。用法：my_sql "SELECT 1" [超时秒]
my_sql() {
  __to=${2:-20}
  if [ "$MY_MODE" = docker ]; then
    my_cnf_text | lm_t "$__to" docker exec -i "$MY_CTR" sh -c "$MY_INNER" sh "$1" "${MY_COLS:-}" 2>"$MY_ERRF"
    return $?
  fi
  __rc=0
  my_cnf_text | lm_t "$__to" sh -c "$MY_INNER" sh "$1" "${MY_COLS:-}" 2>"$MY_ERRF" || __rc=$?
  # Debian / Ubuntu 的维护账号：root 走密码登录、又没在 App 里配置账号时的兜底
  if [ "$__rc" -ne 0 ] && [ -z "$(my_conf user)" ] && [ -r /etc/mysql/debian.cnf ]; then
    lm_t "$__to" sh -c "$MY_INNER" sh "$1" "${MY_COLS:-}" < /etc/mysql/debian.cnf 2>"$MY_ERRF"
    return $?
  fi
  return "$__rc"
}

# 竖排输出（SQL 以 \G 结尾）要保留字段名：-N 会把「Key: value」里的 Key 也去掉
my_sqlv() {
  MY_COLS=v; my_sql "$@"; __rv=$?; MY_COLS=""
  return "$__rv"
}

# 最近一次 my_sql 的错误（去掉无关的 Warning 行）
my_err() {
  grep -v '^mysql: \[Warning\]' "$MY_ERRF" 2>/dev/null | tr '\n' ' ' | cut -c1-300
}

my_cleanup() { rm -f "$MY_ERRF"; }

# 在服务所在环境里跑一条普通命令（df、tail 日志等）
my_exec() {
  if [ "$MY_MODE" = docker ]; then lm_t 15 docker exec "$MY_CTR" "$@"; else lm_t 15 "$@"; fi
}

# 容器状态：running|healthy|重启次数
my_ctr_state() {
  lm_t 8 docker inspect -f '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}|{{.RestartCount}}' "$MY_CTR" 2>/dev/null
}

# 服务进程是否在运行（不代表能登录）
my_running() {
  if [ "$MY_MODE" = docker ]; then
    [ "$(my_ctr_state | cut -d'|' -f1)" = running ]
  else
    [ -n "$(my_host_pid)" ] && return 0
    [ -n "$MY_SVC" ] && systemctl is-active --quiet "$MY_SVC" 2>/dev/null
  fi
}

# 字节数 → 人类可读
my_human() {
  awk -v b="${1:-0}" 'BEGIN{ split("B KB MB GB TB", u, " "); i=1; while (b>=1024 && i<5) { b/=1024; i++ } printf (i==1 ? "%d%s" : "%.1f%s"), b, u[i] }'
}

# 等服务能登录，最多 $1 秒
my_wait_ready() {
  __n=0
  while [ "$__n" -lt "${1:-60}" ]; do
    if my_sql "SELECT 1" 5 >/dev/null 2>&1; then return 0; fi
    sleep 2; __n=$((__n + 2))
  done
  return 1
}

# 服务端可执行文件（宿主机或容器内），用于配置校验
my_server_bin_in_env() {
  if [ "$MY_MODE" = docker ]; then
    lm_t 8 docker exec "$MY_CTR" sh -c 'command -v mariadbd || command -v mysqld' 2>/dev/null
  else
    printf '%s\n' "$MY_BIN"
  fi
}

# 校验配置：mysqld --help --verbose 会完整解析配置文件，有未知参数 / 语法错误时报 ERROR 并非 0 退出。
# 输出错误行，返回 0 = 通过，1 = 有错误，2 = 无法校验
my_validate_config() {
  __sb=$(my_server_bin_in_env)
  [ -n "$__sb" ] || return 2
  __out=$(my_exec "$__sb" --help --verbose --user=mysql 2>&1 >/dev/null)
  __rc=$?
  if [ "$__rc" -ne 0 ] || printf '%s' "$__out" | grep -q '\[ERROR\]'; then
    printf '%s\n' "$__out" | grep -E 'ERROR|unknown' | head -n 3
    return 1
  fi
  return 0
}
