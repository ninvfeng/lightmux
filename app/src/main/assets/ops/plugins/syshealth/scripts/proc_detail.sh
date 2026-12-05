# 查看进程详情（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

pid=${LM_PARAM_PID:-}
[ -n "$pid" ] || lm_die "缺少 PID" 20
[ -d "/proc/$pid" ] || lm_die "进程 $pid 已不存在" 20

echo "=== 基本信息 ==="
ps -p "$pid" -o pid,ppid,user,%cpu,%mem,vsz,rss,stat,etime,comm 2>&1

echo ""
echo "=== 完整命令行 ==="
tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null
echo ""

if [ -r "/proc/$pid/cwd" ] || [ -L "/proc/$pid/cwd" ]; then
  echo ""
  echo "=== 工作目录与文件句柄 ==="
  echo "cwd: $(readlink "/proc/$pid/cwd" 2>/dev/null || echo 未知)"
  fds=$(ls "/proc/$pid/fd" 2>/dev/null | wc -l | tr -d ' ')
  echo "打开文件数 (fd): ${fds:-未知}"
fi

if lm_has ss; then
  echo ""
  echo "=== 监听端口 ==="
  ss -ltnp 2>/dev/null | grep "pid=$pid," || echo "（无监听端口）"
fi
