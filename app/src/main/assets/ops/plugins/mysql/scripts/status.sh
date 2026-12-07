# 面板刷新：部署形态、版本、连接数、慢查询、复制、缓冲池、磁盘、长事务。只读，几秒内完成。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT

lm_kv os "$LM_OS_NAME · $LM_ARCH"

none_kv() {
  for __k in version state conn slow repl bp disk uptime; do lm_kv "$__k" "-"; done
  for __k in state_status conn_status slow_status repl_status bp_status disk_status; do lm_kv "$__k" unknown; done
}

if ! my_detect; then
  lm_absent "未检测到 MySQL / MariaDB（宿主机与 Docker 容器均无）"
  lm_kv mode "未部署"; lm_kv mode_status unknown
  none_kv
  lm_kv datadir "-"; lm_kv log_error "-"
  lm_check info installed "未检测到 MySQL / MariaDB" "宿主机没有 mysqld / mariadbd，也没有 MySQL 系容器。如果是自定义部署，可在「配置登录账号」里指定容器名。"
  exit 0
fi

lm_kv mode "$(my_mode_label)"; lm_kv mode_status info
lm_kv target "${MY_CTR:-host}"

# ---- 检测到的全部实例（多实例时可切换） ----
if [ -n "$MY_PID$MY_SVC$MY_BIN" ]; then
  hs="已停止"; hst=warn
  if [ -n "$MY_PID" ] || { [ -n "$MY_SVC" ] && systemctl is-active --quiet "$MY_SVC" 2>/dev/null; }; then hs="运行中"; hst=ok; fi
  cur=""; [ "$MY_MODE" = host ] && cur="✓ 当前"
  lm_row instances name="宿主机${MY_SVC:+ ($MY_SVC)}" kind="systemd / 二进制" state_text="$hs" current="$cur" target=host state="$hst"
fi
my_containers | while IFS='|' read -r cn ci cs; do
  [ -n "$cn" ] || continue
  st=warn; [ "$cs" = running ] && st=ok
  cur=""; [ "$MY_MODE" = docker ] && [ "$cn" = "$MY_CTR" ] && cur="✓ 当前"
  lm_row instances name="$cn" kind="容器 · $ci" state_text="$cs" current="$cur" target="$cn" state="$st"
done

# ---- 进程 / 容器状态 ----
if [ "$MY_MODE" = docker ]; then
  cst=$(my_ctr_state)
  if [ -z "$cst" ]; then
    lm_kv state "容器不存在"; lm_kv state_status fail
    lm_check fail running "找不到容器 $MY_CTR" "可能已被删除或改名，请在「检测到的实例」里重新选择" select_target "自动选择" target=auto
    for __k in version conn slow repl bp disk uptime; do lm_kv "$__k" "-"; done
    exit 0
  fi
  c_status=$(printf '%s' "$cst" | cut -d'|' -f1)
  c_health=$(printf '%s' "$cst" | cut -d'|' -f2)
  c_restarts=$(printf '%s' "$cst" | cut -d'|' -f3)
  if [ "$c_status" != running ]; then
    lm_kv state "容器$c_status"; lm_kv state_status fail
    last=$(lm_t 8 docker logs --tail 3 "$MY_CTR" 2>&1 | tail -n 2 | cut -c1-200)
    lm_check fail running "MySQL 容器未运行（$c_status）" "$last" start "启动容器"
    for __k in version conn slow repl bp disk uptime; do lm_kv "$__k" "-"; done
    exit 0
  fi
  if [ "$c_health" = unhealthy ]; then
    lm_check warn health "容器健康检查失败（unhealthy）" "docker inspect 显示 unhealthy，请查看日志" logs "查看日志"
  fi
  if [ "${c_restarts:-0}" -gt 3 ] 2>/dev/null; then
    lm_check warn restarts "容器已重启 $c_restarts 次" "频繁重启多为 OOM 或配置错误，建议查看日志" logs "查看日志"
  fi
