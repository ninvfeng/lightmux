# 面板刷新：自动发现 Compose 项目、汇总服务健康与暴露端口。只读，几秒内完成。
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_kv env_summary "$LM_OS_NAME · $LM_ARCH"

if ! lm_has docker; then
  lm_absent "未安装 Docker"
  lm_kv compose_version "未安装"; lm_kv compose_status fail
  lm_kv stacks_running 0; lm_kv stacks_total 0; lm_kv stacks_status unknown
  lm_kv services_bad 0; lm_kv services_bad_status unknown
  lm_kv services_running 0; lm_kv services_total 0
  lm_check fail docker_missing "未安装 Docker" "请先在 Docker 插件中安装 Docker Engine"
  exit 0
fi

if ! detect_compose; then
  lm_absent "未安装 Docker Compose"
  lm_kv compose_version "未安装"; lm_kv compose_status fail
  lm_kv stacks_running 0; lm_kv stacks_total 0; lm_kv stacks_status unknown
  lm_kv services_bad 0; lm_kv services_bad_status unknown
  lm_kv services_running 0; lm_kv services_total 0
  lm_check fail compose_missing "未安装 Docker Compose" "需要 docker-compose-plugin 或 docker-compose"
  exit 0
fi

lm_kv compose_version "$COMPOSE_VER"
lm_kv compose_status ok

if ! docker_ok; then
  lm_kv stacks_running "-"; lm_kv stacks_total "-"; lm_kv stacks_status fail
  lm_kv services_bad "-"; lm_kv services_bad_status fail
  lm_kv services_running "-"; lm_kv services_total "-"
  lm_check fail daemon "Docker 守护进程未运行或无响应" "请先启动 dockerd 后再刷新"
  exit 0
fi

# 临时文件存容器明细与已发现的 Stack
tmp_ps=$(mktemp 2>/dev/null || echo "/tmp/lm_cmp_ps_$$")
tmp_stacks=$(mktemp 2>/dev/null || echo "/tmp/lm_cmp_st_$$")
: > "$tmp_ps"
: > "$tmp_stacks"

# 1) 采集所有 Compose 管理的容器：project|service|dir|name|status|ports
lm_t 15 docker ps -a --filter "label=com.docker.compose.project" \
  --format '{{.Label "com.docker.compose.project"}}|{{.Label "com.docker.compose.service"}}|{{.Label "com.docker.compose.project.working_dir"}}|{{.Names}}|{{.Status}}|{{.Ports}}' \
  > "$tmp_ps" 2>/dev/null

# 2) 汇总服务表格与每个 Stack 的容器计数
svc_total=0; svc_running=0; svc_bad=0
while IFS='|' read -r proj svc dir cname st raw_ports; do
  [ -n "$proj" ] || continue
  svc_total=$((svc_total + 1))
  case "$st" in
    Up*unhealthy*) state=fail; svc_running=$((svc_running + 1)) ;;
    Up*"health: starting"*) state=info; svc_running=$((svc_running + 1)) ;;
    Up*) state=ok; svc_running=$((svc_running + 1)) ;;
    Restarting*) state=fail ;;
    "Exited (0)"*|Created*) state=info ;;
    Exited*|Dead*) state=fail ;;
    Paused*) state=warn ;;
    *) state=unknown ;;
  esac
  ports=$(format_ports "$raw_ports")
  [ -n "$ports" ] || ports="-"
  lm_row services service="${svc:-$cname}" project="$proj" ports="$ports" status="$st" dir="${dir:-/}" state="$state"
  if [ "$state" = fail ]; then
    svc_bad=$((svc_bad + 1))
    if [ "$svc_bad" -le 5 ]; then
      if [ -n "$dir" ] && [ -d "$dir" ]; then
        lm_check fail "svc_${proj}_${svc:-$cname}" "服务 ${proj}/${svc:-$cname} 异常" "$st" restart "重启服务" dir="$dir" service="${svc:-}"
      else
        lm_check fail "svc_${proj}_${svc:-$cname}" "服务 ${proj}/${svc:-$cname} 异常" "$st（未找到项目目录）"
      fi
    fi
  fi
  # 记录发现的 Stack（project|dir）
  if [ -n "$dir" ]; then
    printf '%s|%s\n' "$proj" "$dir" >> "$tmp_stacks"
  else
    printf '%s|%s\n' "$proj" "" >> "$tmp_stacks"
  fi
done < "$tmp_ps"

# 3) 通过 docker compose ls -a 补充（若 V2 可用且有未在容器标签里暴露目录的记录）
if [ "$COMPOSE_MODE" = "v2" ]; then
  lm_t 10 docker compose ls -a --format '{{.Name}}|{{.ConfigFiles}}' 2>/dev/null | while IFS='|' read -r pname cfiles; do
    [ -n "$pname" ] || continue
    first_cf=$(printf '%s' "$cfiles" | cut -d',' -f1)
    [ -n "$first_cf" ] || continue
    cdir=$(dirname "$first_cf")
    printf '%s|%s\n' "$pname" "$cdir" >> "$tmp_stacks"
  done
fi

