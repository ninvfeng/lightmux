# 慢日志：最近 N 条，按「耗时 / 命令」整理
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
n=${LM_PARAM_COUNT:-20}
th=$(rd_cfg slowlog-log-slower-than)
echo "### 慢日志（阈值 $(awk -v t="${th:-10000}" 'BEGIN{printf "%g", t/1000}') ms，共 $(rd_cli SLOWLOG LEN) 条，显示最近 $n 条）"
# 非 tty 时每条记录按行平铺：id / 时间戳 / 耗时微秒 / 命令各参数 / 客户端地址 / 客户端名
rd_cli SLOWLOG GET "$n" | awk '
  function flush() { if (id != "") printf "#%s  %s  %.1fms  %s\n", id, ts, us/1000, cmd }
  BEGIN { id="" }
  { lines[NR]=$0 }
  END {
    i=1
    while (i <= NR) {
      if (lines[i] ~ /^[0-9]+$/ && lines[i+1] ~ /^[0-9]{9,}$/ && lines[i+2] ~ /^[0-9]+$/) {
        flush()
        id=lines[i]; "date -d @" lines[i+1] " +%m-%d\\ %H:%M:%S 2>/dev/null" | getline ts; us=lines[i+2]; cmd=""
        i+=3; continue
      }
      if (id != "" && length(cmd) < 160) cmd = cmd " " lines[i]
      i++
    }
    flush()
  }'
echo
echo "提示：KEYS *、大 Key 的 HGETALL / SMEMBERS / LRANGE 0 -1、DEL 大 Key 都会阻塞 Redis。"
