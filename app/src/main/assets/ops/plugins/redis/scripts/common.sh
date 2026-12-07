# Redis / Valkey 插件共用函数：部署形态探测（宿主机 systemd / Docker 容器）与免交互认证。
#
# 密码来源按顺序：「配置连接」保存的 /etc/lightmux/ops/redis.conf（root 600）→
# 宿主机 redis.conf 的 requirepass → 容器启动参数 --requirepass / 环境变量 REDIS_PASSWORD / 容器内配置文件。
# 密码经 stdin 交给执行端，再以 REDISCLI_AUTH 环境变量传给 redis-cli，不出现在任何命令行参数里。

LM_OPS_CONF_DIR=/etc/lightmux/ops
RD_CONF="$LM_OPS_CONF_DIR/redis.conf"
RD_TMP="${LM_JOB_DIR:-${TMPDIR:-/tmp}}"
RD_ERRF="$RD_TMP/.lm_rd_err.$$"

lm_t() {
  __sec=$1; shift
  if lm_has timeout; then timeout "$__sec" "$@"; else "$@"; fi
}

rd_conf() {
  [ -r "$RD_CONF" ] || return 0
  sed -n "s/^$1=//p" "$RD_CONF" | head -n 1
}

rd_in_container() {
  grep -qE 'docker|containerd|kubepods|libpod|lxc' "/proc/$1/cgroup" 2>/dev/null
}

rd_host_pid() {
  for __n in redis-server valkey-server keydb-server; do
    for __p in $(pgrep -x "$__n" 2>/dev/null); do
      if ! rd_in_container "$__p"; then printf '%s\n' "$__p"; return 0; fi
    done
  done
  return 1
}

rd_host_service() {
  [ "$LM_INIT" = systemd ] || return 1
  for __s in redis-server redis valkey-server valkey keydb-server; do
    if systemctl list-unit-files "${__s}.service" 2>/dev/null | grep -q "^${__s}\.service"; then
      printf '%s\n' "$__s"; return 0
    fi
  done
  return 1
}

rd_host_bin() {
  for __b in redis-server valkey-server keydb-server /usr/local/bin/redis-server /usr/bin/redis-server; do
    if command -v "$__b" >/dev/null 2>&1; then command -v "$__b"; return 0; fi
  done
  return 1
}

# Redis 系容器：名字|镜像|状态。排除 exporter / 管理面板 / sentinel
rd_containers() {
  lm_has docker || return 0
  lm_t 8 docker ps -a --format '{{.Names}}|{{.Image}}|{{.State}}' 2>/dev/null \
    | grep -Ei '^[^|]*\|[^|]*(redis|valkey|keydb)[^|]*\|' \
    | grep -Eiv '\|[^|]*(exporter|insight|commander|sentinel|stack-browser|redisinsight)[^|]*\|'
}

# 设置 RD_MODE（host / docker / none）、RD_CTR、RD_SVC、RD_PID、RD_BIN
rd_detect() {
  RD_MODE=none; RD_CTR=""; RD_SVC=$(rd_host_service); RD_PID=$(rd_host_pid); RD_BIN=$(rd_host_bin)
  __target=$(rd_conf target)
  case "$__target" in
    ""|auto) ;;
    host) RD_MODE=host; return 0 ;;
    *) RD_MODE=docker; RD_CTR=$__target; return 0 ;;
  esac
  if [ -n "$RD_PID" ] || { [ -n "$RD_SVC" ] && systemctl is-active --quiet "$RD_SVC" 2>/dev/null; }; then
    RD_MODE=host; return 0
  fi
  __running=$(rd_containers | awk -F'|' '$3=="running"{print $1; exit}')
  if [ -n "$__running" ]; then RD_MODE=docker; RD_CTR=$__running; return 0; fi
  if [ -n "$RD_BIN" ] || [ -n "$RD_SVC" ]; then RD_MODE=host; return 0; fi
  __any=$(rd_containers | awk -F'|' 'NR==1{print $1}')
  if [ -n "$__any" ]; then RD_MODE=docker; RD_CTR=$__any; return 0; fi
  return 1
}

rd_mode_label() {
  case "$RD_MODE" in
    host) printf '宿主机%s\n' "${RD_SVC:+ · systemd $RD_SVC}" ;;
    docker) printf 'Docker · %s\n' "$RD_CTR" ;;
    *) printf '未部署\n' ;;
  esac
}

