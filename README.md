<div align="center">

<img src="docs/brand/icon.png" width="96" alt="TvH-TV 图标">

# TvH-TV

**给 Tvheadend 与直播电视的纯净大屏播放器。**

参照 Enigma2 与传统机顶盒交互打造的原生 Android TV 客户端：没有广告，没有多余装饰，只留画面、频道、节目单和顺手的遥控器操作。<br>
支持 Tvheadend 服务端直播与 DVR 录播，也可直接加载外部 M3U 与 XMLTV 节目单，内置 FFmpeg 音频软解。

<a href="#安装"><img alt="安装指南" src="https://img.shields.io/badge/%E5%AE%89%E8%A3%85%E6%8C%87%E5%8D%97-34a853?style=for-the-badge&logo=android&logoColor=white"></a>
<a href="#遥控器按键"><img alt="遥控器按键" src="https://img.shields.io/badge/%E9%81%A5%E6%8E%A7%E5%99%A8%E6%8C%89%E9%94%AE-1f6feb?style=for-the-badge&logo=tvtime&logoColor=white"></a>
<a href="#开发与编译"><img alt="开发编译" src="https://img.shields.io/badge/%E5%BC%80%E5%8F%91%E7%BC%96%E8%AF%91-d97757?style=for-the-badge&logo=gradle&logoColor=white"></a>

<img alt="版本 v1.0.0" src="https://img.shields.io/badge/%E7%89%88%E6%9C%AC-v1.0.0-2997ff?style=flat-square">
<img alt="Android 5.0+" src="https://img.shields.io/badge/Android-5.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white">
<img alt="Media3 1.8.0 + FFmpeg" src="https://img.shields.io/badge/Media3-1.8.0%20%2B%20FFmpeg-5fa8f5?style=flat-square">

![TvH-TV 底部信息条](docs/screenshots/infobar.png)

</div>

## 功能

<p align="center">
  <img src="docs/screenshots/channels.png" width="49%" alt="双栏半透明频道抽屉与 DVB 字幕">
  <img src="docs/screenshots/infobar.png" width="49%" alt="底部自适应信息条与分辨率/音轨/字幕徽标">
</p>

- **极简换台与频道抽屉**：按 `OK` 直接弹出左侧双栏半透明列表，光标自动落在当前播放频道，右侧画面不被遮挡；支持收藏分类、频道标签分组与数字键直达换台。
- **自适应底部信息条**：按 `←` 呼出或隐藏，左栏随台名与规格自适应收紧，实时显示分辨率（`1080i` / `2160p`）、反交错状态（`硬解反交错` / `GPU反交错`）、当前音轨（`AC3 5.1` / `AAC`）及字幕格式与语种（`DVB·中文` / `TTX·中文` / `字幕关`），中间显示当前与随后节目进度，右侧居中显示时间日期。
- **广播级解码与字幕适配**：基于 Media3 `1.8.0` + Jellyfin FFmpeg 音频解码器，解决老旧国产电视缺少杜比授权导致 AC3/EAC3 无声的问题；支持视频解码（硬解优先 / 软解优先）与音频解码（软解优先 / 硬解优先）独立切换；自动识别硬件反交错与 16:9 变形 DVB 图形字幕，避免字幕拉伸或压扁。

<p align="center">
  <img src="docs/screenshots/epg-list.png" width="49%" alt="电子节目单与提醒/录制图标">
  <img src="docs/screenshots/epg-detail.png" width="49%" alt="节目详情三态预约与服务端录制">
</p>

- **电子节目单（EPG）与三态预约 / 服务端录制**：
  - 按 `→` 打开底部宽屏节目单，可按天翻页预览各台节目。
  - 点开未来节目详情，支持三种精简图标操作：**`🔔 提醒`**（仅开播提醒）、**`⏺ 录制`**（仅 Tvheadend 服务端 DVR 录制）、**`🔔⏺ 提醒+录`**（提醒并同时录制）；再次点击已选状态即取消。
  - 预约节目开播时右上角弹出 **15 秒提醒卡片**，期间按 **`OK / 回车`** 即可立即切换到该频道，不按则自动消失不打扰观看。
  - 节目跨时段切换时（如整点换节目），右上角自动弹出下一节目信息卡片。

<p align="center">
  <img src="docs/screenshots/qr-config.png" width="49%" alt="局域网手机扫码配置与外部 M3U/XMLTV">
  <img src="docs/screenshots/menu.png" width="49%" alt="右侧快捷设置菜单">
</p>

- **局域网手机扫码配置**：打开「源与扫码配置」自动启动临时局域网配置页（默认 `8989` 端口），手机扫码即可填写 Tvheadend、外部 M3U 与 XMLTV 地址并一键同步到电视；退出配置页立即停止服务，零后台常驻。
- **支持外部 M3U 与外部 XMLTV（含 `.xml.gz`）**：
  - 可纯连 Tvheadend、纯播外部 M3U，或 **Tvheadend + 外部 XMLTV 混合补全**（Tvheadend 原生 EPG 优先，缺 EPG 的频道自动用外部 XMLTV 补齐）。
  - 流式解析 XMLTV 并按文件头自动解压 GZIP，内置简繁/高清/括号后缀台名归一化匹配，解析大型节目单依然保持低内存占用。
- **贴合客厅习惯的快捷操作**：
  - **上下键换台方向可调**：支持「下键下一台」（与列表方向一致）或「上键下一台」（传统 CH+/CH- 习惯）。
  - **返回键快速切回上一台**（参考广东广电交互）：看直播时单按 `返回` 秒切上一个频道并轻提示，**2 秒内再按一次 `返回` 直接退出应用**，兼顾来回切台与双击退出；菜单内也可随时关闭。

