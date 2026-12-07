# 只读安全巡检：认证、网络暴露、危险命令、运行用户、版本。不做任何修改。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
rd_ping || { lm_check unknown sec_login "无法连接 Redis，跳过安全巡检" "$(rd_err)" set_credentials "配置连接"; exit 0; }
ver=$(rd_cli INFO server | awk -F: '$1=="redis_version"{print $2}')
echo "版本：$ver · 部署形态：$(rd_mode_label) · $RD_HOSTN:$RD_PORTN"

pw=$(rd_cfg requirepass)
bind=$(rd_cfg bind); pm=$(rd_cfg protected-mode)
exposed=0
if [ "$RD_MODE" = docker ]; then
  pub=$(lm_t 8 docker port "$RD_CTR" 2>/dev/null | grep -E "^${RD_PORTN}/tcp" | grep -vE '127\.0\.0\.1|\[::1\]' | head -n 1)
  [ -n "$pub" ] && exposed=1
  if [ "$exposed" = 1 ]; then lm_check warn sec_expose "Redis 端口对外映射：$pub" "确认防火墙 / 安全组只放行业务服务器；仅本机访问时映射到 127.0.0.1"
  else lm_check ok sec_expose "Redis 端口未对外映射"; fi
else
  case " $bind " in
    *" 0.0.0.0 "*|*" * "*|"  "|*" ::* "*|*" -::* "*) exposed=1; lm_check warn sec_expose "监听所有网卡（bind=${bind:-未设置}）" "确认防火墙只放行业务服务器" ;;
    *) lm_check ok sec_expose "监听地址：$bind" ;;
  esac
fi

if [ -z "$pw" ]; then
  acl_default=$(rd_cli ACL GETUSER default 2>/dev/null | grep -A1 '^flags$' | tail -n 1)
  case "$acl_default" in *nopass*|"")
    if [ "$exposed" = 1 ]; then lm_check fail sec_auth "未设置密码且对外暴露" "这是 Redis 被入侵（写 crontab / SSH 公钥挖矿）的头号原因。立即设置 requirepass 并限制访问来源"
    elif [ "$pm" = no ]; then lm_check fail sec_auth "未设置密码且关闭了 protected-mode" "任何能连到端口的人都可读写数据，请设置 requirepass"
    else lm_check warn sec_auth "未设置密码" "仅本机可访问时风险较低，仍建议设置 requirepass"; fi ;;
  *) lm_check ok sec_auth "default 用户已通过 ACL 限制" ;;
  esac
else
  len=$(printf '%s' "$pw" | wc -c)
  if [ "$len" -lt 12 ]; then lm_check warn sec_auth "密码过短（${len} 位）" "Redis 每秒可尝试数万次密码，建议 32 位以上随机密码"
  else lm_check ok sec_auth "已设置密码"; fi
fi

# 危险命令：CONFIG 能被用来写任意文件，FLUSHALL / FLUSHDB 一条清空数据
danger=""
for c in FLUSHALL FLUSHDB CONFIG KEYS DEBUG; do
  out=$(rd_cli COMMAND INFO "$c" 2>/dev/null | head -n 1)
  [ -n "$out" ] && danger="$danger $c"
done
if [ -n "$danger" ]; then
  lm_check info sec_cmds "高危命令可用：$danger" "生产环境建议用 ACL（-@dangerous）或 rename-command 限制业务账号使用"
fi

if [ "$RD_MODE" = host ] && [ -n "$RD_PID" ]; then
  u=$(ps -o user= -p "$RD_PID" 2>/dev/null | tr -d ' ')
  [ "$u" = root ] && lm_check warn sec_root "redis-server 以 root 运行" "被入侵后攻击者直接拿到 root，建议以 redis 用户运行"
fi

case "$ver" in
  [0-5].*) lm_check warn sec_eol "Redis $ver 已停止维护" "建议升级到 7.2+（或 Valkey 8）" ;;
  6.*) lm_check warn sec_eol "Redis $ver 已停止维护" "6.2 已于 2025 年停止维护，建议升级到 7.2+" ;;
  *) lm_check ok sec_eol "Redis 版本在维护期内" ;;
esac
exit 0