# 宿主机配置文件：systemd ExecStart 里的 .conf → 进程参数 → 常见路径
rd_host_cfg() {
  __c=""
  if [ -n "$RD_SVC" ]; then
    __c=$(systemctl show -p ExecStart "$RD_SVC" 2>/dev/null | tr ' ;' '\n\n' | grep -E '^/[^ ]*\.conf$' | head -n 1)
  fi
  if [ -z "$__c" ] && [ -n "$RD_PID" ]; then
    __c=$(tr '\0' '\n' < "/proc/$RD_PID/cmdline" 2>/dev/null | grep -E '\.conf$' | head -n 1)
  fi
  if [ -z "$__c" ] || [ ! -r "$__c" ]; then
    for __f in /etc/redis/redis.conf /etc/redis.conf /etc/redis/6379.conf /usr/local/etc/redis.conf /etc/valkey/valkey.conf /etc/keydb/keydb.conf; do
      [ -r "$__f" ] && { __c=$__f; break; }
    done
  fi
  [ -n "$__c" ] && [ -r "$__c" ] && printf '%s\n' "$__c"
}

# 配置文件里某个指令的第一个值（去引号）
rd_cfg_get() {
  [ -r "$1" ] || return 0
  awk -v k="$2" 'tolower($1)==k { $1=""; sub(/^ +/, ""); print; exit }' "$1" | sed 's/^"\(.*\)"$/\1/; s/^'"'"'\(.*\)'"'"'$/\1/'
}

# 容器启动参数（每行一个）
rd_ctr_args() {
  lm_t 8 docker inspect -f '{{.Path}}{{"\n"}}{{range .Args}}{{.}}{{"\n"}}{{end}}' "$RD_CTR" 2>/dev/null
}

# 参数串里某个 --opt 的值（支持 --opt v 与 sh -c "redis-server --opt v" 两种写法）
rd_arg_value() {
  rd_ctr_args | tr '\n' ' ' | sed -n "s/.*--$1[ =]\{1,\}\([^ ]*\).*/\1/p" | sed 's/^"\(.*\)"$/\1/; s/^'"'"'\(.*\)'"'"'$/\1/'
}

# 解析容器里的 $VAR / ${VAR} 引用
rd_ctr_env_expand() {
  case "$1" in
    \$\{*\}) __n=${1#\$\{}; __n=${__n%\}} ;;
    \$*) __n=${1#\$} ;;
    *) printf '%s\n' "$1"; return 0 ;;
  esac
  lm_t 8 docker exec "$RD_CTR" printenv "$__n" 2>/dev/null
}

rd_port() {
  __p=$(rd_conf port)
  if [ -z "$__p" ]; then
    if [ "$RD_MODE" = docker ]; then
      __p=$(rd_arg_value port)
    else
      __p=$(rd_cfg_get "$(rd_host_cfg)" port)
    fi
  fi
  printf '%s\n' "${__p:-6379}"
}

rd_host_addr() {
  __h=$(rd_conf host)
  if [ -z "$__h" ] && [ "$RD_MODE" = host ]; then
    __b=$(rd_cfg_get "$(rd_host_cfg)" bind)
    case " $__b " in
      *" 127.0.0.1 "*|"  "|*" * "*|*" 0.0.0.0 "*|*" -::* "*|*" ::* "*) __h=127.0.0.1 ;;
      *) __h=$(printf '%s' "$__b" | awk '{print $1}' | sed 's/^-//') ;;
    esac
  fi
  printf '%s\n' "${__h:-127.0.0.1}"
}

