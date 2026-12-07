# 配置登录账号：先用新账号试登录，成功才保存到 /etc/lightmux/ops/mysql.conf（root 600）。
# 密码不回显、不进命令行参数。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap 'my_cleanup; rm -f "$NEW"' EXIT

target=$(my_conf target)
if [ "${LM_PARAM_CLEAR:-false}" = true ]; then
  [ -e "$MY_CONF" ] || { lm_result ok "没有已保存的账号"; exit 10; }
  lm_step "清除已保存的账号"
  if ! lm_is_dry; then
    if [ -n "$target" ] && [ "$target" != auto ]; then
      umask 077; printf 'target=%s\n' "$target" > "$MY_CONF" || lm_die "写入失败"
    else
      rm -f "$MY_CONF" || lm_die "删除失败"
    fi
  fi
  lm_result ok "已清除，改回自动探测凭据"
  exit 0
fi

user=${LM_PARAM_USER:-}
[ -n "$user" ] || lm_die "请填写用户名" 20

umask 077
mkdir -p "$LM_OPS_CONF_DIR" || lm_die "无法创建 $LM_OPS_CONF_DIR" 20
NEW="$LM_OPS_CONF_DIR/.mysql.conf.new"
{
  [ -n "$target" ] && printf 'target=%s\n' "$target"
  printf 'user=%s\n' "$user"
  [ -n "${LM_PARAM_PASSWORD:-}" ] && printf 'password=%s\n' "$LM_PARAM_PASSWORD"
  [ -n "${LM_PARAM_HOST:-}" ] && printf 'host=%s\n' "$LM_PARAM_HOST"
  [ -n "${LM_PARAM_PORT:-}" ] && printf 'port=%s\n' "$LM_PARAM_PORT"
  true
} > "$NEW" || lm_die "写入临时文件失败"

lm_step "用新账号试登录"
OLD_CONF=$MY_CONF; MY_CONF=$NEW
my_detect || lm_die "未检测到 MySQL / MariaDB" 20
lm_log "部署形态：$(my_mode_label)"
if ! ver=$(my_sql "SELECT VERSION()" 10); then
  lm_die "登录失败，未保存：$(my_err)"
fi
lm_log "登录成功：$ver"
priv=$(my_sql "SHOW GRANTS" 10 2>/dev/null | grep -ciE 'ALL PRIVILEGES|PROCESS')
[ "${priv:-0}" -eq 0 ] && lm_warn "该账号可能缺少 PROCESS 权限，会话列表与长查询检查会不完整"
MY_CONF=$OLD_CONF

lm_step "保存"
if lm_is_dry; then lm_log "预演：不保存"; else mv -f "$NEW" "$MY_CONF" || lm_die "保存失败"; chmod 600 "$MY_CONF"; fi
lm_result ok "已保存账号 $user（$MY_CONF，仅 root 可读）"
