# ZeroTier Portal Edition

专为 **PlayStation Portal**（Android 13 / API 33，`arm64-v8a`，1920×1080 横屏）深度适配的开源 **ZeroTier** Android 客户端。

让已临时解锁并可安装 APK 的 PS Portal 在连接任意联网 Wi-Fi 或手机热点后，直接加入自建 **ZeroTier / ZTNET** 虚拟局域网，稳定访问家中的 PS5、PC、Sunshine 等设备，无需随身携带 N1 / OpenWrt 便携网关。

> **开源协议与署名**：本项目基于 [vnimy/ZeroTier-Android](https://github.com/vnimy/ZeroTier-Android) 与 [kaaass/ZerotierFix](https://github.com/kaaass/ZerotierFix)（**GNU GPL v2.0**）修改，底层使用 [zerotier/ZeroTierOne](https://github.com/zerotier/ZeroTierOne) `1.16.2`（**MPL-2.0**）JNI 核心。详见 [LICENSE](LICENSE) 与 [NOTICE.md](NOTICE.md)。本项目为非官方开源适配版，与 ZeroTier, Inc. 及 Sony Interactive Entertainment 无隶属关系。

---

## 为什么需要 PS Portal 专用版？

PS Portal 运行高度精简的 Sony 定制 Android 13 系统，常见手机版 ZeroTier 客户端存在以下兼容问题：

1. **右上角三点菜单 / PopupMenu 闪退**：Sony 系统 `android.widget.PopupWindow.update` 在 AppCompat 溢出菜单弹出时触发 `WindowManager.LayoutParams.gravity` 空指针异常（`NullPointerException`）。
2. **原生 `AlertDialog` 兼容异常**：部分系统弹窗在 Portal 上表现异常。
3. **无系统文件选择器与摄像头**：`ACTION_OPEN_DOCUMENT` / `ACTION_GET_CONTENT` 无匹配组件，摄像头不可用，无法通过文件选择或扫码导入私有 Planet。
4. **中文输入法 URL 误联想**：Sony 内置 iWnn 输入法在普通 URL 输入框默认开启中文拼音联想，容易把域名/路径拼成中文。

本适配版针对以上问题进行了彻底重构，同时**完整保留 Android 标准 `VpnService` 授权机制**，不修改系统分区、不要求 Root、不依赖 GMS，可作为普通 APK 随时安装与卸载。

---

## 核心特性

### P0：自建 Planet 与可靠入网
- **固定可见的「Planet 设置」入口**：主页面顶部常驻按钮直达独立普通页面，彻底告别溢出菜单闪退。
- **HTTPS / HTTP URL 一键导入自定义 Planet**：
  - 支持手动输入 URL（可选 Bearer Token、可选 SHA-256 校验值），不依赖系统文件选择器或摄像头。
  - 按 ZeroTierOne `World.hpp` 格式执行严格二进制结构校验（头类型 `0x01`、长度边界、根节点数与端点完整性），拒绝 HTML 错误页或截断文件。
  - 清晰展示当前生效模式（官方默认 Planet / 自定义 Planet）、World ID、根节点数、SHA-256 与导入结果。
  - 下载或校验失败时**保留旧的有效配置，绝不破坏本机节点身份（`identity.secret`）**；支持一键恢复官方默认配置。
- **主界面直接入网与真实状态展示**：
  - 主界面直接输入 16 位十六进制 Network ID，支持「添加并连接」「仅添加」「高级选项」。
  - 真实展示本机 10 位节点 ID、核心版本、在线状态、VPN 授权状态、控制器授权状态（如 `ACCESS_DENIED` / `NOT_FOUND` / `REQUESTING_CONFIGURATION` / `OK`）、分配的虚拟 IP 与错误信息，**绝不把已添加或未授权的网络误报为已连通**。
- **默认分流不劫持全局网络**：默认仅路由 ZeroTier 控制器授权的虚拟网段与托管路由，不自动接管全部互联网流量或 DNS；全局路由需用户主动勾选。

### P1：PS Portal 交互与稳定性
- **1920×1080 横屏双栏布局 + DualSense 手柄支持**：深灰原厂风格配色，高对比度琥珀色焦点框，全面支持触屏与手柄方向键 / 确认 / 返回。
- **强制 ASCII 输入优化**：URL、Network ID、SHA-256、DNS、Moon ID 输入框自动避开中文拼音联想。
- **切网与休眠唤醒自动恢复**：
  - 异步初始化核心与 Planet 同步，杜绝主线程网络异常（`NetworkOnMainThreadException`）与 ANR。
  - 监听物理网络切换与亮屏/唤醒事件，自动更新 `setUnderlyingNetworks`、重建并重保护 UDP Socket、立即唤醒 ZeroTier 后台任务重握手。
  - TUN 配置指纹去重，避免控制器刷新配置时重复重建 `tun0` 造成串流抖动；移除热路径逐包调试日志，降低串流延迟。
- **脱敏诊断与日志导出**：内置独立「诊断日志」页，展示设备环境、`/dev/tun`、`VpnDialogs`、Planet 摘要、虚拟 IP、托管路由与 Peers 状态，支持一键导出脱敏日志至应用外部专属目录（自动过滤 Token、Authorization、URL 查询凭证与 `identity.secret`）。

---

## 安装与使用

### 下载与校验
从 [Releases](https://github.com/lthero-big/zerotier-psportal/releases) 下载已签名的 `arm64-v8a` APK，并核对：

- v2.1.0 APK SHA-256：`f9f001b3b8689ddb55a65b3b3c36e0f826f8f8220c5101436c8baeacf5ef5529`
- 签名证书 SHA-256：`6e6addaaddda3716520db46d86fff3507688dd1bcbae8d47cf9fabb965214c51`（自签名证书）

### 安装方式
- **通过 Portal 控制台（推荐）**：使用 [psportal-console](https://github.com/Axixi2233/psportal-console) 的局域网无线装包功能上传已签名的 `arm64-v8a` APK。
- **通过无线 / 有线 ADB**：
  ```bash
  adb connect <portal-ip>:<port>
  adb install -r ZeroTier-Portal-v2.1.0-arm64-release.apk
  ```
- 包名为 `com.vnimy.zerotier.portal`，不会与手机版 `com.vnimy.zerotier` 或 `net.kaaass.zerotierfix` 冲突。

### 首次入网步骤（以自建 ZTNET 为例）
1. 打开 **ZeroTier Portal**，点击顶部 **`Planet 设置`**。
2. 输入你的自建 Planet 下载地址（例如 `https://ztnet.example.com/api/planet`），点击 **`下载、校验并应用`**。确认左侧状态显示 **`自定义 Planet`** 且通过 World 结构校验。
3. 返回主页面，在左侧输入你的 16 位 Network ID，点击 **`添加并连接`**。
4. 首次连接会弹出 Android 系统 VPN 授权确认框（`VpnDialogs`），点击确认授权。
5. 主页面左侧会显示本机 10 位 **节点 ID**（此时状态为 `等待控制器授权 (ACCESS_DENIED)`）。前往你的 ZTNET 网页后台勾选授权该节点。
6. 授权后数秒内自动切换为 **`已连通`** 并显示分配的虚拟 IP 与托管路由，此时即可打开月光（Moonlight）或遥光连接家中设备。

### 导出诊断日志
在顶部点击 **`诊断日志`** → **`导出脱敏日志`**，报告会保存至：
```text
/sdcard/Android/data/com.vnimy.zerotier.portal/files/diagnostics/zerotier-portal-diag-*.txt
```
可通过 `adb pull` 提取，文件已自动脱敏，不包含私钥、身份秘密或访问令牌。

---

## 从源码构建

### 环境要求
- JDK 17
- Android SDK Platform 35 & Build-Tools 35.0.0
- Android NDK `28.2.13676358`（r28c）
- CMake `3.22.1`
- Git（需检出 `externals/core` 子模块）

### 配置 `local.properties`（不提交到 Git）
在仓库根目录创建 `local.properties`：
```properties
sdk.dir=/path/to/android-sdk
cmake.dir=/path/to/android-sdk/cmake/3.22.1

# 可选：Release 签名配置（也可通过环境变量 SIGNING_* 注入）
signing.storeFile=/path/to/release.keystore
signing.storePassword=your_store_password
signing.keyAlias=your_key_alias
signing.keyPassword=your_key_password
```

### 一键构建（自动应用并还原 ZeroTierOne JNI 补丁）

**Windows PowerShell：**
```powershell
git clone --recursive https://github.com/lthero-big/zerotier-psportal.git
cd zerotier-psportal
.\tools\build-portal.ps1 -BuildType Release
```

**Linux / macOS：**
```bash
git clone --recursive https://github.com/lthero-big/zerotier-psportal.git
cd zerotier-psportal
./tools/build-portal.sh release
```

未配置签名时，产物为 `app-release-unsigned.apk`，不能直接安装；GitHub Actions 的构建产物同样未签名。自行签名的 APK 与 Release 版签名不同，无法互相覆盖安装。

默认仅编译 PS Portal 原生架构 `arm64-v8a`（在 `core/build.gradle` 中可按需追加 `armeabi-v7a`）。

---

## 致谢与参考项目
- [vnimy/ZeroTier-Android](https://github.com/vnimy/ZeroTier-Android)
- [kaaass/ZerotierFix](https://github.com/kaaass/ZerotierFix)
- [zerotier/ZeroTierOne](https://github.com/zerotier/ZeroTierOne)
- [sinamics/ztnet](https://github.com/sinamics/ztnet)
- [Axixi2233/psportal-console](https://github.com/Axixi2233/psportal-console) / [Axixi2233/psportal-esp32](https://github.com/Axixi2233/psportal-esp32)
