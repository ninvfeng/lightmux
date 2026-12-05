# 查看指定 systemd 服务日志（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

unit=${LM_PARAM_UNIT:-}
lines=${LM_PARAM_LINES:-100}
[ -n "$unit" ] || lm_die "缺少服务名 unit" 20
lm_has journalctl || lm_die "系统缺少 journalctl" 20

echo "=== systemctl status $unit ==="
systemctl status "$unit" --no-pager -l 2>&1 | head -n 15
echo ""
echo "=== journalctl -u $unit（最近 $lines 行）==="
journalctl -u "$unit" -n "$lines" --no-pager 2>&1
