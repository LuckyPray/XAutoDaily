<div style="text-align: center;">
    <h1> XAutoDaily </h1>

[![license](https://img.shields.io/github/license/LuckyPray/XAutoDaily.svg)](https://www.gnu.org/licenses/gpl-3.0.html)
[![GitHub release](https://img.shields.io/github/release/LuckyPray/XAutoDaily.svg)](https://github.com/LuckyPray/XAutoDaily/releases/latest)
[![Download](https://img.shields.io/github/downloads/Xposed-Modules-Repo/me.teble.xposed.autodaily/total)](https://github.com/LuckyPray/XAutoDaily/releases/latest)
[![Telegram](https://img.shields.io/static/v1?label=Telegram&message=Channel&color=0088cc)](https://t.me/XAutoDaily)
[![Telegram](https://img.shields.io/static/v1?label=Telegram&message=Chat&color=0088cc)](https://t.me/XAutoDailyChat)
</div>

XAutoDaily 是一个兼容 QQ 与新版 TIM 的开源全自动签到模块，同时支持 **Xposed** 与原生 **Zygisk** 两种注入模式。

-----

## 注入模式选择与安装

| 模式 | 适用框架 | 系统要求 | 架构支持 | 产物文件 | 是否需要 Xposed 框架 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Xposed 模式** | LSPosed / LSPatch 等 | Android 7.0+（API 24+） | `armeabi-v7a`、`arm64-v8a` | `XAutoDaily_<version>.apk` | 需要 |
| **Zygisk 模式** | Magisk（开启 Zygisk）/ KernelSU（ZygiskNext / ReZygisk）/ APatch | Android 13–17（API 33–37） | `arm64-v8a` | `XAutoDaily-zygisk-<version>.zip` | 不需要 |

- **Xposed 模式安装**：安装 APK 后在 Xposed 框架中勾选模块并配置作用域为 QQ / TIM，随后重启宿主进程即可生效。
- **Zygisk 模式安装**：在 Root 管理器（Magisk / KernelSU / APatch）中直接刷入 Zygisk 模块 ZIP 并按提示重启设备，打开 QQ 或 TIM 即可加载（仅注入主进程与 `:tool` 进程，`:MSF` 进程仅挂载必要防护，其余子进程自动卸载）。
- **注意事项**：
  - **切勿同时启用 Xposed 模式与 Zygisk 模式**，以免重复注入导致冲突。
  - 支持 QQ（8.0.0+ 及 NT QQ）与 TIM（新版全功能支持，旧版 TIM 可能不兼容部分小程序任务）。

## 入口与设置选项说明

### 1. 桌面端应用（XAutoDaily）

- **Shizuku 状态卡片**：实时显示 Shizuku 与守护进程运行状态，点击可授权或启停任务守护。
- **模块入口**：快速跳转至 QQ / TIM 内的 XAutoDaily 设置页面。
- **更多设置**：
  - **通用**
    - **隐藏/显示应用图标**：控制桌面启动器图标的显示状态。
    - **主题颜色**：切换浅色、深色、跟随系统以及纯黑（AMOLED）主题。
    - **允许悬浮窗下方点击**（Android 12+，需 Shizuku）：缓解部分悬浮窗遮挡导致的无法点击问题。
  - **Shizuku 任务守护**
    - **启用任务守护**：在任务到期前提前唤醒 QQ / TIM，结合保活与防冻结恢复机制降低后台休眠导致的漏签率（需保持 Shizuku 运行）。
    - **QQ 任务守护 / TIM 任务守护**：可独立开关对应宿主的任务守护，点击条目可执行一次**唤醒测试**（仅测试唤醒，不会触发签到）。

### 2. 宿主内设置页（QQ / TIM 侧滑 → 设置 → XAutoDaily）

- **首页**：展示今日已执行任务数、快捷**「立即签到」**按钮，以及**签到配置**、**签到状态**、**设置**、**公告**与**关于**入口。
- **模块配置**
  - **签到提示**：执行完签到任务后弹出 Toast 提示。
  - **多线程执行**：启用线程池并发执行任务，加快整体签到速度。
  - **启用签到通知**：任务执行期间展示通知栏进度提醒，完成后自动移除。
  - **任务异常通知**：当任务执行发生异常时发送一次性提醒通知。
  - **日志输出至框架**：将模块日志同时输出至框架日志（默认输出至 `logcat` 与模块本地日志文件）。
  - **输出调试日志**：开启详细调试日志（仅供排查问题使用）。
  - **日志导出**：将日志文件打包为 ZIP 导出至内部存储。
- **通用与备份恢复**
  - **主题风格**：自定义模块设置界面的显示主题。
  - **配置备份 / 配置恢复 / 配置清空**：将当前任务与参数配置打包导出为 ZIP、从备份文件恢复或一键重置。

## 功能介绍

- **会员与特权任务**：会员签到与任务、大会员任务、黄钻签到、腾讯视频会员打卡、会员排行榜点赞、会员公众号签到
- **QQ 等级与日常任务**：QQ 日签卡、浏览动态、阅读小说、完成视频、漫剧任务、盲盒签等
- **群组与空间互动**：新版群打卡、频道签到、亲密空间打卡、QQ 好友字符抽取
- **好友社交互动**：好友名片自动点赞与回赞、好友续火（避免滥用限制字符为 20）、好友空间互访、QQ 运动步数上报
- **小程序与小游戏任务**：体验小游戏、小游戏擂台、登录农场、英雄联盟免费宝箱等（具体任务随内置/在线配置动态更新）
- **多账号与稳定性**：切换 QQ 账号时自动刷新配置会话并安全中断旧账号任务

## 自行构建

- **环境要求**：JDK 21、Android SDK 36（Build-Tools 36.0.0）、NDK 27.0+、CMake 3.22.1+
- **常用构建与测试命令**：
  - 构建 Xposed APK：`./gradlew :app:assembleXposedRelease`（Debug 版：`:app:assembleXposedDebug`）
  - 构建 Zygisk 模块 ZIP：`./gradlew :app:packageZygiskModule`（或 `:app:assembleZygiskRelease` / `:app:assembleZygiskDebug`）
  - 运行单元测试：`./gradlew :app:testXposedDebugUnitTest :app:testZygiskDebugUnitTest`

## 一切开发旨在学习，请勿用于非法用途

- 本项目保证永久开源，欢迎提交 Issue 或者 Pull Request，但是请不要提交用于非法用途的功能。
- 如果某功能被大量运用于非法用途，那么该功能将会被移除。
- 开发人员可能在任何时间**停止更新**或**删除项目**

## License

- [GPL-3.0](https://www.gnu.org/licenses/gpl-3.0.html)

```
Copyright (C) 2022 teble

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```
