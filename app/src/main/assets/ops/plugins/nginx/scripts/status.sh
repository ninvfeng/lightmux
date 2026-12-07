# 面板刷新：版本、服务状态、配置语法、TLS 证书有效期、监听端口、近期错误。只读，几秒内完成。
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_kv os "$LM_OS_NAME · $LM_ARCH"

BIN=$(nginx_bin)
if [ -z "$BIN" ]; then
  lm_absent "未安装 Nginx / OpenResty"
  lm_kv version "未安装"; lm_kv installed_status fail
  lm_kv state "-"; lm_kv state_status unknown
  lm_kv config_state "-"; lm_kv config_status unknown
  lm_kv cert_summary "-"; lm_kv cert_status unknown
  lm_kv ports_summary "-"
  lm_kv errors "-"; lm_kv errors_status unknown
  lm_kv service "-"; lm_kv conf_path "-"; lm_kv error_log "-"
  lm_check fail installed "未安装 Nginx / OpenResty" "$LM_OS_NAME · $LM_ARCH · 包管理器 ${LM_PKG:-无}" install "安装 Nginx"
  exit 0
fi

SVC=$(nginx_service)
CONF=$(nginx_conf_path "$BIN")
ERRLOG=$(nginx_error_log "$BIN")
lm_kv service "$SVC"
lm_kv conf_path "$CONF"
lm_kv error_log "${ERRLOG:-未找到}"

# ---- 版本 ----
ver_raw=$("$BIN" -v 2>&1)
ver=$(printf '%s' "$ver_raw" | sed -n 's#.*\(openresty/[^ ]*\).*#\1#p')
if [ -z "$ver" ]; then
  ver=$(printf '%s' "$ver_raw" | sed -n 's#.*nginx/\([^ ]*\).*#\1#p')
fi
lm_kv version "${ver:-未知}"; lm_kv installed_status ok

# ---- 服务状态 ----
active=""; enabled=""
if [ "$LM_INIT" = systemd ]; then
  active=$(systemctl is-active "$SVC" 2>/dev/null)
  enabled=$(systemctl is-enabled "$SVC" 2>/dev/null)
fi

if nginx_running; then
  workers=$(ps -eo comm 2>/dev/null | grep -cx nginx)
  lm_kv state "运行中"; lm_kv state_status ok
  lm_check ok running "Nginx 运行中" "版本 ${ver:-未知} · 进程数 ${workers:-1}（服务 $SVC）"
else
  lm_kv state "未运行"; lm_kv state_status fail
  last=""
  if lm_has journalctl; then last=$(journalctl -u "$SVC" -n 3 --no-pager -o cat 2>/dev/null | tail -n 2); fi
  lm_check fail running "Nginx 未运行" "systemd 状态 ${active:-未知}。$last" start "启动服务"
fi

if [ "$LM_INIT" = systemd ] && [ -n "$enabled" ] && [ "$enabled" != enabled ] && [ "$enabled" != static ]; then
  lm_check warn autostart "未设置开机自启" "systemctl is-enabled $SVC: $enabled" enable "设为开机自启"
fi

# ---- 配置语法 ----
if cfg_out=$(lm_t 10 "$BIN" -t 2>&1); then
  lm_kv config_state "通过"; lm_kv config_status ok
  lm_check ok config "配置语法正确" "nginx -t 通过"
else
  lm_kv config_state "有错误"; lm_kv config_status fail
  err_line=$(printf '%s\n' "$cfg_out" | grep -E 'emerg|error|failed' | head -n 1)
  lm_check fail config "配置语法有误" "${err_line:-请点击「校验配置」查看完整输出}" test_config "查看详情"
fi

# ---- 监听端口 ----
port_count=0
first_port=""
tmp_ports=$(mktemp 2>/dev/null || echo "/tmp/lm_ng_ports_$$")
if lm_has ss; then
  ss -ltnp 2>/dev/null | grep -i nginx | awk '{print $4}' | sort -u > "$tmp_ports"
elif lm_has netstat; then
  netstat -ltnp 2>/dev/null | grep -i nginx | awk '{print $4}' | sort -u > "$tmp_ports"
else
  : > "$tmp_ports"
fi

while IFS= read -r addr; do
  [ -n "$addr" ] || continue
  port_count=$((port_count + 1))
  [ -z "$first_port" ] && first_port="$addr"
  case "$addr" in
    *:443|*:8443) proto="HTTPS" ;;
    *) proto="HTTP / TCP" ;;
  esac
  lm_row ports listen="$addr" proto="$proto" state=ok
done < "$tmp_ports"
rm -f "$tmp_ports"

if [ "$port_count" -eq 0 ]; then
  lm_kv ports_summary "无"
elif [ "$port_count" -eq 1 ]; then
  lm_kv ports_summary "$first_port"
else
  lm_kv ports_summary "${port_count} 个 · ${first_port} 等"
fi

