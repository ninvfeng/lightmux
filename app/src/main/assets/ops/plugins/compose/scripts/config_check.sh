# 校验 Compose 配置语法与服务定义。只读。
. "$LM_PLUGIN_DIR/scripts/common.sh"

detect_compose || lm_die "未检测到 Docker Compose" 20
require_compose_dir "$LM_PARAM_DIR"

cf=$(find_compose_file "$LM_PARAM_DIR")
echo "配置文件：$cf"
echo

if ! err=$(run_compose_t 20 "$LM_PARAM_DIR" config --quiet 2>&1); then
  echo "### 配置校验失败"
  printf '%s\n' "$err"
  lm_result fail "Compose 配置存在错误"
  exit 1
fi

echo "### 语法校验通过"
echo
echo "### 已定义的服务"
run_compose_t 20 "$LM_PARAM_DIR" config --services 2>&1 || true
echo
echo "### 使用的镜像"
run_compose_t 20 "$LM_PARAM_DIR" config --images 2>&1 || true
lm_result ok "Compose 配置校验通过"
exit 0
