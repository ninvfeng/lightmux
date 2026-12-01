# 卸载 Docker。默认保留 /var/lib/docker（镜像、容器、数据卷）；勾选「同时删除数据」才删。
. "$LM_PLUGIN_DIR/scripts/common.sh"
lm_has docker || { lm_result ok "没有安装 Docker"; exit 10; }
root=$(lm_t 10 docker info --format '{{.DockerRootDir}}' 2>/dev/null)
root=${root:-/var/lib/docker}
lm_is_dry && lm_log "【预演模式】只列出将要执行的命令"
lm_log "运行中的容器（卸载后全部停止）："
docker ps --format '  {{.Names}}（{{.Image}}）' 2>/dev/null

lm_step "停止 Docker"
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl disable --now docker.socket docker containerd 2>/dev/null || true
fi

lm_step "卸载软件包"
if grep -q 'lightmux-ops' /etc/systemd/system/docker.service 2>/dev/null; then
  for b in docker dockerd docker-init docker-proxy containerd containerd-shim-runc-v2 ctr runc; do
    lm_run rm -f "/usr/bin/$b"
  done
  lm_run rm -f /etc/systemd/system/docker.service
  lm_run systemctl daemon-reload
else
  case "$LM_PKG" in
    apt-get) lm_run env DEBIAN_FRONTEND=noninteractive apt-get purge -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin docker-ce-rootless-extras docker.io docker-compose-v2 ;;
    dnf|yum) lm_run "$LM_PKG" remove -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin docker-ce-rootless-extras docker docker-engine moby-engine ;;
    zypper) lm_run zypper --non-interactive remove docker ;;
    apk) lm_run apk del docker docker-cli-compose ;;
    pacman) lm_run pacman -R --noconfirm docker docker-compose ;;
    *) lm_die "识别不出包管理器" 20 ;;
  esac
fi

if [ "${LM_PARAM_PURGE:-false}" = true ]; then
  lm_step "删除数据目录"
  lm_run rm -rf "$root" /var/lib/containerd
else
  lm_log "保留数据目录 $root（重新安装后镜像与数据卷仍在）"
fi
lm_is_dry && { lm_result ok "预演完成"; exit 0; }
lm_has docker && lm_die "卸载后 docker 命令仍然存在，可能是用其他方式安装的"
lm_result ok "Docker 已卸载"
