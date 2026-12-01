# 镜像地址测速。不填地址时测当前已配置的，再加几个常见的公共加速地址作参考（公共地址变化很快，以测试结果为准）。
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_has curl || lm_die "服务器上没有 curl" 20
list=$(printf '%s\n' "${LM_PARAM_URLS:-}" | sed 's/[[:space:]]//g; s#/*$##' | awk 'NF')
if [ -z "$list" ]; then
  if docker_ok; then
    list=$(lm_t 10 docker info --format '{{range .RegistryConfig.Mirrors}}{{.}}{{"\n"}}{{end}}' 2>/dev/null | sed 's#/*$##' | awk 'NF')
  fi
  list="$list
https://registry-1.docker.io
https://docker.m.daocloud.io
https://docker.1ms.run
https://docker.1panel.live"
fi
n=0
# 最多测 12 个，每个 6 秒封顶：串行测完也在动作超时之内
for m in $(printf '%s\n' "$list" | awk 'NF && !seen[$0]++' | head -n 12); do
  n=$((n + 1))
  r=$(curl -s -o /dev/null -w '%{http_code} %{time_total}' --connect-timeout 4 --max-time 6 "$m/v2/" 2>/dev/null)
  code=${r%% *}; t=${r#* }
  case "$code" in
    200|401) lm_check ok "m$n" "$m" "可用 · ${t}s" ;;
    000|"") lm_check fail "m$n" "$m" "连接失败或超时" ;;
    *) lm_check warn "m$n" "$m" "HTTP $code · ${t}s" ;;
  esac
done
exit 0
