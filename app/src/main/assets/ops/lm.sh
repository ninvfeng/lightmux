# lightmux 运维插件函数库 —— 由 App 随插件一起下发，并在每个动作脚本运行前自动 source。
# 插件不需要自带这个文件，也不要修改它。只依赖 POSIX sh + coreutils（BusyBox 亦可）。
#
# 退出码约定：0 成功 · 10 已是目标状态（跳过） · 20 前置条件不满足 · 其他为失败。

# ---- JSON 字符串转义：去控制字符、转义 \ 与 "、换行变 \n ----
lm__js() {
  printf '%s' "$1" | tr '\t' ' ' | tr -d '\000-\010\013-\037' \
    | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' \
    | awk 'BEGIN{ORS=""} NR>1{print "\\n"} {print}'
}

# 把 k=v 参数列表转成 JSON 对象体：a=1 b=x → "a":"1","b":"x"
lm__kvjson() {
  __lm_out=""
  for __lm_kv in "$@"; do
    __lm_k=${__lm_kv%%=*}
    __lm_v=${__lm_kv#*=}
    [ -n "$__lm_out" ] && __lm_out="$__lm_out,"
    __lm_out="$__lm_out\"$(lm__js "$__lm_k")\":\"$(lm__js "$__lm_v")\""
  done
  printf '%s' "$__lm_out"
}

# 步骤标题：lm_step "安装 Docker Engine"
lm_step() { printf '__LM_EV__:step:{"title":"%s"}\n' "$(lm__js "$1")"; }

# 进度 0-100：lm_progress 40
lm_progress() { printf '__LM_EV__:progress:{"percent":%d}\n' "$1"; }

# 检查项：lm_check <ok|warn|fail|unknown|info> <id> <标题> [详情] [修复动作id] [修复按钮文字] [参数k=v ...]
#   lm_check fail daemon "dockerd 未运行" "systemctl is-active: inactive" start "启动 Docker"
#   lm_check warn c_web "容器 web 异常退出" "退出码 137" container_restart "重启" name=web
lm_check() {
  __lm_st=$1; __lm_id=$2; __lm_title=$3; __lm_detail=${4-}; __lm_fix=${5-}; __lm_fixlabel=${6-}
  __lm_fixjson=""
  if [ -n "$__lm_fix" ]; then
    # shift 超过参数个数在 dash 里是特殊内建错误，会直接终止脚本，必须先判断
    if [ $# -ge 6 ]; then shift 6; else set --; fi
    __lm_fixjson=",\"fix\":{\"action\":\"$(lm__js "$__lm_fix")\",\"label\":\"$(lm__js "$__lm_fixlabel")\",\"params\":{$(lm__kvjson "$@")}}"
  fi
  printf '__LM_EV__:check:{"id":"%s","status":"%s","title":"%s","detail":"%s"%s}\n' \
    "$(lm__js "$__lm_id")" "$__lm_st" "$(lm__js "$__lm_title")" "$(lm__js "$__lm_detail")" "$__lm_fixjson"
}

# 键值数据，面板 stats/text 用 ${key} 引用：lm_kv version "27.3.1"
lm_kv() { printf '__LM_EV__:kv:{"key":"%s","value":"%s"}\n' "$(lm__js "$1")" "$(lm__js "$2")"; }

# 本机没有部署这个服务（未安装、也没找到容器）：综合巡检把它归为「未部署」，不算异常。
#   lm_absent "未检测到 MySQL（宿主机与 Docker 容器均无）"
lm_absent() { lm_kv lm_absent "${1:-未部署}"; }

# 表格行，面板 table 的 source 对应表名：lm_row containers name=web image=nginx status="Up 3h" state=ok
lm_row() { __lm_t=$1; shift; printf '__LM_EV__:row:{"table":"%s","cells":{%s}}\n' "$(lm__js "$__lm_t")" "$(lm__kvjson "$@")"; }

# 最终结论（任务页顶部显示）：lm_result ok "Docker 27.3.1 安装完成"
lm_result() { printf '__LM_EV__:result:{"status":"%s","message":"%s"}\n' "$1" "$(lm__js "$2")"; }

lm_log() { printf '%s\n' "$*"; }
lm_warn() { printf '[警告] %s\n' "$*"; }

# 失败退出：lm_die "找不到包管理器" [退出码，默认 1]
lm_die() { lm_result fail "$1"; exit "${2:-1}"; }

lm_has() { command -v "$1" >/dev/null 2>&1; }
lm_is_dry() { [ "${LM_DRY_RUN:-0}" = 1 ]; }

# 回显并执行命令；预演模式（LM_DRY_RUN=1）下只回显。失败时返回原退出码，是否中止由脚本决定。
#   lm_run apt-get install -y docker-ce || lm_die "安装失败"
lm_run() {
  printf '+ %s\n' "$*"
  if lm_is_dry; then return 0; fi
  "$@"
}

# 改文件前先备份到任务目录：lm_backup /etc/docker/daemon.json → 输出备份路径（文件不存在时输出空）
lm_backup() {
  [ -e "$1" ] || return 0
  __lm_dst="$LM_JOB_DIR/backup$1"
  mkdir -p "$(dirname "$__lm_dst")" && cp -p "$1" "$__lm_dst" && printf '%s\n' "$__lm_dst"
}

# 系统识别：脚本里直接用下面这些变量，不要自己再解析 /etc/os-release。
#   LM_OS_ID       ubuntu / debian / centos / rocky / openEuler / kylin / uos / anolis ...
#   LM_OS_VERSION  VERSION_ID，如 22.04、9.4、22.03
#   LM_OS_FAMILY   debian / rhel / suse / alpine / arch / unknown
#   LM_ARCH        x86_64 / aarch64 / ...
#   LM_PKG         apt-get / dnf / yum / zypper / apk / pacman / 空
#   LM_INIT        systemd / other
lm_detect() {
  LM_OS_ID=unknown; LM_OS_VERSION=""; LM_OS_LIKE=""; LM_OS_NAME=""
  if [ -r /etc/os-release ]; then
    LM_OS_ID=$(. /etc/os-release; printf '%s' "${ID:-unknown}")
    LM_OS_VERSION=$(. /etc/os-release; printf '%s' "${VERSION_ID:-}")
    LM_OS_LIKE=$(. /etc/os-release; printf '%s' "${ID_LIKE:-}")
    LM_OS_NAME=$(. /etc/os-release; printf '%s' "${PRETTY_NAME:-}")
  fi
  case " $LM_OS_ID $LM_OS_LIKE " in
    *" debian "*|*" ubuntu "*|*" uos "*|*" deepin "*|*" linuxmint "*) LM_OS_FAMILY=debian ;;
    *" rhel "*|*" centos "*|*" fedora "*|*" rocky "*|*" almalinux "*|*" anolis "*|*" openEuler "*|*" openeuler "*|*" kylin "*|*" opencloudos "*|*" tencentos "*|*" ol "*|*" alinux "*) LM_OS_FAMILY=rhel ;;
    *" suse "*|*" opensuse "*|*" sles "*) LM_OS_FAMILY=suse ;;
    *" alpine "*) LM_OS_FAMILY=alpine ;;
    *" arch "*|*" manjaro "*) LM_OS_FAMILY=arch ;;
    *) LM_OS_FAMILY=unknown ;;
  esac
  LM_ARCH=$(uname -m 2>/dev/null || echo unknown)
  case "$LM_ARCH" in arm64) LM_ARCH=aarch64 ;; amd64) LM_ARCH=x86_64 ;; esac
  LM_PKG=""
  for __lm_p in apt-get dnf yum zypper apk pacman; do
    if lm_has "$__lm_p"; then LM_PKG=$__lm_p; break; fi
  done
  if [ -d /run/systemd/system ]; then LM_INIT=systemd; else LM_INIT=other; fi
  export LM_OS_ID LM_OS_VERSION LM_OS_LIKE LM_OS_NAME LM_OS_FAMILY LM_ARCH LM_PKG LM_INIT
}

lm_detect
