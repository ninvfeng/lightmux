# 重启整个 Compose 项目或指定服务。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
docker_ok || lm_die "Docker 守护进程未运行或无响应" 20
require_compose_dir "$LM_PARAM_DIR"

svc=$(printf '%s' "${LM_PARAM_SERVICE:-}" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')

lm_step "校验 Compose 配置"
if ! err=$(run_compose "$LM_PARAM_DIR" config --quiet 2>&1); then
  printf '%s\n' "$err"
  lm_die "Compose 配置校验失败，未执行重启" 20
fi

if [ -n "$svc" ]; then
  lm_step "重启服务：$svc"
  lm_run_compose "$LM_PARAM_DIR" restart "$svc" || lm_die "重启服务 $svc 失败"
  lm_result ok "服务 $svc 已重启"
else
  lm_step "重启全部服务 ($LM_PARAM_DIR)"
  lm_run_compose "$LM_PARAM_DIR" restart || lm_die "重启项目失败"
  lm_result ok "Compose 项目已重启：$LM_PARAM_DIR"
fi
