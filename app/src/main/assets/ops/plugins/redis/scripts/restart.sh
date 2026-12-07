# 安全重启：确认持久化正常 → 重启前先做一次快照 → 重启 → 等待 PING 通。
# 快照失败时绝不重启：重启会丢掉上次快照之后的全部数据。
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || lm_die "未检测到 Redis" 20
rd_init
lm_log "部署形态：$(rd_mode_label) · $RD_HOSTN:$RD_PORTN"

if rd_ping; then
  save_cfg=$(rd_cfg save); aof=$(rd_cli INFO persistence | awk -F: '$1=="aof_enabled"{print $2}')
  if [ -n "$save_cfg" ] && [ "$aof" != 1 ]; then
    lm_step "重启前做一次 RDB 快照"
    if lm_is_dry; then lm_log "+ BGSAVE（预演跳过）"
    else
      before=$(rd_cli LASTSAVE)
      rd_cli BGSAVE >/dev/null
      n=0
      while [ "$n" -lt 600 ]; do
        sleep 2; n=$((n + 2))
        [ "$(rd_cli LASTSAVE)" != "$before" ] && break
        st=$(rd_cli INFO persistence | awk -F: '$1=="rdb_last_bgsave_status"{print $2}')
        prog=$(rd_cli INFO persistence | awk -F: '$1=="rdb_bgsave_in_progress"{print $2}')
        [ "$prog" = 0 ] && [ "$st" = err ] && break
      done
      st=$(rd_cli INFO persistence | awk -F: '$1=="rdb_last_bgsave_status"{print $2}')
      [ "$st" = ok ] || lm_die "快照失败（rdb_last_bgsave_status=$st），为避免丢数据未执行重启，请先处理磁盘 / 权限问题" 20
      lm_log "快照完成"
    fi
  elif [ "$aof" = 1 ]; then
    lm_log "已开启 AOF，重启后从 AOF 恢复"
  else
    lm_warn "未开启持久化：重启后全部数据会清空（纯缓存可忽略）"
  fi
else
  lm_warn "当前 PING 不通，跳过重启前快照"
fi
lm_progress 50

if [ "$RD_MODE" = docker ]; then
  lm_step "重启容器 $RD_CTR"
  lm_run docker restart -t 60 "$RD_CTR" || lm_die "容器重启失败"
else
  [ -n "$RD_SVC" ] || lm_die "没有找到 systemd 服务，请手动重启" 20
  lm_step "重启 $RD_SVC"
  lm_run systemctl restart "$RD_SVC" || lm_die "重启失败，请查看日志：journalctl -u $RD_SVC -n 50"
fi
lm_progress 80
lm_is_dry && { lm_result ok "预演结束，未做任何改动"; exit 0; }
lm_step "等待 Redis 就绪（最多 120 秒）"
rd_wait_ready 120 || lm_die "重启后 120 秒内 PING 不通，请查看日志"
lm_progress 100
lm_result ok "Redis 已安全重启"
