# 面板刷新：版本、守护进程、磁盘、镜像加速、容器。只读，几秒内完成。
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_kv os "$LM_OS_NAME · $LM_ARCH"

if ! lm_has docker; then
  lm_absent "未安装 Docker"
  lm_kv version "未安装"; lm_kv installed_status fail
  lm_kv daemon "-"; lm_kv containers_running 0; lm_kv containers_total 0; lm_kv images "-"
  lm_kv data_root "-"; lm_kv disk_used "-"; lm_kv mirrors "-"
  lm_check fail installed "未安装 Docker" "$LM_OS_NAME · $LM_ARCH · 包管理器 ${LM_PKG:-无}" install "安装 Docker"
  exit 0
fi

# ---- 守护进程 ----
active=""; enabled=""
if [ "$LM_INIT" = systemd ]; then
  active=$(systemctl is-active docker 2>/dev/null)
  enabled=$(systemctl is-enabled docker 2>/dev/null)
fi

if docker_ok; then
  ver=$(docker_version)
  lm_kv version "$ver"; lm_kv installed_status ok
  lm_kv daemon "运行中"; lm_kv daemon_status ok
  lm_check ok daemon "dockerd 运行中" "版本 $ver"
else
  ver=$(docker --version 2>/dev/null | sed -n 's/.*version \([^ ,]*\).*/\1/p')
  lm_kv version "${ver:-未知}"; lm_kv installed_status ok
  lm_kv daemon "未运行"; lm_kv daemon_status fail
  last=""
  if lm_has journalctl; then last=$(journalctl -u docker -n 3 --no-pager -o cat 2>/dev/null | tail -n 3); fi
  if [ "$active" = active ] || [ "$active" = activating ]; then
    lm_check fail daemon "dockerd 无响应" "systemd 状态 $active，但 docker info 超时。$last" restart "重启 Docker"
  else
    lm_check fail daemon "dockerd 未运行" "systemd 状态 ${active:-未知}。$last" start "启动 Docker"
  fi
fi

if [ "$LM_INIT" = systemd ] && [ -n "$enabled" ] && [ "$enabled" != enabled ]; then
  lm_check warn autostart "未设置开机自启" "systemctl is-enabled: $enabled" enable "设为开机自启"
fi

# daemon.json 写坏了是 dockerd 起不来的头号原因
if [ -s "$DAEMON_JSON" ] && py=$(dj_python); then
  if ! err=$("$py" -c 'import json,sys; json.load(open(sys.argv[1]))' "$DAEMON_JSON" 2>&1); then
    lm_check fail daemon_json "daemon.json 格式错误" "$(printf '%s' "$err" | tail -n 1)"
  fi
fi

if ! docker_ok; then
  lm_kv containers_running "-"; lm_kv containers_total "-"; lm_kv images "-"
  lm_kv data_root "-"; lm_kv disk_used "-"; lm_kv mirrors "-"
  exit 0
fi

# ---- 概况 ----
info=$(lm_t 10 docker info --format '{{.DockerRootDir}}|{{.Images}}|{{.Driver}}|{{json .RegistryConfig.Mirrors}}' 2>/dev/null)
root_dir=$(printf '%s' "$info" | cut -d'|' -f1)
lm_kv images "$(printf '%s' "$info" | cut -d'|' -f2)"
lm_kv driver "$(printf '%s' "$info" | cut -d'|' -f3)"
mirrors=$(printf '%s' "$info" | cut -d'|' -f4- | tr -d '[]"' | sed 's/,/, /g; s/^null$//')
lm_kv data_root "${root_dir:-/var/lib/docker}"

