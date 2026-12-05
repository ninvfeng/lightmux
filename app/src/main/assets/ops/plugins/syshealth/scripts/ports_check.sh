# 端口与 TCP 连接状态统计（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

port=${LM_PARAM_PORT:-}

if lm_has ss; then
  echo "=== Socket 汇总 ==="
  ss -s 2>&1
  echo ""
  echo "=== TCP 连接状态分布 ==="
  ss -tan 2>/dev/null | awk 'NR>1 {c[$1]++} END{for(k in c) printf "%-14s %d\n", k, c[k]}' | sort -k2 -rn
  echo ""
  if [ -n "$port" ]; then
    echo "=== 端口 :$port 相关监听与连接 ==="
    ss -ltnp 2>/dev/null | grep -E ":$port([^0-9]|$)" || echo "（无监听）"
    echo "--- 活跃连接（前 30 条）---"
    ss -tanp 2>/dev/null | grep -E ":$port([^0-9]|$)" | head -n 30
  else
    echo "=== 监听端口列表 ==="
    ss -ltnp 2>/dev/null | head -n 40
  fi
elif lm_has netstat; then
  if [ -n "$port" ]; then
    netstat -ltnp 2>/dev/null | grep -E ":$port([^0-9]|$)"
  else
    netstat -ltnp 2>/dev/null | head -n 40
  fi
else
  lm_die "系统缺少 ss 与 netstat 命令" 20
fi
