# lightmux

[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](./LICENSE)
[![CI](https://github.com/ninvfeng/lightmux/actions/workflows/ci.yml/badge.svg)](https://github.com/ninvfeng/lightmux/actions/workflows/ci.yml)
[![CNB](https://img.shields.io/badge/CNB-lightmux-0052D9.svg)](https://cnb.cool/ninvfeng/lighttools/lightmux)

简体中文 | [English](./README.en.md)

**为 tmux 而生的 Android SSH 客户端。安装包只有 3.8MB。**

![lightmux](./docs/images/hero-zh.webp)

在手机上连服务器，你多半是这样：连上去 → `tmux ls` → `tmux a -t xxx` → 再找窗口。

lightmux 把这几步省了：**打开 app，主页就是你所有服务器上的 tmux 会话和窗口**，点一下直接进去。
在终端里从左边缘一划，就能切到另一个会话。

## 截图

<table>
  <tr>
    <td align="center" width="33%"><b>主页：主机 → 会话 → 窗口</b><br><img src="./docs/images/zh/home.webp" width="240" alt="主页：主机 → 会话 → 窗口"></td>
    <td align="center" width="33%"><b>终端 + 快捷栏</b><br><img src="./docs/images/zh/term.webp" width="240" alt="终端 + 快捷栏"></td>
    <td align="center" width="33%"><b>侧滑切会话</b><br><img src="./docs/images/zh/drawer.webp" width="240" alt="侧滑切会话"></td>
  </tr>
  <tr>
    <td align="center" width="33%"><b>监控概览：所有主机一屏看</b><br><img src="./docs/images/zh/overview.webp" width="240" alt="监控概览：所有主机一屏看"></td>
    <td align="center" width="33%"><b>主机监控</b><br><img src="./docs/images/zh/monitor.webp" width="240" alt="主机监控"></td>
    <td align="center" width="33%"><b>文件管理</b><br><img src="./docs/images/zh/files.webp" width="240" alt="文件管理"></td>
  </tr>
  <tr>
    <td align="center" width="33%"><b>端口转发 + 内置浏览</b><br><img src="./docs/images/zh/web.webp" width="240" alt="端口转发 + 内置浏览"></td>
    <td align="center" width="33%"><b>新建主机：密码 / 私钥 / 跳板机</b><br><img src="./docs/images/zh/host.webp" width="240" alt="新建主机：密码 / 私钥 / 跳板机"></td>
    <td align="center" width="33%"><b>设置</b><br><img src="./docs/images/zh/settings.webp" width="240" alt="设置"></td>
  </tr>
</table>

## 功能

- **tmux 会话一屏直达**：会话、窗口的新建 / 切换 / 重命名 / 结束都在主页完成，不用敲命令
- **断线不丢**：切到后台照样在线；网络断了自动重连，回来还在原来那个会话里，屏幕内容也都在
- **顺手的快捷栏**：`Ctrl` `Esc` `Tab` 方向键一应俱全，可以增删、拖动排序，
  还能把常用命令、`Ctrl+B d` 这类组合键做成一个按钮
- **主机监控**：CPU、内存、磁盘、网速、进程、容器，一眼看清哪台机器在忙什么
- **文件管理**：浏览、上传、下载、重命名、删除，小文本文件可直接编辑；支持图片缩放预览、按主机收藏常用目录，多文件传输默认半屏显示明细，收起后保留总进度
- **端口转发**：把服务器上的网页服务（比如 `3000` 端口）转到手机上，在 app 里直接打开；
  终端里一出现 `http://127.0.0.1:3000` 这样的地址，点一下就能看
- **运维插件**：给服务器上的服务装一个专属面板——状态、健康检查、一键修复、常用操作都在里面。
  内置 Docker、Nginx / OpenResty、MySQL / MariaDB、Redis、Linux 系统巡检插件（自动识别宿主机 systemd 与 Docker 容器部署）；
  「一键综合巡检」一次跑完整台服务器的健康检查，汇总正常 / 警告 / 异常，可复制 Markdown 巡检报告或交给 AI 做跨服务关联分析；
  企业可以自建插件，通过文件 / 目录 / 剪贴板 / URL 便捷导入，填写服务说明即可复制「一键开发提示词」发给 AI 生成；
  遇到问题点「AI 诊断」分析根因，处理步骤逐条确认后执行
- **安全**：密码和私钥用系统密钥库加密保存；首次连接记住服务器指纹，被调包会拦下来；
  转发出来的端口只有本机能访问
- **其他**：跳板机（ProxyJump）、密钥统一管理、登录后自动执行命令、
  深浅色主题、多套终端配色、中英双语、应用内检查更新

不做的：本地终端（那是 Termux 的事）、云同步与账号、桌面端。

## 下载

到 [CNB Releases](https://cnb.cool/ninvfeng/lighttools/lightmux/-/releases) 下载最新 APK，
需要 Android 7.0 及以上。目前没上应用商店，安装时允许一次「未知来源」即可，之后可在 app 内检查更新。

## 隐私

没有账号，没有广告，没有统计 SDK。手机这边除了连你自己的服务器，
只在你手动检查更新时访问一次 CNB；AI 诊断只会发往你自己在设置里填写的接口，不填就不会联网。

## 参与

欢迎提 issue 和 PR，地址是 GitHub [ninvfeng/lightmux](https://github.com/ninvfeng/lightmux)。
构建方式与开发约定见 [CONTRIBUTING.md](./CONTRIBUTING.md)，安全问题请走 [SECURITY.md](./SECURITY.md)。
版本历史见 [CHANGELOG.md](./CHANGELOG.md)。

## 许可

[MIT](./LICENSE)。终端内核取自 [Termux](https://github.com/termux/termux-app)（Apache-2.0），
详见 [NOTICE](./NOTICE) 与 [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md)。
