# 供 AI 诊断采集系统上下文（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

echo "=== 系统概况 ==="
uname -a 2>&1
uptime 2>&1
echo "OS: $LM_OS_NAME ($LM_OS_ID $LM_OS_VERSION) $LM_ARCH init=$LM_INIT"

echo "=== 内存 ==="
free -h 2>&1 || cat /proc/meminfo | head -n 10

echo "=== 磁盘空间 ==="
df -hT -x tmpfs -x devtmpfs -x squashfs 2>&1 || df -h 2>&1

echo "=== 磁盘 Inode ==="
df -hi -x tmpfs -x devtmpfs -x squashfs 2>&1 || df -i 2>&1

if [ "$LM_INIT" = systemd ] && lm_has systemctl; then
  echo "=== systemd 失败服务 ==="
  systemctl --failed --no-pager 2>&1 | head -n 25
fi

echo "=== CPU / 内存 Top 10 进程 ==="
ps -eo pid,user,%cpu,%mem,rss,comm --sort=-%cpu 2>&1 | head -n 11

echo "=== TCP 连接状态统计 ==="
if lm_has ss; then
  ss -s 2>&1
fi

echo "=== 内核异常日志（OOM / I/O / Segfault）==="
if lm_has dmesg; then
  dmesg -T 2>/dev/null | grep -iE 'out of memory|killed process|i/o error|ext4-fs error|xfs.*error|segfault' | tail -n 20
fi

if lm_has journalctl; then
  echo "=== 系统近期错误日志（最近 30 条）==="
  journalctl -p err -n 30 --no-pager 2>&1
fi