# 4) 扫描常见私有化部署目录（最多 2 层，跳过隐藏目录，防止大目录卡顿）
roots_list=""
for r in $(scan_roots | awk '!seen[$0]++'); do
  [ -n "$roots_list" ] && roots_list="$roots_list, $r" || roots_list="$r"
  for sub in "$r" "$r"/* "$r"/*/*; do
    [ -d "$sub" ] || continue
    case "$(basename "$sub")" in .*|node_modules|.git) continue ;; esac
    if find_compose_file "$sub" >/dev/null 2>&1; then
      pname=$(basename "$sub")
      printf '%s|%s\n' "$pname" "$sub" >> "$tmp_stacks"
    fi
  done
done

lm_kv env_summary "Compose $COMPOSE_VER · 扫描目录：${roots_list:-默认}（支持自定义目录）"

# 5) 按 dir（若无 dir 按 project）去重，输出 stacks 表格
tmp_uniq=$(mktemp 2>/dev/null || echo "/tmp/lm_cmp_uq_$$")
awk -F'|' '
  $2 != "" {
    if (!seen_dir[$2]++) { print $1 "|" $2; seen_proj[$1]=1 }
    next
  }
  $1 != "" && !seen_proj[$1]++ { print $1 "|" $2 }
' "$tmp_stacks" > "$tmp_uniq"

stacks_total=0; stacks_running=0; stacks_bad=0; stacks_stopped=0
while IFS='|' read -r proj dir; do
  [ -n "$proj" ] || continue
  stacks_total=$((stacks_total + 1))

  # 统计该 Stack 下容器运行/异常数与端口
  c_tot=0; c_up=0; c_bad=0; p_all=""
  while IFS='|' read -r p_proj _ p_dir _ p_st p_ports; do
    if [ -n "$dir" ] && [ "$p_dir" = "$dir" ]; then
      matched=1
    elif [ "$p_proj" = "$proj" ]; then
      matched=1
    else
      matched=0
    fi
    [ "$matched" = 1 ] || continue
    c_tot=$((c_tot + 1))
    case "$p_st" in
      Up*unhealthy*) c_up=$((c_up + 1)); c_bad=$((c_bad + 1)) ;;
      Up*) c_up=$((c_up + 1)) ;;
      Restarting*|Dead*) c_bad=$((c_bad + 1)) ;;
      "Exited (0)"*|Created*|Paused*) ;;
      Exited*) c_bad=$((c_bad + 1)) ;;
    esac
    if [ -n "$p_ports" ]; then
      p_all="${p_all}${p_all:+,}${p_ports}"
    fi
  done < "$tmp_ps"

  ports_fmt=$(format_ports "$p_all")
  [ -n "$ports_fmt" ] || ports_fmt="-"

  if [ "$c_tot" -eq 0 ]; then
    st_text="未启动"
    st_state="info"
    stacks_stopped=$((stacks_stopped + 1))
    if [ -n "$dir" ] && [ "$stacks_stopped" -le 3 ]; then
      lm_check info "stack_down_$proj" "项目 $proj 未启动" "目录 $dir" up "一键上线" dir="$dir"
    fi
  elif [ "$c_bad" -gt 0 ]; then
    st_text="${c_up}/${c_tot} 运行 · ${c_bad} 异常"
    st_state="fail"
    stacks_running=$((stacks_running + 1))
    stacks_bad=$((stacks_bad + 1))
    if [ -n "$dir" ] && [ "$stacks_bad" -le 3 ]; then
      lm_check fail "stack_bad_$proj" "项目 $proj 有 ${c_bad} 个服务异常" "目录 $dir" logs "查看错误日志" dir="$dir" errors_only=true
    fi
  elif [ "$c_up" -lt "$c_tot" ]; then
    st_text="${c_up}/${c_tot} 运行中"
    st_state="warn"
    stacks_running=$((stacks_running + 1))
    if [ -n "$dir" ]; then
      lm_check warn "stack_partial_$proj" "项目 $proj 部分服务未运行（${c_up}/${c_tot}）" "目录 $dir" up "补齐启动" dir="$dir"
    fi
  else
    st_text="${c_up}/${c_tot} 运行中"
    st_state="ok"
    stacks_running=$((stacks_running + 1))
  fi

  lm_row stacks project="$proj" status="$st_text" ports="$ports_fmt" dir="${dir:-未知}" state="$st_state"
done < "$tmp_uniq"

rm -f "$tmp_ps" "$tmp_stacks" "$tmp_uniq"

lm_kv stacks_total "$stacks_total"
lm_kv stacks_running "$stacks_running"
lm_kv services_total "$svc_total"
lm_kv services_running "$svc_running"
lm_kv services_bad "$svc_bad"

if [ "$stacks_total" -eq 0 ]; then
  lm_absent "未发现 Compose 项目"
  lm_kv stacks_status info
  lm_kv services_bad_status ok
  lm_check info no_stacks "未自动发现 Compose 项目" "可通过「自定义扫描目录」添加私有化部署路径" set_dirs "配置扫描目录"
  exit 0
fi

if [ "$svc_bad" -gt 0 ] || [ "$stacks_bad" -gt 0 ]; then
  lm_kv stacks_status fail
  lm_kv services_bad_status fail
  [ "$svc_bad" -gt 5 ] && lm_check fail svc_more "还有 $((svc_bad - 5)) 个异常服务" "请查看下方服务列表或执行 AI 诊断"
else
  lm_kv stacks_status ok
  lm_kv services_bad_status ok
  lm_check ok summary "共发现 $stacks_total 个项目，$svc_running/$svc_total 个服务运行正常"
fi

exit 0