rd_password() {
  __pw=$(rd_conf password)
  [ -n "$__pw" ] && { printf '%s\n' "$__pw"; return 0; }
  if [ "$RD_MODE" = host ]; then
    rd_cfg_get "$(rd_host_cfg)" requirepass
    return 0
  fi
  __pw=$(rd_arg_value requirepass)
  if [ -n "$__pw" ]; then rd_ctr_env_expand "$__pw"; return 0; fi
  __pw=$(lm_t 8 docker exec "$RD_CTR" printenv REDIS_PASSWORD 2>/dev/null)
  [ -n "$__pw" ] && { printf '%s\n' "$__pw"; return 0; }
  # 容器内配置文件（参数里给了 .conf 路径，或官方镜像约定的路径）
  __cf=$(rd_ctr_args | grep -E '\.conf$' | head -n 1)
  lm_t 8 docker exec "$RD_CTR" sh -c 'for f in "$1" /usr/local/etc/redis/redis.conf /etc/redis/redis.conf /data/redis.conf; do [ -n "$f" ] && [ -r "$f" ] && { awk '"'"'tolower($1)=="requirepass"{ $1=""; sub(/^ +/, ""); print; exit }'"'"' "$f"; exit 0; }; done' sh "$__cf" 2>/dev/null \
    | sed 's/^"\(.*\)"$/\1/'
}

# 执行端脚本：stdin 第一行是密码（可为空），其余参数原样交给 redis-cli
RD_INNER='IFS= read -r pw || true
if [ -n "$pw" ]; then REDISCLI_AUTH=$pw; export REDISCLI_AUTH; fi
cli=$(command -v redis-cli 2>/dev/null || command -v valkey-cli 2>/dev/null || command -v keydb-cli 2>/dev/null)
if [ -z "$cli" ]; then echo "找不到 redis-cli" >&2; exit 127; fi
exec "$cli" "$@"'

# 初始化连接参数（每个脚本 rd_detect 之后调用一次）
rd_init() {
  RD_PORTN=$(rd_port)
  RD_HOSTN=$(rd_host_addr)
  RD_PW=$(rd_password)
  RD_USER=$(rd_conf user)
}

# 用法：rd_cli INFO / rd_cli CONFIG GET maxmemory。输出去掉 \r；错误写 $RD_ERRF
rd_cli() {
  __to=${RD_TIMEOUT:-15}
  if [ "$RD_MODE" = docker ]; then
    printf '%s\n' "$RD_PW" | lm_t "$__to" docker exec -i "$RD_CTR" sh -c "$RD_INNER" sh \
      -p "$RD_PORTN" ${RD_USER:+--user "$RD_USER"} "$@" 2>"$RD_ERRF" | tr -d '\r'
  else
    printf '%s\n' "$RD_PW" | lm_t "$__to" sh -c "$RD_INNER" sh \
      -h "$RD_HOSTN" -p "$RD_PORTN" ${RD_USER:+--user "$RD_USER"} "$@" 2>"$RD_ERRF" | tr -d '\r'
  fi
}

# PING 通且认证通过
rd_ping() {
  [ "$(RD_TIMEOUT=5 rd_cli PING 2>/dev/null | head -n 1)" = PONG ]
}

rd_err() {
  grep -v 'Warning' "$RD_ERRF" 2>/dev/null | tr '\n' ' ' | cut -c1-300
}

rd_cleanup() { rm -f "$RD_ERRF"; }

# CONFIG GET 单值（CONFIG 被 rename-command 禁用时输出空）
rd_cfg() {
  rd_cli CONFIG GET "$1" 2>/dev/null | sed -n 2p
}

rd_exec() {
  if [ "$RD_MODE" = docker ]; then lm_t 15 docker exec "$RD_CTR" "$@"; else lm_t 15 "$@"; fi
}

rd_ctr_state() {
  lm_t 8 docker inspect -f '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}|{{.RestartCount}}|{{.State.OOMKilled}}' "$RD_CTR" 2>/dev/null
}

rd_running() {
  if [ "$RD_MODE" = docker ]; then
    [ "$(rd_ctr_state | cut -d'|' -f1)" = running ]
  else
    [ -n "$(rd_host_pid)" ] && return 0
    [ -n "$RD_SVC" ] && systemctl is-active --quiet "$RD_SVC" 2>/dev/null
  fi
}

rd_human() {
  awk -v b="${1:-0}" 'BEGIN{ split("B KB MB GB TB", u, " "); i=1; while (b>=1024 && i<5) { b/=1024; i++ } printf (i==1 ? "%d%s" : "%.1f%s"), b, u[i] }'
}

# 等 PING 通（LOADING 加载数据期间会一直等），最多 $1 秒
rd_wait_ready() {
  __n=0
  while [ "$__n" -lt "${1:-60}" ]; do
    rd_ping && return 0
    sleep 2; __n=$((__n + 2))
  done
  return 1
}