<p align="center">
  <img src="docs/screenshots/dvr.png" width="66%" alt="Tvheadend 录制回看列表">
</p>

- **Tvheadend 原生录制回看（DVR）**：菜单进入「录制回看」查看预约中、录制中与已完成录像，按 `OK` 直接点播（支持 `← / →` 快退/快进 15 秒、`OK` 暂停/继续、`返回` 回到直播），按 `→` 或删除键取消/删除录像。
- **应用内检查更新（GitHub Releases）**：检测到新版本时在右上角静默提示版本与更新内容，按 `OK`（或从右侧菜单进入「检查更新」）可选择 **`更新`**、**`忽略`**、**`本次版本不更新`** 或 **`永久不更新`**。

## 遥控器按键

| 场景 | 按键 | 功能 |
|---|---|---|
| **全屏直播** | `OK` / `回车` | 打开频道列表（15 秒预约开播弹窗出现时，按 `OK` 立即切台） |
| **全屏直播** | `←` | 显示 / 隐藏底部信息条（OSD） |
| **全屏直播** | `→` / `节目单` | 打开电子节目单（EPG） |
| **全屏直播** | `↑` / `↓` | 切换上/下一个频道（方向可在菜单设置） |
| **全屏直播** | `0–9` | 输入台号直达换台 |
| **全屏直播** | `返回` | 单按切回上一个频道；2 秒内再按退出应用（菜单可开关） |
| **全屏直播** | `菜单` / `设置` | 打开右侧设置菜单 |
| **全屏直播** | `字幕` / `黄键` | 切换字幕 / 收藏当前频道 |
| **频道抽屉** | `←` / `→` / `OK` | 切到左侧分类 / 打开该台 EPG / 换台 |
| **EPG 详情** | `←` / `→` / `OK` / `返回` | 在 `提醒 / 录制 / 提醒+录 / 返回` 之间切换并确认 |
| **录像回看** | `←` / `→` / `OK` / `返回` | 快退 15 秒 / 快进 15 秒 / 暂停继续 / 返回直播 |

## 安装

### 方式一：U 盘安装

将编译好的 `TvH-TV.apk` 拷入 U 盘，插到电视或电视盒上，通过系统文件管理器安装即可。

### 方式二：ADB 安装

```bash
adb connect <电视IP>:5555
adb -s <电视IP>:5555 install -r app/build/outputs/apk/release/TvH-TV.apk
```

安装后可选执行一次全量 AOT 编译，进一步提升启动与界面响应速度：

```bash
adb -s <电视IP>:5555 shell cmd package compile -m speed -f com.tvhtv.app
```

## 配置说明

首次打开会自动进入配置界面，同时在右侧显示局域网二维码（如 `http://192.168.x.x:8989`），手机连同一 Wi-Fi 扫码即可填写：

1. **Tvheadend 模式**：填写服务器地址（如 `192.168.1.100:9981` 或反向代理 `https://tv.example.com/tv`）、账号密码（支持 Basic 与 Digest 认证）与流配置（默认 `pass`）。
2. **外部 M3U 模式**：Tvheadend 地址留空，直接填写 M3U 播放列表地址（支持 `tvg-id`、`tvg-chno`、`group-title`）。
3. **混合补全模式**：同时填写 Tvheadend 地址与外部 XMLTV 地址（支持 `.xml` 与 `.xml.gz`），即可保留 Tvheadend 原生 DVB 节目单与 DVR 录制能力，同时自动补全无 EPG 频道的节目表。

## 开发与编译

环境要求：JDK 17 或 21、Android SDK（`compileSdk 36`，`minSdk 21`，`targetSdk 35`）。

```bash
# 编译 R8 优化版 Release APK 并运行 Lint 检查
./gradlew :app:assembleRelease :app:lintDebug

# 产物路径
app/build/outputs/apk/release/app-release.apk
```

### 核心代码结构

| 文件 | 说明 |
|---|---|
| [MainActivity.kt](app/src/main/java/com/tvhtv/app/MainActivity.kt) | 播放生命周期、遥控器按键分发、换台/返回切回、15 秒提醒直切与 DVR 控制 |
| [TvOsd.kt](app/src/main/java/com/tvhtv/app/TvOsd.kt) | 底部信息条、双栏频道抽屉、EPG 节目单与三态详情、录像回看、菜单与扫码配置页 |
| [BroadcastVideo.kt](app/src/main/java/com/tvhtv/app/BroadcastVideo.kt) | 音视频解码器选择、FFmpeg 音频集成、硬解/GPU 反交错、HDR 适配与 DVB 字幕比例修正 |
| [Tvheadend.java](app/src/main/java/com/tvhtv/app/Tvheadend.java) | Tvheadend HTTP/Digest API（频道、EPG、播放凭据、DVR 预约/取消/回看流） |
| [ExternalSources.kt](app/src/main/java/com/tvhtv/app/ExternalSources.kt) | 外部 M3U 解析与低内存流式 XMLTV（`.xml` / `.xml.gz`）解析器 |
| [AppUpdater.kt](app/src/main/java/com/tvhtv/app/AppUpdater.kt) | GitHub Releases 版本检测、带进度下载与安装调用 |
| [LanConfigServer.kt](app/src/main/java/com/tvhtv/app/LanConfigServer.kt) | 按需启停的局域网扫码配置微服务器 |
| [QrCode.kt](app/src/main/java/com/tvhtv/app/QrCode.kt) | 零依赖纯 Kotlin ISO/IEC 18004 二维码编码器 |
| [TvState.kt](app/src/main/java/com/tvhtv/app/TvState.kt) | 不可变 Compose UI 状态与交互接口 |
| [TvTheme.kt](app/src/main/java/com/tvhtv/app/TvTheme.kt) | 深灰蓝半透明主题配色与自定义矢量图标 |
