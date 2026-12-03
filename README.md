# T2CAN iOS BLE 配置端

GPLv3 开源项目。仪表盘资源来自 `06066060606060/t2can-universal-unlock` prerealease，iOS BLE 适配为修改版本，未经上游作者实车验证。

## 下载 IPA

GitHub Actions 生成无签名 `T2CANConfig-unsigned.ipa`。下载后必须使用你自己的证书重签；仓库不包含证书或描述文件。

原仪表盘作为本地资源运行。`DashboardWebView` 在页面加载前替换 `fetch`；所有 `/api/*` 请求经原生 CoreBluetooth 发送到 C6，再由 C6 本机 HTTP 隧道交给原固件处理。设置验证、车型限制、持久化和危险操作确认仍由原 HTTP API 负责。

当前 Mac 只有 Command Line Tools，没有完整 Xcode，尚不能生成或签名 IPA。

生成工程：

```bash
cd ios/T2CANConfig
xcodegen generate
open T2CANConfig.xcodeproj
```

在 Xcode 选择个人开发团队和全能签所需 Bundle ID 后 Archive。最低系统 iOS 17；目标 iOS 26。

普通 GET、表单 POST 和原仪表盘下载接口均走 BLE。工具栏“升级固件”使用独立 BLE OTA 流；C6 进入原维护模式、停止 CAN、校验 ESP 应用镜像并写入 OTA 分区，成功后重启。中断或失败后必须重启模块。

当前边界：没有完整 Xcode，SwiftUI/WKWebView 文件尚未经过 iOS SDK 编译；BLE 核心传输文件已用 Swift 6 严格检查。没有实机 iPhone、实板或车辆验证。
