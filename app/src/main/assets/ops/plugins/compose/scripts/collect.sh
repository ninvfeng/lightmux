# AI 诊断上下文采集：只读，输出 Compose 版本、项目列表、异常服务状态与最近错误日志。
. "$LM_PLUGIN_DIR/scripts/common.sh"

echo "### 系统与磁盘"
echo "$LM_OS_NAME · $LM_ARCH"
df -hP 2>/dev/null | awk 'NR==1 || ($1 !~ /^(overlay|tmpfs|devtmpfs|shm|udev)$/ && $5+0 >= 60)' | head -n 10

if ! lm_has docker; then echo "docker 未安装"; exit 0; fi
if ! detect_compose; then echo "docker compose 未安装"; exit 0; fi
echo
echo "### Compose 版本"
echo "$COMPOSE_VER ($COMPOSE_MODE)"
if ! docker_ok; then echo "dockerd 未运行或无响应"; exit 0; fi

if [ "$COMPOSE_MODE" = "v2" ]; then
  echo
  echo "### docker compose ls -a"
  lm_t 10 docker compose ls -a 2>&1 | head -n 30
fi

echo
echo "### Compose 管理容器状态"
lm_t 15 docker ps -a --filter "label=com.docker.compose.project" \
  --format '{{.Label "com.docker.compose.project"}}\t{{.Label "com.docker.compose.service"}}\t{{.Status}}\t{{.Ports}}\t{{.Label "com.docker.compose.project.working_dir"}}' \
  2>&1 | head -n 50

# 对异常服务取最近 35 行日志（最多 3 个，避免超长）
echo
echo "### 异常服务最近日志"
lm_t 15 docker ps -a --filter "label=com.docker.compose.project" \
  --format '{{.Names}}|{{.Label "com.docker.compose.project"}}|{{.Label "com.docker.compose.service"}}|{{.Status}}|{{.Label "com.docker.compose.project.working_dir"}}' 2>/dev/null \
  | while IFS='|' read -r cname proj svc st dir; do
      case "$st" in
        Up*unhealthy*|Restarting*|Dead*) ;;
        "Exited (0)"*|Created*|Paused*|Up*) continue ;;
        Exited*) ;;
        *) continue ;;
      esac
      printf '%s|%s|%s|%s\n' "$cname" "$proj" "$svc" "$dir"
    done | head -n 3 | while IFS='|' read -r cname proj svc dir; do
      echo "---- $proj/$svc ($cname) ----"
      lm_t 10 docker logs --tail 35 "$cname" 2>&1 | tail -n 35
      if [ -n "$dir" ] && [ -d "$dir" ]; then
        echo "---- $proj config check ----"
        run_compose_t 15 "$dir" config --quiet 2>&1 || true
      fi
    done

exit 0
