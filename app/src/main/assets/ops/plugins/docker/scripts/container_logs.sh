. "$LM_PLUGIN_DIR/scripts/common.sh"
name=$LM_PARAM_NAME
[ -n "$name" ] || lm_die "没有指定容器" 20
n=${LM_PARAM_LINES:-200}
lm_t 20 docker logs --tail "$n" --timestamps "$name" 2>&1
exit 0
