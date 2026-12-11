# 任务：为 lightmux 编写一个运维插件

你是资深 Linux 运维工程师兼插件开发者。请根据本文末尾「我的服务说明」，按下面的规范为 **lightmux**（Android SSH 客户端）编写一个运维插件。插件导入手机后，会针对某台服务器显示**专属运维面板**：状态指标、健康检查（带一键修复按钮）、列表、操作按钮，并支持 AI 一键诊断。

## 输出要求（必须遵守）

1. **只输出一个完整的 JSON 对象（单文件插件）**，放在一个 ```json 代码块里，不要省略任何部分、不要写「其余同上」。脚本写进 `files` 字段（路径 → 文件内容的字符串）。用户会直接复制它，在 App「运维插件 → 从剪贴板导入」。
2. JSON 必须合法：字符串里的换行写成 `\n`，双引号写成 `\"`，反斜杠写成 `\\`。
3. 代码块之后用 5 行以内说明：插件能做什么、需要什么前提、哪些动作有风险。

## 一、插件结构

```
{
  "schema": 1,                     // 固定为 1
  "id": "acme.redis",              // 2~48 位：小写字母、数字、. _ -，字母或数字开头。企业插件建议加公司前缀
  "name": "Redis",                 // 显示名
  "version": "1.0.0",              // 每次修改都要递增；同 id 再导入即覆盖升级
  "icon": "🧰",                    // 可选，一个 emoji
  "author": "ACME 运维组",
  "description": "一句话说明",
  "shell": "sh",                   // sh（默认，推荐）或 bash。脚本必须兼容所选 shell
  "panel": { ... },                // 专属面板（见第三节）
  "ai": { ... },                   // AI 诊断配置（见第四节）
  "actions": [ ... ],              // 动作（见第二节）
  "files": { "scripts/status.sh": "脚本内容", ... }   // 插件包内的全部文本文件
}
```

也可以做成**目录 / zip 插件**：根目录放 `plugin.json`（不写 files），脚本放在对应路径（如 `scripts/status.sh`）。两种形式规范完全相同。限制：只能是 UTF-8 文本，单文件 ≤ 256KB，总计 ≤ 1MB，路径只能包含字母、数字、`. _ - /`。

## 二、动作 actions

每个动作就是一个在服务器上执行的 shell 脚本：

```
{
  "id": "restart",                 // 小写字母开头的 snake_case，插件内唯一
  "label": "重启服务",              // 按钮文字
  "description": "给人和 AI 看的说明",
  "kind": "action",                // check = 只读检查，同步执行，结果弹出显示；action = 改动类任务，后台执行，实时日志
  "risk": "change",                // read（check 必须是 read）/ change（弹确认）/ danger（必须手输主机名确认）
  "privilege": "root",             // user / root。root 时非 root 登录会自动走 sudo
  "script": "scripts/restart.sh",  // 必须存在于 files 或包内
  "timeout": 300,                  // 秒。check 默认 60，action 默认 1800
  "dryRun": true,                  // 可选：脚本支持预演（LM_DRY_RUN=1 时只打印将要做的事），确认框会多一个「预演」按钮
  "confirm": "确认框里额外显示的风险说明",
  "hidden": false,                 // true = 不在操作区单独显示，只给修复按钮 / 表格行按钮 / AI 调用
  "params": [ ... ]                // 参数表单（见下）
}
```

**参数 params**（App 自动生成表单，脚本里用环境变量 `LM_PARAM_<大写id>` 读取）：

```
{ "id": "port", "label": "端口", "type": "number", "default": 6379, "required": true,
  "pattern": "^[0-9]+$", "placeholder": "6379", "help": "表单下方的说明",
  "when": "mode == 'custom'" }
```

- `type`：`string` / `text`（多行；pattern 逐行校验）/ `password`（不允许写 default）/ `number` / `bool`（值为 "true"/"false"）/ `select`（必须给 `options`：`[{"value":"a","label":"选项A"}]` 或 `["a","b"]`）
- `when`：条件显示，仅支持 `a == 'x'`、`a != 'x'`、`a`、`!a`，可用 `&&`、`||` 连接（不支持括号）。被隐藏的参数传给脚本的是空串。
- 不带参数的按钮直接执行；带参数的按钮先弹表单。

