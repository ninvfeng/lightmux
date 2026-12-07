# 内存诊断：MEMORY DOCTOR + 内存构成
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
echo "### MEMORY DOCTOR"
rd_cli MEMORY DOCTOR 2>&1
echo
echo "### 内存构成"
rd_cli INFO memory | grep -E '^(used_memory_human|used_memory_rss_human|used_memory_peak_human|used_memory_dataset_perc|used_memory_overhead|maxmemory_human|maxmemory_policy|mem_fragmentation_ratio|mem_fragmentation_bytes|allocator_frag_ratio|allocator_rss_ratio|mem_allocator|active_defrag_running|lazyfree_pending_objects):'
echo
echo "activedefrag = $(rd_cfg activedefrag)"
[ "$RD_MODE" = host ] && echo "THP = $(cat /sys/kernel/mm/transparent_hugepage/enabled 2>/dev/null)（Redis 建议 never）"
