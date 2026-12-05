# 面板刷新：CPU 负载、内存、磁盘/Inode、异常 systemd 服务、时间同步、OOM、监听端口、高占用进程
. "$LM_PLUGIN_DIR/scripts/common.sh"

lm_kv os "$LM_OS_NAME · $LM_ARCH"
lm_kv kernel "$(uname -r 2>/dev/null || echo 未知)"
lm_kv hostname "$(hostname 2>/dev/null || echo 未知)"

# ---- 运行时间 ----
up_sec=$(awk '{print int($1)}' /proc/uptime 2>/dev/null)
if [ -n "$up_sec" ]; then
  days=$((up_sec / 86400))
  hours=$(( (up_sec % 86400) / 3600 ))
  mins=$(( (up_sec % 3600) / 60 ))
  if [ "$days" -gt 0 ]; then
    lm_kv uptime "${days}天 ${hours}小时"
  elif [ "$hours" -gt 0 ]; then
    lm_kv uptime "${hours}小时 ${mins}分"
  else
    lm_kv uptime "${mins}分钟"
  fi
else
  lm_kv uptime "未知"
fi

# ---- CPU 负载 ----
cores=$(nproc 2>/dev/null || grep -c '^processor' /proc/cpuinfo 2>/dev/null || echo 1)
[ "${cores:-0}" -lt 1 ] && cores=1
load1=$(awk '{print $1}' /proc/loadavg 2>/dev/null)
load5=$(awk '{print $2}' /proc/loadavg 2>/dev/null)
load15=$(awk '{print $3}' /proc/loadavg 2>/dev/null)
if [ -n "$load1" ]; then
  lm_kv load "${load1}（${cores}核）"
  load_level=$(awk -v l="$load1" -v c="$cores" 'BEGIN{
    if (l >= c * 3) print "fail"
    else if (l >= c * 1.5) print "warn"
    else print "ok"
  }')
  lm_kv load_status "$load_level"
  case "$load_level" in
    fail) lm_check fail load "CPU 负载过高（${load1}）" "${cores} 核 · 1/5/15m: ${load1} / ${load5} / ${load15}" ;;
    warn) lm_check warn load "CPU 负载偏高（${load1}）" "${cores} 核 · 1/5/15m: ${load1} / ${load5} / ${load15}" ;;
    *)    lm_check ok   load "CPU 负载正常（${load1}）" "${cores} 核 · 1/5/15m: ${load1} / ${load5} / ${load15}" ;;
  esac
else
  lm_kv load "未知"; lm_kv load_status unknown
fi