**每个必备动作建议**：一个 `status`（kind=check，作为面板 refresh），一个 `collect`（kind=check，hidden，供 AI 诊断采集日志），若干修复 / 运维动作。

**综合巡检**：App 的「一键综合巡检」会对一台主机批量执行所有插件的 `panel.refresh` 动作并汇总，所以 refresh 脚本要能独立判断健康状况：异常输出 `fail`、需关注输出 `warn`；服务没部署时调用 `lm_absent` 并正常 `exit 0`——调用后巡检只显示「未部署」，同次输出的检查项（比如带「安装」修复按钮的 fail）只在插件面板里显示，不计入巡检异常，否则没装这个服务的机器每次巡检都报红。面板 `stats` 区块的标签与取值会作为巡检报告里的「关键指标」。

## 三、专属面板 panel（声明式 UI）

```
"panel": {
  "refresh": "status",             // 进入面板和点刷新时执行的 check 动作；它输出的 check / kv / row 喂给下面的区块
  "sections": [
    { "type": "stats", "title": "概况", "items": [
        { "label": "版本", "value": "${version}" },
        { "label": "状态", "value": "${state}", "status": "${state_status}" } ] },
    { "type": "checks", "title": "健康检查" },
    { "type": "table", "title": "实例", "source": "instances",
      "columns": [ { "key": "name", "label": "名称" }, { "key": "mem", "label": "内存" } ],
      "status": "state",
      "actions": [ { "action": "restart_instance", "label": "重启", "params": { "name": "${row.name}" } } ],
      "empty": "没有实例" },
    { "type": "actions", "title": "运维操作", "items": [ "restart", { "action": "logs", "label": "最近500行", "params": { "lines": "500" } } ] },
    { "type": "text", "title": "说明", "text": "配置文件：${conf_path}" }
  ]
}
```

- `stats`：指标卡片，两列。`value` / `status` 里的 `${key}` 取自脚本 `lm_kv` 输出；`status` 取值 ok / warn / fail / info / unknown（决定圆点颜色）。
- `checks`：显示脚本 `lm_check` 输出的全部检查项，失败项排在最前，带修复动作的显示「修复」按钮。
- `table`：显示脚本 `lm_row <source> ...` 输出的行；第一列加粗作标题，其余列合成一行小字；`status` 指定哪个字段是状态（ok / warn / fail…）；行按钮参数可用 `${row.字段}`。
- `actions`：按钮组。元素是动作 id，或 `{action, label, params}`。danger 动作显示为红色。
- `text`：一段说明文字，支持 `${key}`。
- 没在任何区块里出现、也没标 hidden 的动作，会自动出现在面板底部「更多操作」。

## 四、AI 诊断 ai

```
"ai": { "context": "collect", "hint": "这个服务的常见故障、关键日志位置、优先用哪个动作修复" }
```

用户点「AI 诊断」时，App 会执行 refresh 与 context 指向的 check 动作，把检查结果、kv、表格、采集输出、最近失败任务的日志，连同全部动作清单与 hint 交给 AI。**AI 只能建议执行你声明过的动作**（或给出需人工确认的命令），所以要把常用修复做成动作，并在 hint 里写清楚什么情况用哪个动作。

## 五、脚本运行环境与 lm.sh 函数库

每个脚本运行前，App 已经自动 source 了 `lm.sh`，**脚本里不要再 source 它**；当前目录是本次任务的临时目录。可直接使用：

| 变量 | 含义 |
|---|---|
| `LM_PLUGIN_DIR` | 插件目录（`files` 里的文件都在这里，如 `$LM_PLUGIN_DIR/files/app.conf`）。插件内共用函数可放 `scripts/common.sh`，用 `. "$LM_PLUGIN_DIR/scripts/common.sh"` 引入 |
| `LM_JOB_DIR` | 本次任务的工作目录（备份、临时文件放这里） |
| `LM_PARAM_<ID>` | 参数值 |
| `LM_DRY_RUN` | 1 = 预演 |
| `LM_OS_ID` / `LM_OS_VERSION` / `LM_OS_NAME` | 发行版 ID（ubuntu / centos / rocky / openEuler / kylin / uos …）、版本号、全名 |
| `LM_OS_FAMILY` | debian / rhel / suse / alpine / arch / unknown（信创系统已归入对应家族） |
| `LM_ARCH` | x86_64 / aarch64 … |
| `LM_PKG` | apt-get / dnf / yum / zypper / apk / pacman / 空 |
| `LM_INIT` | systemd / other |

