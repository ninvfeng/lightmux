# 配置检查（只读）：配置文件语法校验 + 关键参数 + 常见不合理配置提示
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap my_cleanup EXIT
my_detect || { echo "未检测到 MySQL / MariaDB"; exit 20; }

echo "### 配置文件语法校验（mysqld --help --verbose）"
if out=$(my_validate_config); then
  lm_check ok cfg_syntax "配置文件语法正确"
else
  rc=$?
  if [ "$rc" -eq 1 ]; then lm_check fail cfg_syntax "配置文件有错误" "$out"; else lm_check unknown cfg_syntax "找不到 mysqld，无法校验配置文件"; fi
fi
sb=$(my_server_bin_in_env)
[ -n "$sb" ] && my_exec "$sb" --help --verbose 2>/dev/null | grep -A1 '^Default options are read' | tail -n 1 | sed 's/^/读取顺序：/'

V="$MY_TMP/.lm_my_v.$$"
my_sql "SHOW GLOBAL VARIABLES" 15 > "$V" || { echo "无法登录：$(my_err)"; rm -f "$V"; exit 1; }
v() { awk -F'\t' -v k="$1" '$1==k{print $2; exit}' "$V"; }
echo
echo "### 关键参数"
for k in version port bind_address max_connections innodb_buffer_pool_size innodb_log_file_size innodb_redo_log_capacity \
  innodb_flush_log_at_trx_commit sync_binlog log_bin binlog_expire_logs_seconds expire_logs_days max_allowed_packet \
  wait_timeout character_set_server collation_server lower_case_table_names sql_mode time_zone slow_query_log long_query_time \
  table_open_cache tmp_table_size read_only; do
  val=$(v "$k"); [ -n "$val" ] && printf '%-32s %s\n' "$k" "$val"
done

# 物理内存（服务所在环境），用于评估缓冲池
mem_kb=$(my_exec cat /proc/meminfo 2>/dev/null | awk '/^MemTotal:/{print $2}')
bps=$(v innodb_buffer_pool_size)
if [ -n "$mem_kb" ] && [ -n "$bps" ]; then
  pct=$(awk -v b="$bps" -v m="$mem_kb" 'BEGIN{printf "%d", b/1024*100/m}')
  if [ "$pct" -lt 10 ] && [ "$mem_kb" -gt 4000000 ]; then
    lm_check info cfg_bp "缓冲池只占物理内存 ${pct}%（$(my_human "$bps")）" "专用数据库服务器建议 50%~70%；与其他服务混部时按实际内存余量调整 innodb_buffer_pool_size"
  elif [ "$pct" -gt 85 ]; then
    lm_check warn cfg_bp "缓冲池占物理内存 ${pct}%，过大" "可能挤占系统内存导致 OOM，建议不超过 75%"
  else
    lm_check ok cfg_bp "缓冲池大小合理（物理内存 ${pct}%）"
  fi
fi
[ "$(v innodb_flush_log_at_trx_commit)" != 1 ] && lm_check info cfg_flush "innodb_flush_log_at_trx_commit=$(v innodb_flush_log_at_trx_commit)" "非 1 时宕机可能丢最近 1 秒事务；金融 / 订单类业务建议为 1"
mp=$(v max_allowed_packet)
[ -n "$mp" ] && [ "$mp" -lt 16777216 ] 2>/dev/null && lm_check info cfg_packet "max_allowed_packet 只有 $(my_human "$mp")" "导入大字段 / 大批量 SQL 会报 Packet too large，建议 ≥ 64M"
mc=$(v max_connections)
[ -n "$mc" ] && [ "$mc" -le 151 ] 2>/dev/null && lm_check info cfg_maxconn "max_connections=$mc（默认值）" "连接池多的业务建议按应用实例数 × 连接池大小评估，一般 500~2000"
cs=$(v character_set_server)
case "$cs" in utf8mb4) ;; *) [ -n "$cs" ] && lm_check info cfg_charset "character_set_server=$cs" "建议 utf8mb4，否则 emoji 等 4 字节字符会写入失败" ;; esac
rm -f "$V"
exit 0
