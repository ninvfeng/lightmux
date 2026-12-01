# AI 诊断前的上下文采集：只读，输出给 AI 看的原始信息（会被截断到约 1 万字）。
. "$LM_PLUGIN_DIR/scripts/common.sh"

echo "### 系统"
echo "$LM_OS_NAME · $LM_ARCH · 内核 $(uname -r) · init=$LM_INIT"
uptime 2>/dev/null
free -m 2>/dev/null | head -n 3
echo
echo "### 磁盘"
# 容器的 overlay 挂载点每个都是同一块盘，列出来只会把真正的分区淹没
df -hP 2>/dev/null | awk 'NR==1 || ($1 !~ /^(overlay|tmpfs|devtmpfs|shm|udev)$/ && $5+0 >= 50)' | head -n 15
echo
if ! lm_has docker; then echo "docker 未安装"; exit 0; fi
echo "### docker 版本"
docker --version 2>&1
if [ "$LM_INIT" = systemd ]; then
  echo
  echo "### systemctl status docker"
  systemctl status docker --no-pager -l 2>&1 | head -n 25
  echo
  echo "### journalctl -u docker（最近 60 行）"
  journalctl -u docker -n 60 --no-pager -o short-iso 2>&1 | tail -n 60
fi
echo
echo "### daemon.json"
if [ -f "$DAEMON_JSON" ]; then cat "$DAEMON_JSON"; else echo "（不存在）"; fi
if docker_ok; then
  echo
  echo "### docker info"
  lm_t 10 docker info 2>&1 | grep -v '^ *$' | head -n 60
  echo
  echo "### docker ps -a"
  lm_t 15 docker ps -a --format '{{.Names}}\t{{.Image}}\t{{.Status}}' 2>&1 | head -n 40
  echo
  echo "### docker system df"
  lm_t 20 docker system df 2>&1
  # 只取异常容器的日志尾巴，最多 3 个
  lm_t 15 docker ps -a --format '{{.Names}}|{{.Status}}' 2>/dev/null | while IFS='|' read -r n s; do
    case "$s" in
      Up*unhealthy*|Restarting*|Dead*) ;;
      Exited\ \(0\)*) continue ;;
      Exited*) ;;
      *) continue ;;
    esac
    echo "$n"
  done | head -n 3 | while read -r n; do
    echo
    echo "### docker logs --tail 30 $n"
    lm_t 10 docker logs --tail 30 "$n" 2>&1 | tail -n 30
  done
fi
exit 0
