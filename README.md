# CH571F USB ISP · Android 集成与报文说明

## 免责声明与权利说明

> **本项目为非官方、独立的互操作性研究项目。** 本项目与南京沁恒微电子股份有限公司（WCH）无隶属关系，未获其官方认证或背书。本文中的报文和算法说明来自逆向分析与测试，不代表沁恒官方协议规范。

- **来源与权利**　本项目未使用沁恒公开发布的协议源码，也未随仓库分发官方 DLL 或其源代码。沁恒相关软件、商标及资料的权利归各自权利人所有。本仓库公开可见不代表沁恒已开放其软件源码或授予相关许可。使用、修改或分发前，请自行确认适用的许可条款及法律要求。
- **使用风险**　仅在有权操作的设备上使用。烧录会擦除原有程序，失败可能导致设备无法启动或数据丢失。请先备份原固件并确认恢复方式。测试文件 `idle.bin` 只执行原地循环，不能恢复原应用。
- **验证范围与责任**　已在 Windows 和 Android USB OTG 上验证 CH571F 擦写与校验。Windows 记录的 Bootloader 为 2.9.0。Android 复位后应用启动尚未独立验证。项目按现状提供，不保证适用于其他芯片、版本或量产环境。在适用法律允许的范围内，作者不对使用本项目造成的损失承担责任。

## 分析过程与实测概况

本项目借助 AI 静态分析沁恒 WCHISPTool 中的 DLL，梳理 USB 报文、编码算法和烧录流程，再用 Java 独立实现，并通过 3,100 组测试向量交叉核对编码算法。Windows 环境下已在 CH571F 芯片上完成两轮烧录与校验，Android 手机 USB OTG 已完成一次整机 BIN 烧录、校验和复位应答验证。原始测试归档见 [ZIP](CH571F-ISP-hardware-test.zip)。

基于 WCH55xISPDLL.dll 3.8.0.0 的静态分析，SHA256 EEF0CA43AD4B316D9533A13C3C1B0C09110CF05292756E1550CA0650B58CD517。初期分析时未连接实物，后续实测结果见文末。仅针对 CH571、USB ISP、从地址零开始的完整裸 BIN。不要传入 HEX 文本或带 OTA 头的镜像。无需 Windows DLL。

## Android

- [单设备烧录模块和接入示例](android/README.md)提供 Kotlin、UTS 插件与 JS 接口，支持 USB 权限、热插拔、后台通信、UID 复核、进度回调和内存固件。
- 只需要 Java 协议层时，可使用下方的直接集成方式。两种接法只需引入一份 JAR。

### Java 直接集成

将 wch571.jar 放入 app/libs，使用 implementation(files("libs/wch571.jar"))，或复制 src/wch 源码，二选一。Manifest 声明 `<uses-feature android:name="android.hardware.usb.host" />`。由 App 选择目标设备、申请 UsbManager 权限并等待授权，在工作线程执行。首次只运行 probe，记录实际版本和 UID。示例中的 manager、device、bin 由 App 提供。

    try (wch.AndroidUsb usb = new wch.AndroidUsb(manager, device)) {
        wch.Isp571 isp = new wch.Isp571(usb);
        wch.Isp571.Info info = isp.probe();
        // 仅在已确认目标 UID 和固件来源、型号、地址布局后启用下面两行
        // isp.flash(bin, info.uid, (verify, done, total) -> {});
        // isp.reset();
    }

flash 会再次识别并检查 UID，随后擦除、写入、逐包校验。中途失败可能留下一块不能启动的板。先用可恢复的测试板，保留原固件。校验完成和复位应分开记录，复位时断开可能导致收不到应答。未实现读保护修改、OTP 或 DataFlash 操作。校验不等于固件签名验证。

## 线协议
所有数字字段小端。发送 CMD | 载荷长度 u16 | 载荷。应答 CMD | 未解析字节 | 长度 u16 | 载荷。DLL 的 USB 接收分支在 RVA BF06 检查长度及命令。下列指令编号和报文字节用十六进制，长度和偏移用十进制。

1. A1 12 00 71 13，随后是 16 字节 ASCII “MCU ISP & WCH.CN”，无终止符。配置 McuSer=3 经 75A8 按位或 10h，型号 113 即 71h。期望返回 71 13。见 1172、11DB、75A4、7A39。
2. A7 02 00 1F 00。返回载荷 26 字节，掩码两字节，四组各四字节，最后八字节 UID。版本原始字节位于完整回包偏移 18，UID 位于 22。见 1EC0、2031、20E6。
3. A3 发送 n=30..60 字节随机数 S。令 q=floor(n/7)，r=floor(n/5)，u 为 UID 八字节之和低八位。K[0..6] 依次取 S 下标 [4q,r,q,6q,3q,3r,5q] 的值异或 u。K[7]=(K[0]+0x71) mod 256。应答载荷首字节为 K 字节和低八位。DLL 允许零值跳过检查，本实现严格比对，因此部分版本可能停止。见 D540、1D45。例 UID 01..08，S=00..1D，K=34 22 20 3C 28 36 30 A5。
4. 原始 BIN 用 FF 补至 8 字节倍数。A4 04 00 后跟 u32 擦除量 max(8,ceil(补齐后字节数/1024))。见 5D2C、5D6B、876D。
5. A5 按 56 字节切片，载荷为 u32 字节偏移、一个随机字节、每片从 K[0] 开始循环异或的固件。满帧长 64。CH571 分支不追加空写。见 195D、D500、8820、8877。
6. 再执行 A3，使用新 K 逐片发送 A6，布局与 A5 相同。见 891C、17CB。A4/A5/A6 应答载荷均要求 00 00。
7. A2 01 00 01 请求复位，期待 00 00。参数 01 是本模块选择，实际启动行为需实测。见 1E26。

