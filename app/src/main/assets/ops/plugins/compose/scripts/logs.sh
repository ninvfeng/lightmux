# 查看 Compose 项目或指定服务的最近日志（可选仅筛选错误行）。只读。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
docker_ok || lm_die "Docker 守护进程未运行或无响应" 20
require_compose_dir "$LM_PARAM_DIR"

lines="${LM_PARAM_LINES:-150}"
case "$lines" in
  ''|*[!0-9]*) lines=150 ;;
esac
[ "$lines" -gt 2000 ] && lines=2000
svc=$(printf '%s' "${LM_PARAM_SERVICE:-}" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')

if [ "$LM_PARAM_ERRORS_ONLY" = "true" ]; then
  echo "### 错误/告警日志筛选（扫描最近 $lines 行）"
  if [ -n "$svc" ]; then
    out=$(run_compose_t 25 "$LM_PARAM_DIR" logs --no-color --tail "$lines" "$svc" 2>&1)
  else
    out=$(run_compose_t 25 "$LM_PARAM_DIR" logs --no-color --tail "$lines" 2>&1)
  fi
  filtered=$(printf '%s\n' "$out" | grep -iE 'error|fatal|panic|exception|traceback|failed|denied|refused|oom|killed|warn' | tail -n 120)
  if [ -n "$filtered" ]; then
    printf '%s\n' "$filtered"
  else
    echo "（最近 $lines 行未匹配到明显错误关键字，以下展示尾部 40 行原始日志）"
    printf '%s\n' "$out" | tail -n 40
  fi
else
  if [ -n "$svc" ]; then
    run_compose_t 25 "$LM_PARAM_DIR" logs --no-color --tail "$lines" "$svc" 2>&1
  else
    run_compose_t 25 "$LM_PARAM_DIR" logs --no-color --tail "$lines" 2>&1
  fi
fi
exit 0
