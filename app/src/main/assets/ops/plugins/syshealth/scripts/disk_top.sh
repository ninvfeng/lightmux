# 排查大目录与大文件（只读）
. "$LM_PLUGIN_DIR/scripts/common.sh"

target=${LM_PARAM_PATH:-/var}
[ -d "$target" ] || lm_die "目录不存在：$target" 20

echo "=== $target 子目录占用 Top 20（不跨文件系统）==="
lm_t 45 du -x -h --max-depth=1 "$target" 2>/dev/null | sort -hr | head -n 20

echo ""
echo "=== $target 下大于 100MB 的文件（最多 15 个）==="
lm_t 30 find "$target" -xdev -type f -size +100M -exec ls -lh {} + 2>/dev/null | sort -k5 -hr | head -n 15
