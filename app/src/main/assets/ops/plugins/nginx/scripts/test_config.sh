# 校验 Nginx 配置语法（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

BIN=$(nginx_bin) || lm_die "未找到 nginx 可执行文件" 20
out=$(lm_t 15 "$BIN" -t 2>&1)
rc=$?
printf '%s\n' "$out"
if [ "$rc" -eq 0 ]; then
  lm_check ok syntax "配置语法校验通过" "$BIN -t"
  lm_result ok "配置语法正确"
else
  lm_check fail syntax "配置语法校验失败" "$(printf '%s\n' "$out" | grep -E 'emerg|error|failed' | head -n 1)"
  lm_result fail "配置语法有误"
fi
exit "$rc"
