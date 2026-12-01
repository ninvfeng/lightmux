# 安装 Docker Engine。三种来源：软件源（可换国内镜像站）/ 发行版自带包 / 服务器上已有的离线静态包。
# 幂等：已安装且在运行时直接返回 10（已是目标状态）。
. "$LM_PLUGIN_DIR/scripts/common.sh"

src=${LM_PARAM_SOURCE:-repo}
lm_log "系统：$LM_OS_NAME（$LM_OS_ID $LM_OS_VERSION，$LM_OS_FAMILY）· 架构 $LM_ARCH · 包管理器 ${LM_PKG:-无} · init $LM_INIT"
lm_is_dry && lm_log "【预演模式】只列出将要执行的命令，不做任何改动"

if docker_ok; then
  lm_result ok "已安装 Docker $(docker_version) 且正在运行，无需重复安装"
  exit 10
fi
if lm_has docker && [ "$LM_INIT" = systemd ]; then
  lm_step "已安装但未运行，尝试启动"
  lm_run systemctl enable --now docker
  if lm_is_dry || docker_ok; then lm_result ok "Docker 已启动"; exit 0; fi
  lm_die "Docker 已安装但启动失败，请查看健康检查或用 AI 诊断"
fi

[ "$(id -u)" = 0 ] || lm_die "需要 root 权限" 20

install_repo() {
  case "${LM_PARAM_REPO_MIRROR:-aliyun}" in
    aliyun) base=https://mirrors.aliyun.com/docker-ce ;;
    tuna) base=https://mirrors.tuna.tsinghua.edu.cn/docker-ce ;;
    ustc) base=https://mirrors.ustc.edu.cn/docker-ce ;;
    official) base=https://download.docker.com ;;
    custom) base=${LM_PARAM_REPO_URL%/} ;;
  esac
  [ -n "$base" ] || lm_die "没有填写软件源地址" 20
  lm_log "软件源：$base"
  pkgs="docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin"

  case "$LM_OS_FAMILY" in
    debian)
      codename=$(. /etc/os-release; printf '%s' "${VERSION_CODENAME:-}")
      case "$LM_OS_ID" in
        ubuntu) d=ubuntu ;;
        debian) d=debian ;;
        linuxmint) d=ubuntu; codename=$(. /etc/os-release; printf '%s' "${UBUNTU_CODENAME:-$codename}") ;;
        *)
          # UOS / Deepin 等 Debian 衍生版：按对应的 Debian 版本取包
          d=debian
          case "$codename" in buster|bullseye|bookworm|trixie) ;; *)
            case "$LM_OS_ID" in deepin) case "$LM_OS_VERSION" in 23*) codename=bookworm ;; *) codename=buster ;; esac ;; *) codename=buster ;; esac
            lm_warn "$LM_OS_ID 按 Debian $codename 的包安装" ;;
          esac ;;
      esac
      [ -n "$codename" ] || lm_die "识别不出发行版代号（VERSION_CODENAME）" 20
      lm_step "安装依赖"
      lm_progress 10
      lm_run apt-get update || lm_die "apt-get update 失败，检查网络或软件源"
      lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y ca-certificates curl gnupg || lm_die "安装依赖失败"
      lm_step "添加 Docker 软件源"
      lm_progress 30
      lm_run install -m 0755 -d /etc/apt/keyrings
      lm_run curl -fsSL "$base/linux/$d/gpg" -o /etc/apt/keyrings/docker.asc || lm_die "下载 GPG 密钥失败：$base/linux/$d/gpg"
      lm_run chmod a+r /etc/apt/keyrings/docker.asc
      arch=$(dpkg --print-architecture)
      line="deb [arch=$arch signed-by=/etc/apt/keyrings/docker.asc] $base/linux/$d $codename stable"
      lm_log "+ 写入 /etc/apt/sources.list.d/docker.list：$line"
      lm_is_dry || printf '%s\n' "$line" > /etc/apt/sources.list.d/docker.list
      lm_run apt-get update || lm_die "更新 Docker 软件源失败（$d $codename 在镜像站上可能没有对应目录）"
      lm_step "安装 Docker Engine"
      lm_progress 55
      # shellcheck disable=SC2086
      lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y $pkgs || lm_die "安装 Docker 失败"
      ;;
    rhel)
      pm=$LM_PKG
      case "$pm" in dnf|yum) ;; *) lm_die "找不到 dnf / yum" 20 ;; esac
      case "$LM_OS_ID" in rhel) d=rhel ;; fedora) d=fedora ;; *) d=centos ;; esac
      major=${LM_OS_VERSION%%.*}
      case "$major" in
        7|8|9|10) rel=$major ;;
        *) rel=8; lm_warn "$LM_OS_ID $LM_OS_VERSION 不是 CentOS 版本号，按 CentOS 8 的包安装" ;;
      esac
      [ "$d" = fedora ] && rel=$LM_OS_VERSION
      lm_step "添加 Docker 软件源"
      lm_progress 20
      lm_has curl || lm_run "$pm" install -y curl || lm_die "安装 curl 失败"
      lm_run curl -fsSL "$base/linux/$d/docker-ce.repo" -o /etc/yum.repos.d/docker-ce.repo || lm_die "下载 repo 文件失败：$base/linux/$d/docker-ce.repo"
      lm_log "+ 改写 repo：download.docker.com → $base，\$releasever → $rel"
      if ! lm_is_dry; then
        sed -i "s#https://download.docker.com#$base#g; s#\$releasever#$rel#g" /etc/yum.repos.d/docker-ce.repo
      fi
      lm_step "安装 Docker Engine"
      lm_progress 45
      # RHEL 8+ 预装的 podman / buildah 与 containerd.io 冲突，--allowerasing 让 dnf 自己替换
      extra=""; [ "$pm" = dnf ] && extra="--allowerasing"
      # shellcheck disable=SC2086
      lm_run "$pm" install -y $extra $pkgs || lm_die "安装 Docker 失败"
      ;;
    *) lm_die "暂不支持在 $LM_OS_FAMILY 系统上从软件源安装，请改用「发行版自带包」或「离线静态包」" 20 ;;
  esac
}

