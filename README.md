# TvH-TV 📺

> 轻量纯净的原生 Android TV / 手机直播电视客户端

<div align="center">
  <img src="docs/brand/icon.png" width="96" height="96" alt="TvH-TV Logo">
  <h3>TvH-TV</h3>
  <p>专为 Tvheadend 与 M3U / XMLTV 打造的极简广电直播播放器</p>

  <p>
    <a href="https://github.com/hiper25/TvH-TV/releases/latest">
      <img src="https://img.shields.io/github/v/release/hiper25/TvH-TV?color=3b82f6&style=flat-square&label=Release" alt="Latest Release">
    </a>
    <img src="https://img.shields.io/badge/Platform-Android%20TV%20%7C%20Android%205.0%2B-22c55e?style=flat-square" alt="Android 5.0+">
    <img src="https://img.shields.io/badge/Player-Media3%20ExoPlayer-6366f1?style=flat-square" alt="Media3">
    <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-0ea5e9?style=flat-square" alt="Jetpack Compose">
  </p>

  <p>
    <a href="#-下载与安装">下载安装</a> •
    <a href="#-核心功能">核心功能</a> •
    <a href="#-界面导览">界面导览</a> •
    <a href="#-快捷上手">快捷上手</a> •
    <a href="#-本地编译">本地编译</a>
  </p>
</div>

---

**TvH-TV** 是一款主打“开电视就能看、界面不挡画面”的原生直播客户端。支持 **Tvheadend 服务器**、**外部 M3U 链接** 以及 **网页端上传本地 M3U 文件**，搭配 **XMLTV 节目单** 与 **网页遥控器**，无论是电视盒子还是手机都能直接上手。

## 📦 下载与安装

| 渠道 | 说明 | 获取方式 |
| :--- | :--- | :--- |
| **正式版 APK** | 通用安装包（支持 Android TV / 电视盒子 / 手机） | **[前往 GitHub Releases 下载最新版](https://github.com/hiper25/TvH-TV/releases/latest)** |
| **应用内更新** | 自动检测新版本并多节点加速下载安装 | 打开右侧菜单 → **检查更新** |

安装后打开应用，用手机扫描电视屏幕上的二维码即可完成配置，无需用遥控器逐字输入网址。

## ✨ 核心功能

- **多源自由组合**：支持 Tvheadend、远程 M3U 链接（含 HLS / DASH / RTSP 流）、**网页端上传本地 `.m3u / .m3u8` 文件**，也可搭配外部 XMLTV（`.xml` / `.xml.gz`）自动补全 EPG 节目单。
- **频道台标自动加载**：自动读取 Tvheadend 台标、M3U `tvg-logo` 与 XMLTV `<icon>`，自动裁边并统一视觉比例，内置本地缓存，可在菜单一键开关。
- **独立端口网页遥控器**：默认开启（端口 `8998`，与扫码配置端口 `8989` 独立不冲突），用手机或电脑浏览器即可操控方向键、**一键呼出菜单（适配无菜单键的国际版电视盒子）**、直选频道和上传 M3U，菜单内随时可关闭。
- **电子节目单与录制回看**：支持跨天浏览 EPG、长简介滚动查看、**准点 / 提前 1 / 2 / 5 分钟预约提醒**（带 15 秒倒计时条，按确认键直达频道）；接入 Tvheadend 时支持 DVR 录制与回看播放（专属进度条 OSD、左右键平滑快进/快退与长按加速、回看内切换音轨/字幕/解码，连按两次返回键回到直播）。
- **广电直播优化**：内置反交错、HDR 输出适配、软硬解切换、多音轨与 DVB 字幕切换、可调数字选台等待时间、休眠唤醒自动重连与播放异常一键重试。

## 🖼️ 界面导览

| 底部节目信息条 | 左侧频道与分组列表 |
| :---: | :---: |
| ![底部信息条](docs/screenshots/infobar.png) | ![频道列表](docs/screenshots/channels.png) |

| 电子节目单（EPG） | 节目详情与预约 / 录制 |
| :---: | :---: |
| ![电子节目单](docs/screenshots/epg-list.png) | ![节目详情](docs/screenshots/epg-detail.png) |

| 预约开播提醒 | Tvheadend 录制回看 |
| :---: | :---: |
| ![预约开播提醒](docs/screenshots/epg-reminder.png) | ![录制回看](docs/screenshots/dvr.png) |

| 右侧设置菜单（含台标 / 网页遥控 / 更新） | 扫码配置与本地 M3U 上传 |
| :---: | :---: |
| ![设置菜单](docs/screenshots/menu.png) | ![扫码配置](docs/screenshots/qr-config.png) |

| 新版本更新提醒 | 后台多节点加速下载 |
| :---: | :---: |
| ![新版本更新提醒](docs/screenshots/update-toast.png) | ![后台加速下载](docs/screenshots/ota-download.png) |

## 🎮 快捷上手

### 1. 遥控器按键

| 按键 | 功能 |
| :--- | :--- |
| `上` / `下` | 切换频道（方向可在菜单切换）；回看录像时显隐进度条 |
| `确认 (OK)` | 打开频道列表；有预约提醒/更新弹窗时按确认直达；回看时暂停/继续 |
| `左` / `右` | 直播时左键显隐信息条、右键打开 EPG；回看时快退/快进（长按自动加速） |
| `菜单 (MENU)` | 打开右侧设置菜单（直播与回看均支持切换音轨/字幕/画幅/解码） |
| `返回` | 关闭浮层；直播时按一次切回上一台、连按两次退出；回看时连按两次回到直播 |
| `数字键 0–9` | 输入频道号快速选台（等待时间可在菜单调节，按确认立即切台） |

### 2. 手机扫码配置 & 网页遥控

- **扫码配置（端口 `8989`）**：首次打开或进入菜单 →「源与扫码配置」，手机与电视在同一 Wi-Fi 下扫码，可填写 Tvheadend / M3U / XMLTV，或直接上传手机里的本地 M3U 文件。
- **网页遥控（端口 `8998`）**：默认开启，在浏览器打开电视的 `http://<电视IP>:8998`（具体地址可在右侧菜单 →「网页遥控」查看，不需要时可在此关闭）。

## 🛠️ 本地编译

```bash
git clone https://github.com/hiper25/TvH-TV.git
cd TvH-TV
./gradlew :app:assembleRelease
```

编译产物位于 `app/build/outputs/apk/release/`。