else
  if ! my_running; then
    lm_kv state "未运行"; lm_kv state_status fail
    last=""
    if [ -n "$MY_SVC" ] && lm_has journalctl; then last=$(journalctl -u "$MY_SVC" -n 3 --no-pager -o cat 2>/dev/null | tail -n 2); fi
    lm_check fail running "MySQL 服务未运行" "${MY_SVC:+systemd 服务 $MY_SVC 状态 $(systemctl is-active "$MY_SVC" 2>/dev/null)。}$last" start "启动服务"
    for __k in version conn slow repl bp disk uptime; do lm_kv "$__k" "-"; done
    exit 0
  fi
  if [ -n "$MY_SVC" ]; then
    en=$(systemctl is-enabled "$MY_SVC" 2>/dev/null)
    case "$en" in enabled|static|alias|indirect|"") ;; *) lm_check warn autostart "未设置开机自启" "systemctl is-enabled $MY_SVC: $en" enable "设为开机自启" ;; esac
  fi
fi

# ---- 登录 ----
ST="$MY_TMP/.lm_my_st.$$"
if ! my_sql "SHOW GLOBAL STATUS; SHOW GLOBAL VARIABLES;" > "$ST"; then
  err=$(my_err)
  lm_kv state "运行中 · 无法登录"; lm_kv state_status warn
  lm_check warn login "进程在运行，但无法登录查询指标" "${err:-登录失败}。请在「配置登录账号」里填写只读监控账号（需 PROCESS、REPLICATION CLIENT 权限）。" set_credentials "配置账号"
  for __k in version conn slow repl bp disk uptime; do lm_kv "$__k" "未知"; done
  rm -f "$ST"
  exit 0
fi
v() { awk -F'\t' -v k="$1" '$1==k{print $2; exit}' "$ST"; }

ver=$(v version); comment=$(v version_comment)
case "$ver $comment" in
  *MariaDB*|*mariadb*) flavor="MariaDB" ;;
  *Percona*) flavor="Percona" ;;
  *) flavor="MySQL" ;;
esac
short_ver=$(printf '%s' "$ver" | sed 's/-.*//')
lm_kv version "$flavor $short_ver"
lm_kv flavor "$flavor"

uptime=$(v Uptime)
lm_kv uptime "$(awk -v s="${uptime:-0}" 'BEGIN{ d=int(s/86400); h=int((s%86400)/3600); m=int((s%3600)/60); if (d>0) printf "%d天%d小时", d, h; else if (h>0) printf "%d小时%d分", h, m; else printf "%d分", m }')"
lm_kv state "运行中"; lm_kv state_status ok
lm_check ok running "$flavor 运行中" "版本 $short_ver · 已运行 $(awk -v s="${uptime:-0}" 'BEGIN{printf "%.1f", s/86400}') 天"

# ---- 连接数 ----
conn=$(v Threads_connected); maxc=$(v max_connections); maxused=$(v Max_used_connections); running=$(v Threads_running)
pct=$(awk -v a="${conn:-0}" -v b="${maxc:-0}" 'BEGIN{ if (b>0) printf "%d", a*100/b; else print 0 }')
lm_kv conn "${conn:-?} / ${maxc:-?}（${pct}%）"
lm_kv threads_running "${running:-0}"
if [ "$pct" -ge 90 ]; then
  lm_kv conn_status fail
  lm_check fail conn "连接数接近上限：${conn}/${maxc}（${pct}%）" "历史峰值 ${maxused}。连接耗尽后新连接会报 Too many connections，请排查连接泄漏或调大 max_connections" processlist "查看会话"
elif [ "$pct" -ge 75 ]; then
  lm_kv conn_status warn
  lm_check warn conn "连接数偏高：${conn}/${maxc}（${pct}%）" "历史峰值 ${maxused}" processlist "查看会话"
else
  lm_kv conn_status ok
  lm_check ok conn "连接数正常：${conn}/${maxc}" "活跃线程 ${running:-0} · 历史峰值 ${maxused}"
fi
aborted=$(v Aborted_connects)
if [ "${aborted:-0}" -gt 1000 ] 2>/dev/null; then
  lm_check info aborted "累计 ${aborted} 次连接失败（Aborted_connects）" "多为密码错误或网络中断，持续增长时检查应用配置与安全组" logs "查看日志"
fi

# ---- 慢查询 ----
slow=$(v Slow_queries); slow_on=$(v slow_query_log); lqt=$(v long_query_time)
lqt_s=$(awk -v x="${lqt:-10}" 'BEGIN{printf "%g", x}')
case "$slow_on" in ON|1) slow_state="开" ;; *) slow_state="关" ;; esac
lm_kv slow "累计 ${slow:-0} · 日志$slow_state"
slow_rate=$(awk -v s="${slow:-0}" -v u="${uptime:-1}" 'BEGIN{ if (u<1) u=1; printf "%.2f", s*3600/u }')
if [ "$slow_state" = "关" ]; then
  lm_kv slow_status info
  lm_check info slow_log "未开启慢查询日志" "开启后才能定位慢 SQL；阈值 long_query_time=${lqt_s}s" enable_slow_log "开启慢日志"
