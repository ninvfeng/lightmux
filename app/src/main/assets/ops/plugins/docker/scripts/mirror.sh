# 设置镜像加速 / 非 HTTPS 私有仓库：备份 → 合并 daemon.json → 热加载 → 校验，失败自动回滚。
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_has docker || lm_die "还没有安装 Docker" 20
mkdir -p /etc/docker 2>/dev/null

mirrors=$(printf '%s\n' "${LM_PARAM_REGISTRY_MIRRORS:-}" | sed 's/[[:space:]]//g; s#/*$##' | awk 'NF')
insecure=$(printf '%s\n' "${LM_PARAM_INSECURE_REGISTRIES:-}" | sed 's/[[:space:]]//g' | awk 'NF')

if [ "${LM_PARAM_TEST_FIRST:-true}" = true ] && [ -n "$mirrors" ]; then
  lm_step "测试镜像地址"
  good=""
  for m in $mirrors; do
    r=$(lm_t 10 curl -s -o /dev/null -w '%{http_code} %{time_total}' --max-time 8 "$m/v2/" 2>/dev/null)
    code=${r%% *}
    case "$code" in
      200|401) lm_log "  ✓ $m（HTTP $code，${r#* }s）"; good="$good
$m" ;;
      *) lm_warn "  ✗ $m 不可用（HTTP ${code:-超时}），不写入" ;;
    esac
  done
  mirrors=$(printf '%s\n' "$good" | awk 'NF')
  [ -n "$mirrors" ] || lm_die "填写的镜像地址都不可用，没有做任何修改" 20
fi

lm_step "生成新的 daemon.json"
DJ_SET_MIRRORS=1 DJ_MIRRORS=$mirrors DJ_SET_INSECURE=1 DJ_INSECURE=$insecure
export DJ_SET_MIRRORS DJ_MIRRORS DJ_SET_INSECURE DJ_INSECURE
new="$LM_JOB_DIR/daemon.json.new"
dj_merge "$new" || lm_die "合并 daemon.json 失败，原文件未改动" 20
lm_log "新配置："
cat "$new"

if lm_is_dry; then
  lm_result ok "预演完成：确认后会写入以上配置并热加载 Docker（不重启容器）"
  exit 0
fi

if cmp -s "$new" "$DAEMON_JSON" 2>/dev/null; then
  lm_result ok "配置没有变化"
  exit 10
fi

if dockerd --help 2>/dev/null | grep -q -- '--validate'; then
  lm_step "校验配置"
  dockerd --validate --config-file "$new" || lm_die "dockerd 校验不通过，原文件未改动"
fi

backup=$(lm_backup "$DAEMON_JSON")
[ -n "$backup" ] && lm_log "已备份原配置到 $backup"
cp "$new" "$DAEMON_JSON"

lm_step "热加载 Docker"
docker_reload
sleep 2
if docker_ok; then
  now=$(lm_t 10 docker info --format '{{json .RegistryConfig.Mirrors}}' 2>/dev/null)
  lm_log "当前生效的镜像加速：$now"
  lm_result ok "镜像源已更新"
  exit 0
fi

lm_warn "Docker 加载新配置后无响应，恢复原配置"
if [ -n "$backup" ]; then cp "$backup" "$DAEMON_JSON"; else rm -f "$DAEMON_JSON"; fi
if [ "$LM_INIT" = systemd ]; then systemctl restart docker; fi
sleep 2
docker_ok && lm_die "新配置导致 Docker 异常，已回滚到原配置并恢复运行"
lm_die "新配置导致 Docker 异常，已回滚原配置，但 Docker 仍未恢复，请用 AI 诊断"