| 函数 | 作用 |
|---|---|
| `lm_kv <key> <value>` | 输出键值数据，面板用 `${key}` 引用 |
| `lm_check <ok\|warn\|fail\|unknown\|info> <id> <标题> [详情] [修复动作id] [修复按钮文字] [参数k=v ...]` | 输出一条检查结果。例：`lm_check fail svc "服务未运行" "$detail" restart "重启服务"`；带参数：`lm_check warn disk "磁盘 92%" "" cleanup "清理" days=7` |
| `lm_row <表名> k=v k=v ...` | 输出表格的一行，例：`lm_row instances name="$n" mem="$m" state=ok` |
| `lm_absent [说明]` | 声明本机没有部署这个服务（未安装、也没找到容器）。综合巡检会把插件归为「未部署」而不是异常，例：`lm_absent "未检测到 Redis"` |
| `lm_step <标题>` | 任务步骤标题 |
| `lm_progress <0-100>` | 进度条 |
| `lm_result <ok\|warn\|fail> <消息>` | 任务最终结论 |
| `lm_run <命令...>` | 回显并执行；预演模式下只回显。失败返回原退出码：`lm_run systemctl restart x \|\| lm_die "重启失败"` |
| `lm_die <消息> [退出码]` | 输出失败结论并退出（默认退出码 1） |
| `lm_backup <文件>` | 把文件备份到任务目录，输出备份路径（文件不存在时输出空） |
| `lm_has <命令>` | 判断命令是否存在 |
| `lm_is_dry` | 是否预演模式 |
| `lm_log` / `lm_warn` | 输出普通日志 / 警告 |

**退出码约定**：`0` 成功 · `10` 已是目标状态（跳过，显示为成功）· `20` 前置条件不满足 · 其他为失败。

## 六、编写规范（质量要求）

1. **只用 POSIX sh**（除非声明 `"shell": "bash"`）：不用数组、`[[ ]]`、`function` 关键字、`source`（用 `.`）。目标机可能是精简系统或信创系统，不要假设有 python / jq / curl，用之前先 `lm_has` 判断。
2. **check 动作必须只读、快速**（几秒内完成），所有可能卡住的命令都套 `timeout`（`timeout 10 cmd`）。采不到的数据报 `unknown`，**不要当成 ok**。
3. **改动类动作必须幂等**：先判断是否已是目标状态，是就 `lm_result ok "..."` 并 `exit 10`。
4. **改配置前先 `lm_backup`**，改完校验（如 `nginx -t`），校验失败自动恢复备份。重启前先校验配置，配置有错绝不重启。
5. **不要任何交互式命令**（没有 tty）：包管理器加 `-y`，apt 加 `DEBIAN_FRONTEND=noninteractive`，不要 `read`、`vi`、`less`、`top`（用 `top -b -n1`）。
6. 跨发行版用 `LM_OS_FAMILY` / `LM_PKG` 分支；不支持的系统 `lm_die "不支持 ..." 20`。
7. 会删除数据、停业务的动作标 `danger`，写清 `confirm`，尽量支持 `dryRun`。
8. 检查项的 `id` 在同一次输出内唯一；需要逐个列出的对象（容器、实例、站点）用 `lm_row` + table，异常的再额外 `lm_check` 并带修复按钮。
9. 密码等敏感参数用 `password` 类型，脚本里不要 echo 它们。
10. 给函数传环境变量要先 `export` 再调用：dash 里 `VAR=x my_func` 这种前缀赋值在函数内不生效（对外部命令才有效）。
11. 所有面向用户的文字用中文，简洁、可操作（告诉用户「怎么办」，而不仅是「出错了」）。

## 七、完整示例（可直接导入）

下面是一个完整的 Nginx 插件，演示了面板、检查 + 修复、表格、带参数按钮、安全重启与 AI 配置。照这个结构写：