elif awk -v r="$slow_rate" 'BEGIN{exit !(r>=60)}'; then
  lm_kv slow_status warn
  lm_check warn slow "慢查询偏多：平均每小时 ${slow_rate} 条" "累计 ${slow} 条（阈值 ${lqt_s}s）" slow_queries "分析慢 SQL"
else
  lm_kv slow_status ok
  lm_check ok slow "慢查询正常" "累计 ${slow:-0} 条 · 平均每小时 ${slow_rate} 条（阈值 ${lqt_s}s）"
fi

# ---- 缓冲池 ----
bps=$(v innodb_buffer_pool_size); rr=$(v Innodb_buffer_pool_read_requests); rd=$(v Innodb_buffer_pool_reads)
hit=$(awk -v r="${rr:-0}" -v d="${rd:-0}" 'BEGIN{ if (r>0) printf "%.2f", (1-d/r)*100; else print "-" }')
lm_kv bp "$(my_human "${bps:-0}") · 命中 ${hit}%"
if [ "$hit" != "-" ] && [ "${rr:-0}" -gt 100000 ] 2>/dev/null && awk -v h="$hit" 'BEGIN{exit !(h<95)}'; then
  lm_kv bp_status warn
  lm_check warn bp "缓冲池命中率偏低：${hit}%" "innodb_buffer_pool_size=$(my_human "$bps")。专用数据库服务器建议设为物理内存的 50%~70%" config_check "查看配置"
else
  lm_kv bp_status ok
fi

# ---- 复制 ----
RS="$MY_TMP/.lm_my_rs.$$"
my_sqlv 'SHOW REPLICA STATUS\G' > "$RS" 2>/dev/null || my_sqlv 'SHOW SLAVE STATUS\G' > "$RS" 2>/dev/null || : > "$RS"
rf() { awk -v k1="$1" -v k2="$2" '{ k=$0; sub(/:.*/, "", k); gsub(/^[ \t]+/, "", k) } (k==k1 || k==k2) { sub(/^[^:]*: ?/, ""); print; exit }' "$RS"; }
if [ -s "$RS" ] && grep -qE '(Replica|Slave)_IO_Running' "$RS"; then
  io=$(rf Replica_IO_Running Slave_IO_Running); sq=$(rf Replica_SQL_Running Slave_SQL_Running)
  lag=$(rf Seconds_Behind_Source Seconds_Behind_Master); src=$(rf Source_Host Master_Host)
  ioerr=$(rf Last_IO_Error Last_IO_Error); sqlerr=$(rf Last_SQL_Error Last_SQL_Error)
  if [ "$io" = Yes ] && [ "$sq" = Yes ]; then
    if [ "${lag:-0}" != NULL ] && [ "${lag:-0}" -ge 300 ] 2>/dev/null; then
      lm_kv repl "从库 · 延迟 ${lag}s"; lm_kv repl_status warn
      lm_check warn repl "主从延迟 ${lag} 秒" "主库 $src。大事务、从库性能不足或单线程回放都会导致延迟" replication "复制详情"
    else
      lm_kv repl "从库 · 延迟 ${lag:-0}s"; lm_kv repl_status ok
      lm_check ok repl "主从复制正常" "主库 $src · 延迟 ${lag:-0}s"
    fi
  else
    lm_kv repl "从库 · 复制中断"; lm_kv repl_status fail
    lm_check fail repl "主从复制中断（IO=$io / SQL=$sq）" "$(printf '%s %s' "$ioerr" "$sqlerr" | cut -c1-240)" replication "复制详情"
  fi
else
  replicas=$(my_sql "SELECT COUNT(*) FROM information_schema.processlist WHERE command LIKE 'Binlog Dump%'" 2>/dev/null)
  if [ "${replicas:-0}" -gt 0 ] 2>/dev/null; then
    lm_kv repl "主库 · ${replicas} 个从库"
  else
    lm_kv repl "单机 / 主库"
  fi
  lm_kv repl_status info
fi
rm -f "$RS"

