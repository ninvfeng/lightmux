# 配置检查（只读）：关键参数 + 常见不合理配置
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
rd_ping || { lm_check unknown cfg_login "无法连接 Redis" "$(rd_err)" set_credentials "配置连接"; exit 0; }
cf=""
[ "$RD_MODE" = host ] && cf=$(rd_host_cfg)
cfr=$(rd_cli INFO server | awk -F: '$1=="config_file"{print $2}')
echo "配置文件：${cfr:-未使用配置文件（全部为默认值 / 启动参数）}"
echo
echo "### 关键参数"
for k in bind port protected-mode maxmemory maxmemory-policy maxclients timeout tcp-keepalive save appendonly appendfsync \
  dir dbfilename stop-writes-on-bgsave-error io-threads lazyfree-lazy-eviction activedefrag slowlog-log-slower-than slowlog-max-len \
  repl-backlog-size client-output-buffer-limit; do
  val=$(rd_cfg "$k")
  printf '%-30s %s\n' "$k" "${val:-（不可读）}"
done
pw=$(rd_cfg requirepass)
[ -n "$pw" ] && echo "requirepass                    ******（已设置）" || echo "requirepass                    （未设置）"

[ -z "$(rd_cfg maxmemory)" ] && lm_check unknown cfg_config "CONFIG 命令不可读" "可能已被 rename-command 禁用，参数检查跳过"
[ "$(rd_cfg maxmemory)" = 0 ] && lm_check info cfg_maxmem "未设置 maxmemory" "建议设为物理内存的 50%~70%" set_maxmemory "设置内存上限"
to=$(rd_cfg timeout)
[ "$to" = 0 ] && lm_check info cfg_timeout "timeout=0（空闲连接永不断开）" "应用端连接泄漏时连接数会持续增长，可设为 300"
ka=$(rd_cfg tcp-keepalive)
[ "${ka:-300}" = 0 ] && lm_check info cfg_keepalive "tcp-keepalive=0" "无法及时发现断开的连接，建议 300"
[ "$(rd_cfg appendonly)" = yes ] && [ "$(rd_cfg appendfsync)" = always ] && lm_check info cfg_fsync "appendfsync=always" "每次写都刷盘，性能损失大；一般用 everysec"
if [ -n "$cfr" ] && [ "$RD_MODE" = host ] && [ ! -w "$cfr" ]; then
  lm_check info cfg_rewrite "配置文件不可写" "CONFIG REWRITE 会失败，运行时修改无法持久化"
fi
lm_check ok cfg_read "配置读取完成"
exit 0
