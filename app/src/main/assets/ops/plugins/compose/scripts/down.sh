# 停止并移除 Compose 项目容器与网络（danger 动作，默认保留数据卷）。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
docker_ok || lm_die "Docker 守护进程未运行或无响应" 20
require_compose_dir "$LM_PARAM_DIR"

lm_step "停止并下线服务栈 ($LM_PARAM_DIR)"
if [ "$LM_PARAM_VOLUMES" = "true" ]; then
  lm_warn "已勾选删除命名数据卷（-v）"
  lm_run_compose "$LM_PARAM_DIR" down -v || lm_die "down -v 执行失败"
  lm_result ok "项目已停止并删除数据卷：$LM_PARAM_DIR"
else
  lm_run_compose "$LM_PARAM_DIR" down || lm_die "down 执行失败"
  lm_result ok "项目已停止（数据卷已保留）：$LM_PARAM_DIR"
fi