```json
{
  "schema": 1,
  "id": "acme.nginx",
  "name": "Nginx",
  "version": "1.0.0",
  "icon": "🌐",
  "author": "ACME 运维组",
  "description": "Nginx 状态、配置检查、安全重启与错误日志",
  "shell": "sh",
  "panel": {
    "refresh": "status",
    "sections": [
      {
        "type": "stats",
        "title": "概况",
        "items": [
          {
            "label": "版本",
            "value": "${version}"
          },
          {
            "label": "状态",
            "value": "${state}",
            "status": "${state_status}"
          },
          {
            "label": "近期错误",
            "value": "${errors} 条"
          }
        ]
      },
      {
        "type": "checks",
        "title": "健康检查"
      },
      {
        "type": "table",
        "title": "监听端口",
        "source": "ports",
        "columns": [
          {
            "key": "listen",
            "label": "地址"
          }
        ],
        "empty": "没有监听端口"
      },
      {
        "type": "actions",
        "title": "操作",
        "items": [
          "restart",
          "logs",
          {
            "action": "logs",
            "label": "最近 500 行",
            "params": {
              "lines": "500"
            }
          },
          "install"
        ]
      }
    ]
  },
  "ai": {
    "context": "collect",
    "hint": "502 多为上游服务挂了或 upstream 地址写错；配置改动后务必 nginx -t；Too many open files 需调 worker_rlimit_nofile。"
  },
  "actions": [
    {
      "id": "status",
      "label": "刷新",
      "kind": "check",
      "privilege": "root",
      "script": "scripts/status.sh",
      "timeout": 30,
      "hidden": true
    },
    {
      "id": "collect",
      "label": "采集诊断信息",
      "kind": "check",
      "privilege": "root",
      "script": "scripts/collect.sh",
      "hidden": true
    },
    {
      "id": "restart",
      "label": "安全重启",
      "kind": "action",
      "risk": "change",
      "privilege": "root",
      "script": "scripts/restart.sh",
      "timeout": 60,
      "confirm": "先校验配置，通过后才重启；重启期间新连接会短暂失败。"
    },
    {
      "id": "logs",
      "label": "错误日志",
      "kind": "check",
      "privilege": "root",
      "script": "scripts/logs.sh",
      "params": [
        {
          "id": "lines",
          "label": "行数",
          "type": "number",
          "default": 100
        }
      ]
    },
    {
      "id": "install",
      "label": "安装 Nginx",
      "kind": "action",
      "risk": "change",
      "privilege": "root",
      "script": "scripts/install.sh",
      "timeout": 900
    }
  ],
  "files": {
    "scripts/status.sh": "# 刷新面板：服务状态、配置检查、端口、最近错误\nif ! command -v nginx >/dev/null 2>&1; then\n  lm_absent \"未安装 Nginx\"; lm_kv version \"未安装\"; lm_kv state \"-\"\n  lm_check fail installed \"未安装 Nginx\" \"$LM_OS_NAME\" install \"安装 Nginx\"\n  exit 0\nfi\nver=$(nginx -v 2>&1 | sed 's#.*nginx/##')\nlm_kv version \"$ver\"\nif [ \"$LM_INIT\" = systemd ] && systemctl is-active --quiet nginx; then\n  lm_kv state \"运行中\"; lm_kv state_status ok\n  lm_check ok running \"Nginx 运行中\"\nelse\n  lm_kv state \"未运行\"; lm_kv state_status fail\n  lm_check fail running \"Nginx 未运行\" \"$(journalctl -u nginx -n 3 --no-pager -o cat 2>/dev/null | tail -n 1)\" restart \"启动 Nginx\"\nfi\nif out=$(nginx -t 2>&1); then\n  lm_check ok config \"配置语法正确\"\nelse\n  lm_check fail config \"配置有错误\" \"$(printf '%s' \"$out\" | grep -m1 emerg)\"\nfi\nerrs=$(tail -n 500 /var/log/nginx/error.log 2>/dev/null | grep -c '\\[error\\]')\nlm_kv errors \"${errs:-0}\"\n[ \"${errs:-0}\" -gt 20 ] && lm_check warn errors \"最近 500 行日志里有 $errs 条 error\" \"\" logs \"查看日志\"\nss -ltnp 2>/dev/null | grep nginx | awk '{print $4}' | sort -u | while read -r addr; do\n  lm_row ports listen=\"$addr\"\ndone\nexit 0\n",
    "scripts/restart.sh": "# 先校验配置再重启，配置有错时绝不重启（否则会把正在运行的 Nginx 停掉）\nnginx -t || lm_die \"配置校验失败，未重启\" 20\nlm_step \"重启 Nginx\"\nlm_run systemctl restart nginx || lm_die \"重启失败\"\nlm_result ok \"Nginx 已重启\"\n",
    "scripts/install.sh": "if command -v nginx >/dev/null 2>&1; then lm_result ok \"已安装，无需重复安装\"; exit 10; fi\nlm_step \"安装 Nginx（$LM_PKG）\"\ncase \"$LM_PKG\" in\n  apt-get) lm_run apt-get update && lm_run env DEBIAN_FRONTEND=noninteractive apt-get install -y nginx ;;\n  dnf|yum) lm_run \"$LM_PKG\" install -y nginx ;;\n  *) lm_die \"不支持的包管理器：${LM_PKG:-无}\" 20 ;;\nesac || lm_die \"安装失败\"\nlm_run systemctl enable --now nginx || lm_die \"启动失败\"\nlm_result ok \"Nginx 安装完成\"\n",
    "scripts/logs.sh": "tail -n \"${LM_PARAM_LINES:-100}\" /var/log/nginx/error.log 2>&1\n",
    "scripts/collect.sh": "echo \"### nginx -t\"; nginx -t 2>&1\necho \"### systemctl status nginx\"; systemctl status nginx --no-pager -l 2>&1 | head -n 20\necho \"### error.log（最近 60 行）\"; tail -n 60 /var/log/nginx/error.log 2>&1\necho \"### 监听端口\"; ss -ltnp 2>/dev/null | grep -E 'nginx|:80 |:443 '\n"
  }
}
```