# ---- 内存与 Swap ----
mem_info=$(awk '
  /^MemTotal:/ {t=$2}
  /^MemAvailable:/ {a=$2}
  /^MemFree:/ {f=$2}
  /^Buffers:/ {b=$2}
  /^Cached:/ {c=$2}
  /^SwapTotal:/ {st=$2}
  /^SwapFree:/ {sf=$2}
  END {
    if (t > 0) {
      avail = (a > 0) ? a : (f + b + c)
      used = t - avail
      pct = int(used * 100 / t)
      spct = (st > 0) ? int((st - sf) * 100 / st) : -1
      printf "%d %d %d %d %d\n", pct, avail, t, spct, st
    }
  }
' /proc/meminfo 2>/dev/null)

if [ -n "$mem_info" ]; then
  mem_pct=$(printf '%s' "$mem_info" | cut -d' ' -f1)
  mem_avail_kb=$(printf '%s' "$mem_info" | cut -d' ' -f2)
  mem_total_kb=$(printf '%s' "$mem_info" | cut -d' ' -f3)
  swap_pct=$(printf '%s' "$mem_info" | cut -d' ' -f4)
  swap_total_kb=$(printf '%s' "$mem_info" | cut -d' ' -f5)
  avail_h=$(fmt_kb "$mem_avail_kb")
  total_h=$(fmt_kb "$mem_total_kb")
  lm_kv mem_used "${mem_pct}%（剩 ${avail_h}）"
  if [ "$mem_pct" -ge 95 ]; then
    lm_kv mem_status fail
    lm_check fail memory "内存使用 ${mem_pct}%" "剩余 ${avail_h} / 总计 ${total_h}，可能触发 OOM"
  elif [ "$mem_pct" -ge 85 ]; then
    lm_kv mem_status warn
    lm_check warn memory "内存使用 ${mem_pct}%" "剩余 ${avail_h} / 总计 ${total_h}"
  else
    lm_kv mem_status ok
    lm_check ok memory "内存使用 ${mem_pct}%" "剩余 ${avail_h} / 总计 ${total_h}"
  fi
  if [ "$swap_pct" -ge 0 ]; then
    lm_kv swap_used "${swap_pct}%（共 $(fmt_kb "$swap_total_kb")）"
  else
    lm_kv swap_used "未启用"
  fi
else
  lm_kv mem_used "未知"; lm_kv mem_status unknown; lm_kv swap_used "未知"
fi

# ---- 磁盘与 Inode ----
root_df=$(df -P / 2>/dev/null | awk 'NR==2{print $5" "$4}')
root_use=$(printf '%s' "$root_df" | cut -d' ' -f1 | tr -d '%')
root_avail_kb=$(printf '%s' "$root_df" | cut -d' ' -f2)
if [ -n "$root_use" ]; then
  root_avail=$(fmt_kb "$root_avail_kb")
  lm_kv disk_used "${root_use}%（剩 ${root_avail}）"
  if [ "$root_use" -ge 90 ]; then
    lm_kv disk_status fail
  elif [ "$root_use" -ge 80 ]; then
    lm_kv disk_status warn
  else
    lm_kv disk_status ok
  fi
else
  lm_kv disk_used "未知"; lm_kv disk_status unknown
fi

disk_bad=0
tmp_df=$(mktemp 2>/dev/null || echo "/tmp/lm_sys_df_$$")
df -P -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null | awk 'NR>1 && $1 ~ /^\// {print $5" "$4" "$6}' > "$tmp_df"
while IFS=' ' read -r pct_s akb mnt; do
  [ -n "$mnt" ] || continue
  pct=$(printf '%s' "$pct_s" | tr -d '%')
  case "$pct" in ''|*[!0-9]*) continue ;; esac
  avail_h=$(fmt_kb "$akb")
  if [ "$pct" -ge 90 ]; then
    disk_bad=$((disk_bad + 1))
    lm_check fail "disk_${disk_bad}" "分区 $mnt 使用 ${pct}%" "剩余 ${avail_h}，即将耗尽" clean_logs "清理系统日志"
  elif [ "$pct" -ge 80 ]; then
    disk_bad=$((disk_bad + 1))
    lm_check warn "disk_${disk_bad}" "分区 $mnt 使用 ${pct}%" "剩余 ${avail_h}" disk_top "排查大目录" path="$mnt"
  fi
done < "$tmp_df"
rm -f "$tmp_df"
if [ "$disk_bad" -eq 0 ] && [ -n "$root_use" ]; then
  lm_check ok disk "所有本地分区空间充足" "根分区 ${root_use}%（剩余 $(fmt_kb "$root_avail_kb")）"
fi

# Inode 检查（小文件撑爆 inode 时 df -h 看不出来）
inode_bad=0
tmp_in=$(mktemp 2>/dev/null || echo "/tmp/lm_sys_in_$$")
df -Pi -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null | awk 'NR>1 && $1 ~ /^\// {print $5" "$6}' > "$tmp_in"
while IFS=' ' read -r ipct_s mnt; do
  [ -n "$mnt" ] || continue
  ipct=$(printf '%s' "$ipct_s" | tr -d '%')
  case "$ipct" in ''|*[!0-9]*) continue ;; esac
  if [ "$ipct" -ge 90 ]; then
    inode_bad=$((inode_bad + 1))
    lm_check fail "inode_${inode_bad}" "分区 $mnt Inode 使用 ${ipct}%" "小文件过多会导致无法创建新文件" disk_top "排查目录" path="$mnt"
  elif [ "$ipct" -ge 80 ]; then
    inode_bad=$((inode_bad + 1))
    lm_check warn "inode_${inode_bad}" "分区 $mnt Inode 使用 ${ipct}%" "注意小文件堆积"
  fi
done < "$tmp_in"
rm -f "$tmp_in"

