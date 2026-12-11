# 一键启动 / 上线 Compose 服务栈：先校验配置再 up -d。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
docker_ok || lm_die "Docker 守护进程未运行或无响应" 20
require_compose_dir "$LM_PARAM_DIR"

lm_step "校验 Compose 配置"
if ! err=$(run_compose "$LM_PARAM_DIR" config --quiet 2>&1); then
  printf '%s\n' "$err"
  lm_die "Compose 配置校验失败，已中止启动" 20
fi
lm_log "配置校验通过"

lm_step "启动服务栈 ($LM_PARAM_DIR)"
lm_progress 30

set -- up -d
[ "$LM_PARAM_REMOVE_ORPHANS" = "true" ] && set -- "$@" --remove-orphans
[ "$LM_PARAM_BUILD" = "true" ] && set -- "$@" --build

lm_run_compose "$LM_PARAM_DIR" "$@" || lm_die "启动失败，请查看输出或错误日志"
lm_progress 90

if ! lm_is_dry; then
  lm_step "当前服务状态"
  run_compose "$LM_PARAM_DIR" ps 2>&1 || true
fi
lm_progress 100
lm_result ok "Compose 服务栈已启动：$LM_PARAM_DIR"