# ---- 磁盘 ----
datadir=$(v datadir); logerr=$(v log_error)
lm_kv datadir "${datadir:-未知}"; lm_kv log_error "${logerr:-未知}"
data_mb=$(my_sql "SELECT ROUND(IFNULL(SUM(data_length+index_length),0)/1048576,1) FROM information_schema.tables" 2>/dev/null)
dfp=""
if [ -n "$datadir" ]; then dfp=$(my_exec df -P "$datadir" 2>/dev/null | awk 'NR==2{gsub(/%/,"",$5); print $5}'); fi
data_h=$(awk -v m="${data_mb:-0}" 'BEGIN{ if (m>=1024) printf "%.1fG", m/1024; else printf "%.0fM", m }')
lm_kv disk "数据 ${data_h} · 分区 ${dfp:-?}%"
if [ -z "$dfp" ]; then
  lm_kv disk_status unknown
elif [ "$dfp" -ge 90 ]; then
  lm_kv disk_status fail
  lm_check fail disk "数据目录分区已用 ${dfp}%" "$datadir。磁盘写满会导致 MySQL 无法写入甚至崩溃，请清理 binlog / 日志或扩容" binlog_status "查看 binlog"
elif [ "$dfp" -ge 80 ]; then
  lm_kv disk_status warn
  lm_check warn disk "数据目录分区已用 ${dfp}%" "$datadir" binlog_status "查看 binlog"
else
  lm_kv disk_status ok
  lm_check ok disk "磁盘空间充足（分区 ${dfp}%）" "数据目录 $datadir · 数据量 $data_h"
fi

# ---- 长时间运行的 SQL ----
long=$(my_sql "SELECT id, IFNULL(user,'-'), IFNULL(db,'-'), time, IFNULL(NULLIF(state,''),'-'), REPLACE(REPLACE(IFNULL(NULLIF(LEFT(info,100),''),'-'),CHAR(10),' '),CHAR(9),' ') FROM information_schema.processlist WHERE command NOT IN ('Sleep','Daemon','Binlog Dump','Binlog Dump GTID') AND time >= 10 AND id <> CONNECTION_ID() ORDER BY time DESC LIMIT 10" 2>/dev/null)
nlong=0
TAB=$(printf '\t')
printf '%s\n' "$long" | while IFS="$TAB" read -r pid puser pdb ptime pstate pinfo; do
  [ -n "$pid" ] || continue
  st=warn; [ "$ptime" -ge 300 ] 2>/dev/null && st=fail
  lm_row long_queries id="$pid" user="$puser@$pdb" time="${ptime}s" state_text="$pstate" sql="$pinfo" state="$st"
done
nlong=$(printf '%s\n' "$long" | grep -c .)
worst=$(printf '%s\n' "$long" | awk -F'\t' 'NR==1{print $1 "\t" $4}')
if [ "$nlong" -gt 0 ]; then
  wid=$(printf '%s' "$worst" | cut -f1); wt=$(printf '%s' "$worst" | cut -f2)
  if [ "${wt:-0}" -ge 300 ] 2>/dev/null; then
    lm_check warn long_query "有 ${nlong} 条 SQL 运行超过 10 秒，最长 ${wt} 秒" "会话 $wid 运行最久，长查询会占用锁与连接；确认无用后可终止" kill_query "终止最长查询" id="$wid"
  else
    lm_check info long_query "有 ${nlong} 条 SQL 运行超过 10 秒" "最长 ${wt} 秒（会话 $wid）" processlist "查看会话"
  fi
fi

# ---- 近期错误日志 ----
errs=""
if [ "$MY_MODE" = docker ]; then
  errs=$(lm_t 10 docker logs --tail 500 "$MY_CTR" 2>&1 | grep -cE '\[ERROR\]')
else
  lf=$logerr
  case "$lf" in ./*|[!/]*) [ -n "$datadir" ] && lf="${datadir%/}/${lf#./}" ;; esac
  if [ -n "$lf" ] && [ -r "$lf" ]; then
    errs=$(tail -n 500 "$lf" 2>/dev/null | grep -cE '\[ERROR\]')
  elif [ -n "$MY_SVC" ] && lm_has journalctl; then
    errs=$(journalctl -u "$MY_SVC" -n 500 --no-pager -o cat 2>/dev/null | grep -cE '\[ERROR\]')
  fi
fi
if [ -n "$errs" ]; then
  lm_kv errors "$errs"
  if [ "$errs" -ge 10 ]; then
    lm_check warn errors "最近 500 行日志有 ${errs} 条 [ERROR]" "" logs "查看日志"
  fi
fi

rm -f "$ST"
exit 0
