. "$LM_PLUGIN_DIR/scripts/common.sh"
name=$LM_PARAM_NAME
[ -n "$name" ] || lm_die "没有指定容器" 20
lm_step "重启容器 $name"
lm_run docker restart "$name" || lm_die "重启 $name 失败"
sleep 2
st=$(docker ps -a --filter "name=^/${name}\$" --format '{{.Status}}')
lm_log "当前状态：$st"
case "$st" in
  Up*) lm_result ok "容器 $name 已重启：$st" ;;
  *) lm_log "最近日志："; docker logs --tail 30 "$name" 2>&1; lm_die "容器 $name 重启后未保持运行：$st" ;;
esac
