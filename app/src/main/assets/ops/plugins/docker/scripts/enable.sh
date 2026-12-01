. "$LM_PLUGIN_DIR/scripts/common.sh"
[ "$LM_INIT" = systemd ] || lm_die "没有 systemd" 20
lm_run systemctl enable docker || lm_die "设置开机自启失败"
lm_result ok "已设为开机自启"