if [ -n "$mirrors" ]; then
  # 指标卡只有两列宽，十几个地址全列出来会把卡片撑爆：显示「数量 · 第一个」，完整列表给 AI 和 text 区块用
  n=$(printf '%s\n' "$mirrors" | tr ',' '\n' | awk 'NF' | wc -l | tr -d ' ')
  first=$(printf '%s' "$mirrors" | cut -d',' -f1 | sed 's#^ *https\{0,1\}://##; s#/*$##')
  if [ "$n" -gt 1 ]; then lm_kv mirrors "$n 个 · $first 等"; else lm_kv mirrors "$first"; fi
  lm_kv mirrors_all "$mirrors"
else
  lm_kv mirrors "未配置"
  lm_check info mirror "未配置镜像加速" "在国内拉取 Docker Hub 镜像可能很慢或失败" mirror "配置镜像加速"
fi

if compose=$(lm_t 10 docker compose version --short 2>/dev/null); then
  lm_kv compose "$compose"
elif compose=$(docker-compose version --short 2>/dev/null); then
  lm_kv compose "$compose（独立版）"
else
  lm_kv compose "未安装"
  lm_check info compose "未安装 Compose 插件" "需要 docker compose 时可安装 docker-compose-plugin"
fi

# ---- 磁盘 ----
df_line=$(df -P "${root_dir:-/var/lib/docker}" 2>/dev/null | awk 'NR==2{print $5" "$4}')
use=$(printf '%s' "$df_line" | cut -d' ' -f1 | tr -d '%')
avail_kb=$(printf '%s' "$df_line" | cut -d' ' -f2)
if [ -n "$use" ]; then
  avail=$(awk -v k="$avail_kb" 'BEGIN{ if (k>1048576) printf "%.1fG", k/1048576; else printf "%dM", k/1024 }')
  lm_kv disk_used "${use}%（剩 $avail）"
  if [ "$use" -ge 90 ]; then
    lm_kv disk_status fail
    lm_check fail disk "数据盘使用 ${use}%" "剩余 $avail，满了以后容器写入会失败、dockerd 可能起不来" prune "清理无用数据"
  elif [ "$use" -ge 80 ]; then
    lm_kv disk_status warn
    lm_check warn disk "数据盘使用 ${use}%" "剩余 $avail" prune "清理无用数据"
  else
    lm_kv disk_status ok
    lm_check ok disk "数据盘使用 ${use}%" "剩余 $avail"
  fi
else
  lm_kv disk_used "未知"; lm_kv disk_status unknown
fi

# ---- 容器 ----
# 不用 {{.State}}：docker 20.10 才有，老版本整条命令报模板错误一无所获
total=0; running=0; bad=0
tmp=$(mktemp 2>/dev/null || echo "/tmp/lm_ps_$$")
lm_t 15 docker ps -a --format '{{.Names}}|{{.Image}}|{{.Status}}' > "$tmp" 2>/dev/null
while IFS='|' read -r name image status; do
  [ -n "$name" ] || continue
  total=$((total + 1))
  case "$status" in
    Up*unhealthy*) state=fail; running=$((running + 1)) ;;
    Up*"health: starting"*) state=info; running=$((running + 1)) ;;
    Up*) state=ok; running=$((running + 1)) ;;
    Restarting*) state=fail ;;
    "Exited (0)"*|Created*) state=info ;;
    Exited*|Dead*) state=fail ;;
    Paused*) state=warn ;;
    *) state=unknown ;;
  esac
  lm_row containers name="$name" image="$image" status="$status" state="$state"
  if [ "$state" = fail ]; then
    bad=$((bad + 1))
    if [ "$bad" -le 5 ]; then
      lm_check fail "c_$name" "容器 $name 异常" "$status · $image" container_restart "重启容器" name="$name"
    fi
  fi
done < "$tmp"
rm -f "$tmp"
lm_kv containers_running "$running"
lm_kv containers_total "$total"
if [ "$bad" -gt 0 ]; then
  lm_kv containers_status fail
  [ "$bad" -gt 5 ] && lm_check fail c_more "还有 $((bad - 5)) 个容器异常" "见下方容器列表"
else
  lm_kv containers_status ok
  lm_check ok containers "容器 $running 运行 / $total 总计"
fi
exit 0
