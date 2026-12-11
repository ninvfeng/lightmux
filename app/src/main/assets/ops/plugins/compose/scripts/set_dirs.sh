# 保存额外的 Compose 项目扫描目录到 ~/.lightmux/ops/compose-dirs.conf。
. "$LM_PLUGIN_DIR/scripts/common.sh"

mkdir -p "$(dirname "$COMPOSE_DIRS_FILE")"
lm_backup "$COMPOSE_DIRS_FILE" >/dev/null

raw="${LM_PARAM_DIRS:-}"
if [ -z "$(printf '%s' "$raw" | tr -d '[:space:]')" ]; then
  rm -f "$COMPOSE_DIRS_FILE"
  lm_result ok "已清空自定义扫描目录，将使用默认目录"
  exit 0
fi

tmp="$LM_JOB_DIR/dirs.tmp"
: > "$tmp"
count=0
printf '%s\n' "$raw" | while IFS= read -r line; do
  d=$(printf '%s' "$line" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
  [ -n "$d" ] || continue
  printf '%s\n' "$d" >> "$tmp"
done

count=$(wc -l < "$tmp" | tr -d ' ')
mv "$tmp" "$COMPOSE_DIRS_FILE"
lm_log "已保存 $count 个自定义扫描目录到 $COMPOSE_DIRS_FILE："
cat "$COMPOSE_DIRS_FILE"
lm_result ok "已更新自定义扫描目录（$count 个），刷新面板即可生效"
