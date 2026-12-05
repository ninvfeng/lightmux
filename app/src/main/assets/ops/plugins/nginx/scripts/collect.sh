# 供 AI 诊断采集上下文（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin)
SVC=$(nginx_service)
ERRLOG=$(nginx_error_log "$BIN")
ACCLOG=$(nginx_access_log "$BIN")

echo "=== 系统 ==="
echo "$LM_OS_NAME ($LM_OS_ID $LM_OS_VERSION) $LM_ARCH init=$LM_INIT pkg=$LM_PKG"
echo "bin=${BIN:-无} service=$SVC"

if [ -n "$BIN" ]; then
  echo "=== nginx -v ==="
  "$BIN" -v 2>&1
  echo "=== nginx -t ==="
  lm_t 10 "$BIN" -t 2>&1
fi

if [ "$LM_INIT" = systemd ]; then
  echo "=== systemctl status $SVC ==="
  systemctl status "$SVC" --no-pager -l 2>&1 | head -n 25
fi

echo "=== 监听端口 ==="
if lm_has ss; then
  ss -ltnp 2>/dev/null | grep -E 'nginx|:80 |:443 ' | head -n 30
elif lm_has netstat; then
  netstat -ltnp 2>/dev/null | grep -E 'nginx|:80 |:443 ' | head -n 30
fi

if [ -n "$ERRLOG" ] && [ -r "$ERRLOG" ]; then
  echo "=== error.log 最近 60 行（$ERRLOG）==="
  tail -n 60 "$ERRLOG" 2>&1
fi

if [ -n "$ACCLOG" ] && [ -r "$ACCLOG" ]; then
  echo "=== access.log 最近 500 行状态码分布（$ACCLOG）==="
  tail -n 500 "$ACCLOG" 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i~/^[1-5][0-9][0-9]$/){c[$i]++; break}} END{for(k in c) print k, c[k]}' | sort
fi
