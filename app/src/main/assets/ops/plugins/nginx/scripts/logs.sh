# 查看错误日志（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
ERRLOG=$(nginx_error_log "$BIN")
[ -n "$ERRLOG" ] && [ -r "$ERRLOG" ] || lm_die "未找到可读的 error.log" 20

lines=${LM_PARAM_LINES:-120}
kw=${LM_PARAM_KEYWORD:-}

echo "=== $ERRLOG（最近 $lines 行）==="
if [ -n "$kw" ]; then
  tail -n "$lines" "$ERRLOG" 2>&1 | grep -iF -- "$kw" || echo "（最近 $lines 行未匹配到关键字：$kw）"
else
  tail -n "$lines" "$ERRLOG" 2>&1
fi