install_distro() {
  lm_step "从发行版软件源安装"
  lm_progress 20
  case "$LM_PKG" in
    apt-get)
      lm_run apt-get update || lm_die "apt-get update 失败"
      lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y docker.io || lm_die "安装 docker.io 失败"
      lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y docker-compose-v2 >/dev/null 2>&1 || true ;;
    dnf|yum)
      ok=""
      for p in docker docker-engine moby-engine; do
        if lm_run "$LM_PKG" install -y "$p"; then ok=1; break; fi
      done
      [ -n "$ok" ] || lm_die "发行版软件源里没有 docker / docker-engine / moby-engine" ;;
    zypper) lm_run zypper --non-interactive install docker || lm_die "安装失败" ;;
    apk) lm_run apk add docker docker-cli-compose || lm_die "安装失败" ;;
    pacman) lm_run pacman -S --noconfirm docker docker-compose || lm_die "安装失败" ;;
    *) lm_die "识别不出包管理器" 20 ;;
  esac
}

install_offline() {
  f=$LM_PARAM_OFFLINE_FILE
  [ -n "$f" ] || lm_die "没有填写离线包路径" 20
  [ -f "$f" ] || lm_die "找不到 $f。先在「文件」里把 docker-<版本>.tgz 上传到服务器（下载地址：https://download.docker.com/linux/static/stable/$LM_ARCH/）" 20
  [ "$LM_INIT" = systemd ] || lm_die "离线安装需要 systemd" 20
  lm_step "解压静态包"
  lm_progress 20
  tmp="$LM_JOB_DIR/static"
  lm_run mkdir -p "$tmp"
  lm_run tar -xzf "$f" -C "$tmp" || lm_die "解压失败，确认是 docker 官方静态包（.tgz）"
  if ! lm_is_dry; then
    [ -x "$tmp/docker/dockerd" ] || lm_die "包里没有 docker/dockerd，不是官方静态包"
    "$tmp/docker/docker" --version >/dev/null 2>&1 || lm_die "静态包与本机架构（$LM_ARCH）不匹配"
  fi
  lm_step "安装二进制与 systemd 服务"
  lm_progress 50
  lm_run sh -c "cp -f '$tmp'/docker/* /usr/bin/" || lm_die "复制二进制失败"
  lm_run cp -f "$LM_PLUGIN_DIR/files/docker.service" /etc/systemd/system/docker.service
  getent group docker >/dev/null 2>&1 || lm_run groupadd docker
  lm_run systemctl daemon-reload
}

case "$src" in
  repo) install_repo ;;
  distro) install_distro ;;
  offline) install_offline ;;
  *) lm_die "未知的安装来源 $src" 20 ;;
esac

root=${LM_PARAM_DATA_ROOT:-/var/lib/docker}
if [ "$root" != /var/lib/docker ]; then
  lm_step "设置数据目录 $root"
  lm_run mkdir -p "$root"
  mkdir -p /etc/docker
  lm_backup "$DAEMON_JSON" >/dev/null
  if lm_is_dry; then
    lm_log "+ daemon.json 写入 data-root=$root"
  else
    DJ_DATA_ROOT=$root dj_merge "$DAEMON_JSON.lmnew" || lm_die "写 daemon.json 失败" 20
    mv "$DAEMON_JSON.lmnew" "$DAEMON_JSON"
  fi
fi

lm_step "启动 Docker"
lm_progress 85
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl enable --now docker || lm_die "启动 Docker 失败，查看 journalctl -u docker"
else
  lm_warn "没有 systemd，请自行启动 dockerd"
fi

if [ "${LM_PARAM_ADD_USER:-false}" = true ] && [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != root ]; then
  lm_run usermod -aG docker "$SUDO_USER" && lm_log "已把 $SUDO_USER 加入 docker 组（重新登录后生效）"
fi

lm_progress 100
if lm_is_dry; then
  lm_result ok "预演完成，以上为将要执行的命令"
  exit 0
fi
if docker_ok; then
  lm_result ok "Docker $(docker_version) 安装完成并已启动"
else
  lm_result warn "Docker 已安装，但 docker info 暂时不通，稍后刷新面板查看"
fi
exit 0
