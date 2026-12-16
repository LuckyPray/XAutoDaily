<div style="text-align: center;">
    <h1> XAutoDaily </h1>

[![license](https://img.shields.io/github/license/LuckyPray/XAutoDaily.svg)](https://www.gnu.org/licenses/gpl-3.0.html)
[![GitHub release](https://img.shields.io/github/release/LuckyPray/XAutoDaily.svg)](https://github.com/LuckyPray/XAutoDaily/releases/latest)
[![Download](https://img.shields.io/github/downloads/Xposed-Modules-Repo/me.teble.xposed.autodaily/total)](https://github.com/LuckyPray/XAutoDaily/releases/latest)
[![Telegram](https://img.shields.io/static/v1?label=Telegram&message=Channel&color=0088cc)](https://t.me/XAutoDaily)
[![Telegram](https://img.shields.io/static/v1?label=Telegram&message=Chat&color=0088cc)](https://t.me/XAutoDailyChat)
</div>

XAutoDaily 是一个兼容 QQ 大部分版本（含 NT QQ 与新版 TIM）的开源全自动签到模块，同时支持 **Xposed** 与原生 **Zygisk** 两种注入模式。

-----

## 使用方法

### Xposed 模式

- **适用框架**：LSPosed、**NPatch**（免 Root 推荐）等
- **系统与宿主**：Android >= 7.0；QQ >= 8.0.0、TIM（新版全功能支持，旧版可能不兼容小程序签到）
- **步骤**：安装 `XAutoDaily_<version>.apk`，在框架中勾选模块并配置作用域为 QQ / TIM，重启宿主后在设置页点击 **XAutoDaily** 即可配置。

### Zygisk 模式（无需 Xposed 框架 / 无需挂载元模块）

- **适用环境**：Magisk（开启 Zygisk）/ KernelSU（推荐 **NyaZygisk**，或 ZygiskNext）/ APatch
- **系统与架构**：Android 13–17（API 33–37），`arm64-v8a`
- **适用宿主**：仅注入 **QQ**（`com.tencent.mobileqq`），TIM 用户请使用上方 Xposed 模式
- **步骤**：在 Root 管理器中刷入 `XAutoDaily-zygisk-<version>.zip` 并重启设备，打开 QQ 在设置页进入 **XAutoDaily** 即可配置。

> **注意**：切勿同时启用 Xposed 模式与 Zygisk 模式，以免重复注入冲突。

## 部分用户说明

- **免 Root / 修补框架用户**：原太极（TaiChi）等旧框架已逐渐过时，免 Root 场景推荐优先使用 **NPatch**。
- **vivo（含子品牌）全面屏用户**：部分系统魔改可能导致弹窗页面渲染异常，可通过切屏或切换导航方式缓解。
- **Flyme 用户**：部分系统魔改可能导致模块内部分字体渲染异常。

## 功能介绍

- **会员与特权**：会员签到与任务、大会员任务、黄钻签到、腾讯视频会员打卡、会员排行榜点赞、会员公众号签到
- **日常与群组**：QQ 日签卡、新版群打卡、频道签到、亲密空间打卡、QQ 好友字符抽取、小程序 / 小游戏任务
- **好友互动**：好友名片自动点赞与回赞、好友续火（限制 20 字符避免滥用）、好友空间互访、QQ 运动步数上报
- **后台辅助**：支持 Shizuku 任务守护唤醒与配置备份 / 恢复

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
