# 切换要管理的实例：auto（自动探测）/ host（宿主机服务）/ 容器名。只改 target，保留已保存的账号。
. "$LM_PLUGIN_DIR/scripts/common.sh"
t=${LM_PARAM_TARGET:-auto}
cur=$(rd_conf target)
[ "${cur:-auto}" = "$t" ] && { lm_result ok "已经是 $t"; exit 10; }
case "$t" in
  auto|host) ;;
  *) lm_t 8 docker inspect "$t" >/dev/null 2>&1 || lm_die "找不到容器 $t" 20 ;;
esac
lm_step "切换到 $t"
lm_is_dry && { lm_result ok "预演结束"; exit 0; }
umask 077
mkdir -p "$LM_OPS_CONF_DIR" || lm_die "无法创建目录" 20
{
  [ -r "$RD_CONF" ] && grep -v '^target=' "$RD_CONF"
  [ "$t" != auto ] && printf 'target=%s\n' "$t"
  true
} > "$RD_CONF.new" && mv -f "$RD_CONF.new" "$RD_CONF" || lm_die "保存失败"
lm_result ok "已切换为：$t"
