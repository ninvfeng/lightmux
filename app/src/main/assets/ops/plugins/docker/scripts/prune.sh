# 清理无用数据：已停止的容器、悬空镜像、未使用的网络与构建缓存。**不动数据卷**。
. "$LM_PLUGIN_DIR/scripts/common.sh"
docker_ok || lm_die "Docker 未运行" 20
lm_step "清理前占用"
lm_t 30 docker system df
flag=""
[ "${LM_PARAM_ALL_IMAGES:-false}" = true ] && flag="-a"
if lm_is_dry; then
  lm_log "将删除的已停止容器："
  docker ps -a --filter status=exited --filter status=created --format '  {{.Names}}（{{.Status}}）'
  lm_result ok "预演完成：确认后执行 docker system prune -f $flag（数据卷不受影响）"
  exit 0
fi
lm_step "执行清理"
# shellcheck disable=SC2086
lm_run docker system prune -f $flag || lm_die "清理失败"
lm_step "清理后占用"
docker system df
df -hP "$(docker info --format '{{.DockerRootDir}}' 2>/dev/null || echo /var/lib/docker)" 2>/dev/null
lm_result ok "清理完成"
