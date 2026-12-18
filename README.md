# CH571F USB ISP

用 Android 手机通过 USB OTG 给 CH571F 烧录完整 BIN。手机直连芯片的 USB 接口，无需电脑、Windows DLL 或外部烧录器。

[Android 快速接入](android/README.md) · [下载 Java 协议库](wch571.jar) · [报文说明与测试记录](PROTOCOL.md)

## 选择接入方式

| 开发环境 | 使用方式 |
| --- | --- |
| uni-app | 复制 [UTS 插件](android/uni_modules/wch-usb-isp/) 和 [JS 接口](android/usbIsp.mjs)，重新构建 Android 原生宿主 |
| Android 原生 | 引入 [Kotlin 单设备管理器](android/uni_modules/wch-usb-isp/utssdk/app-android/WchIsp.kt) 和 `wch571.jar`，使用内置的权限、插拔、进度和错误回调 |
| Java 自定义传输 | 实现 [Isp571.Link](src/wch/Isp571.java) 的 `exchange` 方法，对接自己的 USB 收发接口 |

## 烧录流程

1. 让目标板进入 ISP 模式，通过 OTG 连接手机。模块查找 `4348:55E0` 设备并自动选择 Bulk 收发端点。
2. 授予 USB 权限，读取芯片型号、UID 和 Bootloader 版本。
3. 确认设备和固件。模块在擦除前再次核对 UID，随后写入并逐包校验。
4. 校验通过后按需复位。校验失败时保留 ISP 状态，方便重新连接和烧录。

> **烧录会擦除原程序。** 请备份原固件，使用从地址 `0x0000` 开始的完整裸 BIN。支持 1–196608 字节，按实际长度写入。OTA 包、单独的 APP 或 UPDATE 分区文件不能直接用于整机烧录。

## Android Java 示例

将 `wch571.jar` 放入 `app/libs`，在 Gradle 中添加 `implementation(files("libs/wch571.jar"))`。在 Manifest 声明 USB Host，取得设备权限后，在工作线程执行以下代码。

```xml
<uses-feature android:name="android.hardware.usb.host" />
```

```java
try (wch.AndroidUsb usb = new wch.AndroidUsb(manager, device)) {
    wch.Isp571 isp = new wch.Isp571(usb);
    wch.Isp571.Info info = isp.probe();

    // 首次接入只读取信息。用户确认设备和完整 BIN 后再执行下方操作。
    // isp.flash(bin, info.uid, (verifying, done, total) -> {});
    // isp.reset();
}
```

协议只写程序区，保持 OTP、DataFlash 和读保护配置不变。

## 实测结果

| 环境 | 结果 |
| --- | --- |
| Android USB OTG | 196608 字节整机 BIN 写入、校验通过，复位成功，耗时约 4.0 秒 |
| Windows USB | Bootloader 2.9.0，两轮烧录通过，完成校验异常与重新擦写恢复测试 |

## 项目来源

本项目借助 AI 静态分析 WCHISPTool 的 USB 通信流程，用 Java 独立实现协议，并通过 3100 组编码向量交叉验证。

## 许可证

本项目采用 [MIT License](LICENSE)，版权所有 © 2026 linqingmts。

## 免责声明

本项目为非官方实现，与原厂无隶属关系。相关商标及软件权利归原权利人所有。请仅对已获授权的设备进行烧录，并自行承担固件写入失败或数据丢失的风险。
