# 访问日志状态码分布与 5xx 排错统计（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
ACCLOG=$(nginx_access_log "$BIN")
[ -n "$ACCLOG" ] && [ -r "$ACCLOG" ] || lm_die "未找到可读的 access.log" 20

lines=${LM_PARAM_LINES:-1000}
tmp=$(mktemp 2>/dev/null || echo "/tmp/lm_ng_acc_$$")
tail -n "$lines" "$ACCLOG" 2>/dev/null > "$tmp"
actual=$(wc -l < "$tmp" | tr -d ' ')

echo "=== $ACCLOG（分析最近 $actual 行）==="
echo ""
echo "--- HTTP 状态码分布 ---"
awk '{for(i=1;i<=NF;i++) if($i~/^[1-5][0-9][0-9]$/){c[$i]++; break}} END{for(k in c) printf "%s : %d\n", k, c[k]}' "$tmp" | sort

echo ""
echo "--- 最近 5xx 请求（最多 15 条）---"
out5xx=$(awk '{for(i=1;i<=NF;i++) if($i~/^5[0-9][0-9]$/){print; break}}' "$tmp" | tail -n 15)
if [ -n "$out5xx" ]; then
  printf '%s\n' "$out5xx"
else
  echo "（无 5xx 错误）"
fi

echo ""
echo "--- 来源 IP Top 10 ---"
awk '{c[$1]++} END{for(k in c) printf "%6d  %s\n", c[k], k}' "$tmp" | sort -rn | head -n 10

rm -f "$tmp"
