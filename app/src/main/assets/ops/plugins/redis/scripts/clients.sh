# 连接来源：按 IP 与客户端名统计，列出空闲最久与输出缓冲最大的连接
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap 'rd_cleanup; rm -f "$CL"' EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
CL="$RD_TMP/.lm_rd_cl.$$"
rd_cli CLIENT LIST > "$CL"
echo "### 共 $(grep -c . "$CL") 个连接，按来源 IP 统计"
sed -n 's/.* addr=\([^ ]*\):[0-9]* .*/\1/p' "$CL" | sort | uniq -c | sort -rn | head -n 20
echo
echo "### 按客户端名统计"
sed -n 's/.* name=\([^ ]*\) .*/\1/p' "$CL" | sed 's/^$/(未命名)/' | sort | uniq -c | sort -rn | head -n 10
echo
echo "### 空闲最久的 10 个连接（idle 秒）"
awk '{ for (i=1;i<=NF;i++) { split($i, kv, "="); f[kv[1]]=kv[2] } print f["idle"], f["addr"], f["name"], "db=" f["db"], "cmd=" f["cmd"] }' "$CL" | sort -rn | head -n 10
echo
echo "### 输出缓冲最大的 5 个连接（omem 字节）"
awk '{ for (i=1;i<=NF;i++) { split($i, kv, "="); f[kv[1]]=kv[2] } print f["omem"], f["addr"], "cmd=" f["cmd"] }' "$CL" | sort -rn | head -n 5