## 八、自检清单（输出前逐条核对）

- [ ] JSON 合法，`files` 里包含所有 `script` 引用的文件
- [ ] 有 `status`（check）作为 `panel.refresh`，有 `collect`（check, hidden）作为 `ai.context`
- [ ] 服务未安装 / 未部署时 status 调用了 `lm_absent`，且退出码为 0
- [ ] 面板 / 修复按钮 / 行按钮引用的动作 id 都存在，传的参数都在该动作的 params 里声明过
- [ ] check 动作 risk 为 read 且只读；改动类动作幂等、改配置前备份、高危动作标 danger
- [ ] 脚本没有 source lm.sh、没有交互式命令、没有 bash 专有语法（shell=sh 时）

## 九、企业插件集（Plugin Bundle）团队分发格式

企业需要向运维团队一键分发多个自建插件时，可将多个单文件插件或远程插件地址打包为一个插件集 Manifest JSON（支持通过「导入企业插件集」从本地 JSON、远程 URL 或剪贴板导入；原导入入口也会自动识别插件集）：

```json
{
  "schema": 1,
  "type": "bundle",
  "name": "ACME 运维插件集",
  "version": "1.0.0",
  "description": "团队私有化服务标准运维插件包",
  "plugins": [
    {
      "id": "acme.erp",
      "name": "内部 ERP",
      "version": "1.2.0",
      "url": "https://ops.acme.local/plugins/erp.json"
    },
    {
      "id": "acme.mq",
      "url": "./mq.zip"
    }
  ]
}
```

- `plugins` 数组中的每一项既可以是**远程引用**（`url` 支持完整 `http(s)://` 或相对插件集 URL 的相对路径，目标可为 `.json` 或 `.zip`），也可以直接内联完整的**单文件插件对象**（包含 `schema`、`id`、`actions`、`files` 等）。
- 也兼容顶层直接为 JSON 数组 `[ { ... }, { ... } ]` 的极简格式。
- **增量更新规则**：导入插件集时保留本机已有的其他自定义插件；同 `id` 且版本号与内容指纹均未变化时自动跳过，版本或内容有变化时覆盖更新，单个条目失败不阻断其余合法插件导入。

---

## 我的服务说明

（在这里写：服务名称、安装/部署方式（systemd / docker compose / 二进制）、配置与日志路径、端口、健康检查接口、常见故障及处理方法、希望面板展示什么、需要哪些一键操作。写得越具体，生成的插件越好用。）
