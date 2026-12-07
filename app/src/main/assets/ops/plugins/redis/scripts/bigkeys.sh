# 大 Key 扫描：redis-cli --bigkeys 用 SCAN 遍历（不阻塞），每 100 次 SCAN 休眠 10ms 降低影响
. "$LM_PLUGIN_DIR/scripts/common.sh"
trap rd_cleanup EXIT
rd_detect || { echo "未检测到 Redis"; exit 20; }
rd_init
keys=$(rd_cli DBSIZE)
echo "### 大 Key 扫描（当前库 Key 数 ${keys:-?}，Key 很多时需要一些时间）"
RD_TIMEOUT=170 rd_cli --bigkeys -i 0.01 2>&1 | grep -vE '^\[[0-9.]+%\]|^$|^# |Scanning the entire|use -i 0.1' | tail -n 40
