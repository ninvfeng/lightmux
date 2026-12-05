# 系统巡检插件共用函数

lm_t() {
  __sec=$1; shift
  if lm_has timeout; then timeout "$__sec" "$@"; else "$@"; fi
}

fmt_kb() {
  awk -v k="${1:-0}" 'BEGIN{
    if (k >= 1048576) printf "%.1fG", k/1048576
    else if (k >= 1024) printf "%dM", k/1024
    else printf "%dK", k
  }'
}