# ---- TLS 证书有效期扫描 ----
cert_total=0; cert_expired=0; cert_soon=0; min_days=99999
if lm_has openssl; then
  tmp_certs=$(mktemp 2>/dev/null || echo "/tmp/lm_ng_certs_$$")
  lm_t 10 "$BIN" -T 2>/dev/null \
    | awk '/^[ \t]*ssl_certificate[ \t]+/ { gsub(/;/, "", $2); print $2 }' \
    | sed 's/^"//; s/"$//; s/^'\''//; s/'\''$//' \
    | sort -u > "$tmp_certs"

  now_ts=$(date +%s 2>/dev/null || echo 0)
  while IFS= read -r cpath; do
    [ -n "$cpath" ] || continue
    # 相对路径补全到配置所在目录
    case "$cpath" in
      /*) full="$cpath" ;;
      *) full="$(dirname "$CONF")/$cpath" ;;
    esac
    if [ ! -r "$full" ]; then
      cert_total=$((cert_total + 1))
      cert_expired=$((cert_expired + 1))
      lm_row certs domain="文件不可读" remaining="缺失" path="$full" state=fail
      lm_check fail "cert_missing_${cert_total}" "证书文件不可读" "$full"
      continue
    fi
    end_str=$(openssl x509 -in "$full" -noout -enddate 2>/dev/null | sed 's/^notAfter=//')
    cn=$(openssl x509 -in "$full" -noout -subject 2>/dev/null | sed -n 's/.*CN *= *\([^,/]*\).*/\1/p')
    [ -z "$cn" ] && cn=$(basename "$full")
    if [ -z "$end_str" ] || [ "$now_ts" -eq 0 ]; then
      cert_total=$((cert_total + 1))
      lm_row certs domain="$cn" remaining="未知" path="$full" state=unknown
      continue
    fi
    end_ts=$(date -d "$end_str" +%s 2>/dev/null || echo "")
    if [ -z "$end_ts" ]; then
      cert_total=$((cert_total + 1))
      lm_row certs domain="$cn" remaining="$end_str" path="$full" state=info
      continue
    fi
    days=$(( (end_ts - now_ts) / 86400 ))
    cert_total=$((cert_total + 1))
    [ "$days" -lt "$min_days" ] && min_days=$days
    if [ "$days" -lt 0 ]; then
      cert_expired=$((cert_expired + 1))
      lm_row certs domain="$cn" remaining="已过期 $((-days)) 天" path="$full" state=fail
      [ "$cert_expired" -le 5 ] && lm_check fail "cert_exp_${cert_total}" "证书 $cn 已过期" "已过期 $((-days)) 天 · $full"
    elif [ "$days" -le 14 ]; then
      cert_soon=$((cert_soon + 1))
      lm_row certs domain="$cn" remaining="剩 ${days} 天" path="$full" state=warn
      [ "$cert_soon" -le 5 ] && lm_check warn "cert_soon_${cert_total}" "证书 $cn 即将过期" "剩余 ${days} 天 · $full"
    else
      lm_row certs domain="$cn" remaining="剩 ${days} 天" path="$full" state=ok
    fi
  done < "$tmp_certs"
  rm -f "$tmp_certs"
fi

if [ "$cert_total" -eq 0 ]; then
  lm_kv cert_summary "无 HTTPS"; lm_kv cert_status info
elif [ "$cert_expired" -gt 0 ]; then
  lm_kv cert_summary "${cert_expired} 个已过期"; lm_kv cert_status fail
elif [ "$cert_soon" -gt 0 ]; then
  lm_kv cert_summary "${cert_soon} 个临期（${min_days}天）"; lm_kv cert_status warn
else
  lm_kv cert_summary "${cert_total} 个 · 最近 ${min_days}天"; lm_kv cert_status ok
  lm_check ok certs "TLS 证书有效（共 ${cert_total} 个）" "最近到期剩余 ${min_days} 天"
fi

# ---- 近期错误日志 ----
if [ -n "$ERRLOG" ] && [ -r "$ERRLOG" ]; then
  errs=$(tail -n 500 "$ERRLOG" 2>/dev/null | grep -cE '\[(error|crit|alert|emerg)\]')
  errs=${errs:-0}
  lm_kv errors "${errs} 条"
  if [ "$errs" -ge 50 ]; then
    lm_kv errors_status fail
    lm_check fail errors "最近 500 行错误日志含 ${errs} 条异常" "$ERRLOG" logs "查看错误日志"
  elif [ "$errs" -ge 10 ]; then
    lm_kv errors_status warn
    lm_check warn errors "最近 500 行错误日志含 ${errs} 条异常" "$ERRLOG" logs "查看错误日志"
  else
    lm_kv errors_status ok
    lm_check ok errors "错误日志正常" "最近 500 行含 ${errs} 条错误"
  fi
else
  lm_kv errors "未知"; lm_kv errors_status unknown
fi

exit 0
