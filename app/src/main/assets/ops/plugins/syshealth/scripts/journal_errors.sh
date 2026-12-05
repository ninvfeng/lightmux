# 查看最近的系统错误日志（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

lines=${LM_PARAM_LINES:-100}

if lm_has journalctl && [ "$LM_INIT" = systemd ]; then
  echo "=== journalctl -p err（最近 $lines 条）==="
  journalctl -p err -n "$lines" --no-pager 2>&1
elif [ -r /var/log/syslog ]; then
  echo "=== /var/log/syslog（最近 $lines 行）==="
  tail -n "$lines" /var/log/syslog 2>&1
elif [ -r /var/log/messages ]; then
  echo "=== /var/log/messages（最近 $lines 行）==="
  tail -n "$lines" /var/log/messages 2>&1
else
  lm_die "未找到 journalctl 或系统日志文件" 20
fi
