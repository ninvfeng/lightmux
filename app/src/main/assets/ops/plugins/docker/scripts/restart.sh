. "$LM_PLUGIN_DIR/scripts/common.sh"
lm_has docker || lm_die "还没有安装 Docker" 20
[ "$LM_INIT" = systemd ] || lm_die "没有 systemd，无法自动重启" 20
lm_step "重启 Docker"
lm_run systemctl restart docker || true
sleep 2
if lm_is_dry || docker_ok; then lm_result ok "Docker 已重启"; exit 0; fi
journalctl -u docker -n 30 --no-pager -o cat 2>/dev/null
lm_die "重启后 Docker 仍无响应"
