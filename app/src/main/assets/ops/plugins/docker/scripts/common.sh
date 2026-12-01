# Docker 插件内部共用的函数。各动作脚本第一行 source 它。

# 有 timeout 就套上：dockerd 卡死时 docker 命令会一直吊在 socket 上
lm_t() { __s=$1; shift; if lm_has timeout; then timeout "$__s" "$@"; else "$@"; fi; }

docker_ok() { lm_has docker && lm_t 10 docker info >/dev/null 2>&1; }

docker_version() {
  lm_t 10 docker version --format '{{.Server.Version}}' 2>/dev/null \
    || docker --version 2>/dev/null | sed -n 's/.*version \([^ ,]*\).*/\1/p'
}

DAEMON_JSON=/etc/docker/daemon.json

# 找一个能用的 python：RHEL 8 系默认只有 /usr/libexec/platform-python
dj_python() {
  for __p in python3 /usr/libexec/platform-python python; do
    if command -v "$__p" >/dev/null 2>&1; then command -v "$__p"; return 0; fi
  done
  return 1
}

# 合并 daemon.json，结果写到 $1（不动原文件）。由环境变量决定改哪些键：
#   DJ_SET_MIRRORS=1  DJ_MIRRORS=多行   → registry-mirrors（为空则删除该键）
#   DJ_SET_INSECURE=1 DJ_INSECURE=多行  → insecure-registries
#   DJ_DATA_ROOT=/data/docker           → data-root
# 原文件里的其他配置一律保留。没有 python 时只在原文件不存在或为空对象时才能安全写入。
dj_merge() {
  __out=$1
  if __py=$(dj_python); then
    "$__py" - "$DAEMON_JSON" "$__out" <<'PYEOF'
import json, os, sys
src, out = sys.argv[1], sys.argv[2]
data = {}
if os.path.exists(src):
    raw = open(src).read().strip()
    if raw:
        data = json.loads(raw)
def lines(name):
    return [x.strip() for x in os.environ.get(name, "").splitlines() if x.strip()]
for flag, env, key in (("DJ_SET_MIRRORS", "DJ_MIRRORS", "registry-mirrors"),
                       ("DJ_SET_INSECURE", "DJ_INSECURE", "insecure-registries")):
    if os.environ.get(flag) == "1":
        v = lines(env)
        if v:
            data[key] = v
        else:
            data.pop(key, None)
if os.environ.get("DJ_DATA_ROOT"):
    data["data-root"] = os.environ["DJ_DATA_ROOT"]
with open(out, "w") as f:
    json.dump(data, f, indent=2, ensure_ascii=False)
    f.write("\n")
PYEOF
    return $?
  fi
  if [ -s "$DAEMON_JSON" ] && [ "$(tr -d ' \t\r\n' < "$DAEMON_JSON")" != "{}" ]; then
    lm_warn "服务器没有 python，且 $DAEMON_JSON 已有其他配置，无法安全合并"
    return 20
  fi
  {
    printf '{\n'
    __sep=""
    if [ "${DJ_SET_MIRRORS:-}" = 1 ] && [ -n "$(printf '%s' "${DJ_MIRRORS:-}" | tr -d ' \n')" ]; then
      printf '  "registry-mirrors": [%s]' "$(printf '%s\n' "$DJ_MIRRORS" | awk 'NF{gsub(/^[ \t]+|[ \t]+$/,""); printf "%s\"%s\"", (n++?", ":""), $0}')"
      __sep=",\n"
    fi
    if [ "${DJ_SET_INSECURE:-}" = 1 ] && [ -n "$(printf '%s' "${DJ_INSECURE:-}" | tr -d ' \n')" ]; then
      printf "$__sep"
      printf '  "insecure-registries": [%s]' "$(printf '%s\n' "$DJ_INSECURE" | awk 'NF{gsub(/^[ \t]+|[ \t]+$/,""); printf "%s\"%s\"", (n++?", ":""), $0}')"
      __sep=",\n"
    fi
    if [ -n "${DJ_DATA_ROOT:-}" ]; then
      printf "$__sep"
      printf '  "data-root": "%s"' "$DJ_DATA_ROOT"
    fi
    printf '\n}\n'
  } > "$__out"
}

# 让 daemon.json 的改动生效。镜像源与非 HTTPS 仓库支持热加载（SIGHUP），不重启容器。
docker_reload() {
  if [ "$LM_INIT" = systemd ]; then
    systemctl reload docker 2>/dev/null || systemctl restart docker
  else
    pkill -HUP dockerd 2>/dev/null
  fi
}
