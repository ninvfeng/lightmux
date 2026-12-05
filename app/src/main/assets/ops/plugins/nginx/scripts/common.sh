# Nginx / OpenResty 插件共用函数

lm_t() {
  __sec=$1; shift
  if lm_has timeout; then timeout "$__sec" "$@"; else "$@"; fi
}

# 定位 nginx / openresty 可执行文件
nginx_bin() {
  for __b in nginx /usr/sbin/nginx /usr/local/openresty/nginx/sbin/nginx /usr/local/nginx/sbin/nginx; do
    if command -v "$__b" >/dev/null 2>&1; then
      command -v "$__b"
      return 0
    elif [ -x "$__b" ]; then
      printf '%s\n' "$__b"
      return 0
    fi
  done
  return 1
}

# 检测对应的 systemd 服务名（nginx 或 openresty）
nginx_service() {
  if [ "$LM_INIT" = systemd ]; then
    for __s in nginx openresty; do
      if systemctl list-unit-files "${__s}.service" 2>/dev/null | grep -q "^${__s}\.service"; then
        printf '%s\n' "$__s"
        return 0
      fi
    done
    # 有些自定义部署只存在运行态 unit
    for __s in nginx openresty; do
      if systemctl status "$__s" >/dev/null 2>&1; then
        printf '%s\n' "$__s"
        return 0
      fi
    done
  fi
  printf '%s\n' "nginx"
}

nginx_running() {
  __svc=$(nginx_service)
  if [ "$LM_INIT" = systemd ] && systemctl is-active --quiet "$__svc" 2>/dev/null; then
    return 0
  fi
  if lm_has pgrep && pgrep -x nginx >/dev/null 2>&1; then
    return 0
  fi
  ps -eo comm 2>/dev/null | grep -qx nginx
}

nginx_conf_path() {
  __bin=$1
  __p=$("$__bin" -V 2>&1 | sed -n 's/.*--conf-path=\([^ ]*\).*/\1/p' | head -n 1)
  if [ -n "$__p" ] && [ -e "$__p" ]; then
    printf '%s\n' "$__p"
    return 0
  fi
  for __c in /etc/nginx/nginx.conf /usr/local/openresty/nginx/conf/nginx.conf /usr/local/nginx/conf/nginx.conf; do
    if [ -e "$__c" ]; then printf '%s\n' "$__c"; return 0; fi
  done
  printf '%s\n' "${__p:-未知}"
}

nginx_error_log() {
  __bin=$1
  for __l in /var/log/nginx/error.log /usr/local/openresty/nginx/logs/error.log /var/log/openresty/error.log /usr/local/nginx/logs/error.log; do
    if [ -r "$__l" ]; then printf '%s\n' "$__l"; return 0; fi
  done
  __p=$("$__bin" -V 2>&1 | sed -n 's/.*--error-log-path=\([^ ]*\).*/\1/p' | head -n 1)
  if [ -n "$__p" ] && [ -r "$__p" ]; then printf '%s\n' "$__p"; return 0; fi
  printf '%s\n' ""
}

nginx_access_log() {
  __bin=$1
  for __l in /var/log/nginx/access.log /usr/local/openresty/nginx/logs/access.log /var/log/openresty/access.log /usr/local/nginx/logs/access.log; do
    if [ -r "$__l" ]; then printf '%s\n' "$__l"; return 0; fi
  done
  __p=$("$__bin" -V 2>&1 | sed -n 's/.*--http-log-path=\([^ ]*\).*/\1/p' | head -n 1)
  if [ -n "$__p" ] && [ -r "$__p" ]; then printf '%s\n' "$__p"; return 0; fi
  printf '%s\n' ""
}
