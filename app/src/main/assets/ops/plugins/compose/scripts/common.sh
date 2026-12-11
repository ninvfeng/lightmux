# Docker Compose 插件共用函数（POSIX sh）。

COMPOSE_DIRS_FILE="$HOME/.lightmux/ops/compose-dirs.conf"
COMPOSE_MODE=""
COMPOSE_VER=""

# 带超时执行，精简系统无 timeout 时退回直接跑
lm_t() {
  __t=$1; shift
  if lm_has timeout; then timeout "$__t" "$@"; else "$@"; fi
}

docker_ok() {
  lm_has docker && lm_t 10 docker info >/dev/null 2>&1
}

# 识别 Compose V2（docker compose）或 V1（docker-compose）
detect_compose() {
  COMPOSE_MODE=""
  COMPOSE_VER=""
  if lm_has docker && __v=$(lm_t 10 docker compose version --short 2>/dev/null) && [ -n "$__v" ]; then
    COMPOSE_MODE="v2"
    COMPOSE_VER="$__v"
    return 0
  fi
  if lm_has docker-compose && __v=$(lm_t 10 docker-compose version --short 2>/dev/null) && [ -n "$__v" ]; then
    COMPOSE_MODE="v1"
    COMPOSE_VER="$__v (v1)"
    return 0
  fi
  return 1
}

# 在指定项目目录执行 compose 命令：run_compose <dir> <args...>
run_compose() {
  __dir=$1; shift
  [ -d "$__dir" ] || return 20
  if [ "$COMPOSE_MODE" = "v2" ]; then
    (cd "$__dir" && docker compose "$@")
  elif [ "$COMPOSE_MODE" = "v1" ]; then
    (cd "$__dir" && docker-compose "$@")
  else
    return 20
  fi
}

# 带超时的 compose 执行（timeout 只能包外部命令，不能包 shell 函数）：run_compose_t <sec> <dir> <args...>
run_compose_t() {
  __sec=$1; __dir=$2; shift 2
  [ -d "$__dir" ] || return 20
  if [ "$COMPOSE_MODE" = "v2" ]; then
    (cd "$__dir" && lm_t "$__sec" docker compose "$@")
  elif [ "$COMPOSE_MODE" = "v1" ]; then
    (cd "$__dir" && lm_t "$__sec" docker-compose "$@")
  else
    return 20
  fi
}

# 支持预演的 compose 执行
lm_run_compose() {
  __dir=$1; shift
  if [ "$COMPOSE_MODE" = "v2" ]; then
    printf '+ (cd %s && docker compose %s)\n' "$__dir" "$*"
    if lm_is_dry; then return 0; fi
    (cd "$__dir" && docker compose "$@")
  elif [ "$COMPOSE_MODE" = "v1" ]; then
    printf '+ (cd %s && docker-compose %s)\n' "$__dir" "$*"
    if lm_is_dry; then return 0; fi
    (cd "$__dir" && docker-compose "$@")
  else
    return 20
  fi
}

# 查找目录下的 compose 配置文件
find_compose_file() {
  __d=$1
  for __f in compose.yaml compose.yml docker-compose.yml docker-compose.yaml; do
    if [ -f "$__d/$__f" ]; then
      printf '%s\n' "$__d/$__f"
      return 0
    fi
  done
  return 1
}

# 校验目录参数并确认包含 compose 文件
require_compose_dir() {
  __d=$1
  [ -n "$__d" ] || lm_die "请指定项目目录" 20
  [ -d "$__d" ] || lm_die "目录不存在：$__d" 20
  find_compose_file "$__d" >/dev/null 2>&1 || lm_die "目录 $__d 下未找到 compose.yaml 或 docker-compose.yml" 20
}

# 返回所有扫描根目录（默认常见目录 + 用户自定义目录）
scan_roots() {
  for __r in /opt /srv /data /data/docker "$HOME"; do
    [ -d "$__r" ] && printf '%s\n' "$__r"
  done
  if [ -r "$COMPOSE_DIRS_FILE" ]; then
    while IFS= read -r __r; do
      __r=$(printf '%s' "$__r" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
      [ -n "$__r" ] && [ -d "$__r" ] && printf '%s\n' "$__r"
    done < "$COMPOSE_DIRS_FILE"
  fi
}

# 把 docker ps 的 Ports 字段压缩成易读端口列表，例如 0.0.0.0:8080->80/tcp, :::8080->80/tcp => :8080->80
format_ports() {
  printf '%s' "$1" | tr ',' '\n' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//' \
    | sed -n 's/.*:\([0-9][0-9]*\)->\([0-9][0-9]*\)\/.*/:\1->\2/p' \
    | awk '!seen[$0]++' | paste -sd ',' - | sed 's/,/, /g'
}