实际设备 VID/PID 预设 4348:55E0，动态找唯一 Bulk 收发对。已验证设备的端点与复位行为见下方记录，其他芯片版本兼容性仍需实测。公开对照 https://pypi.org/project/chprog/ 与 https://gist.github.com/andelf/654a8fe638c9f9aef1067f913a4f659d ，不同系列不能混用。

## 离线复测
JDK 24，Android SDK 36，Java 8 字节码。以下命令用于 Windows。已通过 1 组固定向量、10 种镜像长度、9 种设备异常、2 种非法长度。模拟设备按上述协议实现，不能代替真实抓包。

    javac -cp wch571.jar -d tests test/wch/Test571.java
    java -cp "wch571.jar;tests" wch.Test571
## 测试记录 · 2026-12-18
原 JAR 未修改。JVM 上 22 项协议测试通过。对 DLL RVA D600–D696 的反汇编指令逐条模拟，以 8 字节 UID 和 71h 型号为输入，对 30 到 60 字节每个种子长度生成 100 组向量，Java 与 3100 组预期值一致。仅检验派生函数，未加载执行 DLL。Android USB 替身测试 9 组通过，包括错误 VID、未授权、端点缺失或歧义、打开或占用失败、短写、读失败、正常收发及关闭。D8 已完成 min API 21 转换。
该轮离线测试时 Windows 在线设备无 4348:55E0，ADB 无设备。未进行 Android 真机、芯片擦写或断电启动验证。不可视为量产验收。test/stubs 仅用于 JVM 测试，不得打进 App。

    javac -cp wch571.jar -d tests test/stubs/android/hardware/usb/*.java test/wch/*.java
    java -cp "wch571.jar;tests" wch.UsbTest
    java -cp "wch571.jar;tests" wch.Cross test/vectors.bin
    java -cp "wch571.jar;tests" wch.Test571
## CH571 Windows 实机记录 · 2026-12-19
下列结果更新前面的离线阶段记录。原 JAR 未修改。Windows CH375DLL64 负责 USB 读写，协议由 JAR 实现。该轮仅验证 Windows，Android 结果见下一节。
- Bootloader 2.9.0，4348:55E0，Bulk OUT 02 / IN 82，最大包 64。A1 回包 A1 00 02 00 71 13。A7 回包载荷 26 字节。A3 长度 30 至 60 的 31 组协商全部匹配。
- 测试镜像 idle.bin 仅用于已授权擦写的测试板。入口为 RISC-V 原地循环，不驱动外设。8193 字节，补 FF 至 8200 字节，SHA256（未补齐）ae64176d30aee850e15d320527a1a330237f81d9d8931d84fee92de2e56bda8c。
- A4 04 00 09 00 00 00，A5 和 A6 各 147 包（146 × 56 + 24）。两次烧录都成功。每次结束后独立 Python 实现使用全零种子，按 205 × 40 字节重新执行 A6，全部匹配。使用芯片比较功能，无明文读回。
- 首轮故意改变比较数据 1 位，返回 0A 00。重新握手后正确数据仍收到 FE 00。重新擦写后恢复。不要在校验失败时自动复位或忽略错误。
- 第二轮恢复后 A2 01 00 01 返回 A2 00 02 00 00，2 秒后 Windows 在线 USB 列表不再包含该 ISP 设备。未对 DataFlash 或 OTP 发送写指令。未恢复之前的应用。
- 仅验证地址零开始的原始镜像。不要将分区 APP 或 UPDATE 单独作为整片镜像传给 flash。


## Android USB OTG 实机记录

- Android 手机通过 USB Host 直连一块 CH571F。系统枚举到协议对应的 USB ISP 设备，使用原协议 JAR 和单设备模块完成一次完整流程。
- 本次整机裸 BIN 为 196608 字节，应用报告进度 100%、校验通过、复位已应答，显示耗时约 4.0 秒。系统随后记录 ISP 设备断开。此耗时为单次观测，不含固件获取时间。
- 196608 字节是当前协议实现的写入上限。输入按实际长度处理，无需填满整个空间。长度与 SHA-256 不能独立证明镜像适合目标硬件。
- 复位应答和 USB 断开不能证明应用已正常运行。未覆盖其他手机、所有 Bootloader 版本或量产稳定性。原始归档保留当时的测试说明，本次未附加实机固件、截图或原始日志。
