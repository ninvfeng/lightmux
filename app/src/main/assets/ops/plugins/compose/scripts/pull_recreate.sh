# 拉取最新镜像并重建容器（pull && up -d）。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
docker_ok || lm_die "Docker 守护进程未运行或无响应" 20
require_compose_dir "$LM_PARAM_DIR"

svc=$(printf '%s' "${LM_PARAM_SERVICE:-}" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')

lm_step "校验 Compose 配置"
if ! err=$(run_compose "$LM_PARAM_DIR" config --quiet 2>&1); then
  printf '%s\n' "$err"
  lm_die "Compose 配置校验失败，已中止更新" 20
fi
lm_progress 15

lm_step "拉取最新镜像"
if [ -n "$svc" ]; then
  lm_run_compose "$LM_PARAM_DIR" pull "$svc" || lm_die "拉取服务 $svc 镜像失败"
else
  lm_run_compose "$LM_PARAM_DIR" pull || lm_die "拉取镜像失败"
fi
lm_progress 65

lm_step "重建并启动容器"
if [ -n "$svc" ]; then
  lm_run_compose "$LM_PARAM_DIR" up -d --no-deps "$svc" || lm_die "重建服务 $svc 失败"
  lm_progress 100
  lm_result ok "服务 $svc 已拉取并重建完成"
else
  lm_run_compose "$LM_PARAM_DIR" up -d || lm_die "重建服务栈失败"
  lm_progress 100
  lm_result ok "Compose 服务栈已拉取并重建完成：$LM_PARAM_DIR"
fi
