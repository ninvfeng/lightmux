# 设为开机自启（仅宿主机 systemd 部署）
. "$LM_PLUGIN_DIR/scripts/common.sh"
rd_detect || lm_die "未检测到 Redis" 20
[ "$RD_MODE" = host ] && [ -n "$RD_SVC" ] || lm_die "容器部署请在 compose / docker run 里配置 restart 策略" 20
case "$(systemctl is-enabled "$RD_SVC" 2>/dev/null)" in enabled|static) lm_result ok "已是开机自启"; exit 10 ;; esac
lm_run systemctl enable "$RD_SVC" || lm_die "设置失败"
lm_result ok "$RD_SVC 已设为开机自启"
