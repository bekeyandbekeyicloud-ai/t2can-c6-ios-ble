# T2CAN iOS / Android BLE 配置端

GPLv3 开源项目。仪表盘资源来自 `06066060606060/t2can-universal-unlock` prerealease，手机 BLE 适配为修改版本，未经上游作者实车验证。

## 下载 IPA

GitHub Actions 生成无签名 `T2CANConfig-unsigned.ipa`。下载后必须使用你自己的证书重签；仓库不包含证书或描述文件。

原仪表盘作为本地资源运行。`DashboardWebView` 在页面加载前替换 `fetch`；所有 `/api/*` 请求经原生 CoreBluetooth 发送到 C6，再由 C6 本机 HTTP 隧道交给原固件处理。设置验证、车型限制、持久化和危险操作确认仍由原 HTTP API 负责。

GitHub Actions 已完成 iOS SDK 编译；IPA 保持无签名。

生成工程：

```bash
cd ios/T2CANConfig
xcodegen generate
open T2CANConfig.xcodeproj
```

在 Xcode 选择个人开发团队和全能签所需 Bundle ID 后 Archive。最低系统 iOS 17；目标 iOS 26。

普通 GET、表单 POST 和原仪表盘下载接口均走 BLE。工具栏“升级固件”使用独立 BLE OTA 流；C6 进入原维护模式、停止 CAN、校验 ESP 应用镜像并写入 OTA 分区，成功后重启。中断或失败后必须重启模块。

## 下载 APK

`Build Android APK` workflow 生成调试签名 `app-debug.apk`，允许“安装未知应用”后可直接安装。Android 8.0 起支持，Android 12 起会请求“附近设备”权限。Android 端同样内置仪表盘，并把全部 `/api/*` 请求转发到 C6 BLE GATT 服务。

当前边界：iOS 和 Android 均已通过云端 SDK 编译；尚未在真机验证 BLE、设置和 OTA，也没有车辆验证。
