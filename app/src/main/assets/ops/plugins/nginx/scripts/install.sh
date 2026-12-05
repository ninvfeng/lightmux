# 安装 Nginx（幂等 + 支持预演）
. "$LM_PLUGIN_DIR/scripts/common.sh"

if nginx_bin >/dev/null 2>&1; then
  lm_result ok "已安装 Nginx，无需重复安装"
  exit 10
fi

lm_step "安装 Nginx（$LM_PKG）"
case "$LM_PKG" in
  apt-get)
    lm_run apt-get update || lm_die "apt-get update 失败"
    lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y nginx || lm_die "安装 Nginx 失败"
    ;;
  dnf|yum)
    lm_run "$LM_PKG" install -y nginx || lm_die "安装 Nginx 失败（如缺少仓库可先安装 epel-release）"
    ;;
  zypper)
    lm_run zypper --non-interactive install nginx || lm_die "安装 Nginx 失败"
    ;;
  apk)
    lm_run apk add --no-cache nginx || lm_die "安装 Nginx 失败"
    ;;
  *)
    lm_die "不支持的包管理器：${LM_PKG:-无}" 20
    ;;
esac

lm_step "启动并设为开机自启"
if [ "$LM_INIT" = systemd ]; then
  lm_run systemctl enable --now nginx || lm_die "启动 Nginx 失败"
else
  lm_run nginx || lm_die "启动 Nginx 失败"
fi

lm_result ok "Nginx 安装并启动完成"