# ---- systemd 异常服务 ----
failed_cnt=0
if [ "$LM_INIT" = systemd ] && lm_has systemctl; then
  tmp_units=$(mktemp 2>/dev/null || echo "/tmp/lm_sys_u_$$")
  lm_t 10 systemctl --failed --no-legend --no-pager --plain 2>/dev/null | awk '{print $1}' > "$tmp_units"
  while IFS= read -r unit; do
    [ -n "$unit" ] || continue
    failed_cnt=$((failed_cnt + 1))
    if [ "$failed_cnt" -le 5 ]; then
      lm_check fail "unit_${failed_cnt}" "服务 $unit 异常" "systemd 状态 failed" restart_unit "重启服务" unit="$unit"
    fi
  done < "$tmp_units"
  rm -f "$tmp_units"
  if [ "$failed_cnt" -eq 0 ]; then
    lm_kv failed_units "0 个"; lm_kv units_status ok
    lm_check ok units "systemd 无异常服务"
  else
    lm_kv failed_units "${failed_cnt} 个失败"; lm_kv units_status fail
    [ "$failed_cnt" -gt 5 ] && lm_check fail unit_more "还有 $((failed_cnt - 5)) 个失败服务" "可点击「系统错误日志」进一步排查"
  fi
else
  lm_kv failed_units "非 systemd"; lm_kv units_status info
fi

# ---- 时间同步 ----
if lm_has timedatectl && [ "$LM_INIT" = systemd ]; then
  synced=$(lm_t 5 timedatectl show -p NTPSynchronized --value 2>/dev/null)
  [ -z "$synced" ] && synced=$(lm_t 5 timedatectl status 2>/dev/null | awk '/synchronized:|NTP synchronized:/ {print $NF; exit}')
  case "$synced" in
    yes|true)
      lm_kv ntp_state "已同步"; lm_kv ntp_status ok
      lm_check ok ntp "系统时间已同步" "$(date '+%Y-%m-%d %H:%M:%S %Z')"
      ;;
    no|false)
      lm_kv ntp_state "未同步"; lm_kv ntp_status warn
      lm_check warn ntp "NTP 时间未同步" "集群或证书校验可能受时间漂移影响"
      ;;
    *)
      lm_kv ntp_state "未知"; lm_kv ntp_status unknown
      ;;
  esac
else
  lm_kv ntp_state "未知"; lm_kv ntp_status unknown
fi

# ---- OOM 记录检查 ----
if lm_has dmesg; then
  oom_line=$(lm_t 5 dmesg -T 2>/dev/null | grep -i 'Out of memory\|Killed process' | tail -n 1)
  if [ -n "$oom_line" ]; then
    lm_check warn oom "内核日志发现 OOM 记录" "$oom_line"
  fi
fi

# ---- 监听端口表（前 25 个）----
tmp_ports=$(mktemp 2>/dev/null || echo "/tmp/lm_sys_p_$$")
if lm_has ss; then
  ss -ltnp 2>/dev/null | awk 'NR>1 {
    addr=$4; proc="-"
    if (match($0, /"[^"]+"/)) proc=substr($0, RSTART+1, RLENGTH-2)
    print addr "|" proc
  }' | sort -u | head -n 25 > "$tmp_ports"
elif lm_has netstat; then
  netstat -ltnp 2>/dev/null | awk 'NR>2 && $6=="LISTEN" {print $4 "|" $7}' | sort -u | head -n 25 > "$tmp_ports"
else
  : > "$tmp_ports"
fi
while IFS='|' read -r addr proc; do
  [ -n "$addr" ] || continue
  lm_row ports listen="$addr" process="${proc:-未知}" state=ok
done < "$tmp_ports"
rm -f "$tmp_ports"

# ---- 高占用进程表（CPU/内存 Top 8）----
tmp_ps=$(mktemp 2>/dev/null || echo "/tmp/lm_sys_ps_$$")
ps -eo pid=,comm=,%cpu=,%mem= --sort=-%cpu 2>/dev/null | head -n 8 > "$tmp_ps"
if [ ! -s "$tmp_ps" ]; then
  ps -eo pid=,comm=,%cpu=,%mem= 2>/dev/null | sort -k3 -rn | head -n 8 > "$tmp_ps"
fi
while read -r pid comm cpu mem; do
  [ -n "$pid" ] || continue
  pstate=$(awk -v c="${cpu:-0}" -v m="${mem:-0}" 'BEGIN{
    if (c >= 90 || m >= 50) print "warn"
    else print "ok"
  }')
  lm_row procs name="$comm" pid="$pid" cpu="${cpu}%" mem="${mem}%" state="$pstate"
done < "$tmp_ps"
rm -f "$tmp_ps"

exit 0
