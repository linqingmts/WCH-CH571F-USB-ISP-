# CH571F USB ISP 报文与测试记录

[返回首页](README.md) · [Java 协议实现](src/wch/Isp571.java) · [USB 传输](src/wch/AndroidUsb.java)

## USB 接口

设备标识为 `4348:55E0`。在同一接口内查找最大包长至少 64 字节的 Bulk IN 和 Bulk OUT。只有一对端点符合条件时才建立连接。

## 报文格式与命令

所有数字字段小端。发送 CMD | 载荷长度 u16 | 载荷。应答 CMD | 未解析字节 | 长度 u16 | 载荷。DLL 的 USB 接收分支在 RVA BF06 检查长度及命令。下列指令编号和报文字节用十六进制，长度和偏移用十进制。

1. A1 12 00 71 13，随后是 16 字节 ASCII “MCU ISP & WCH.CN”，无终止符。配置 McuSer=3 经 75A8 按位或 10h，型号 113 即 71h。期望返回 71 13。见 1172、11DB、75A4、7A39。
2. A7 02 00 1F 00。返回载荷 26 字节，掩码两字节，四组各四字节，最后八字节 UID。版本原始字节位于完整回包偏移 18，UID 位于 22。见 1EC0、2031、20E6。
3. A3 发送 n=30..60 字节随机数 S。令 q=floor(n/7)，r=floor(n/5)，u 为 UID 八字节之和低八位。K[0..6] 依次取 S 下标 [4q,r,q,6q,3q,3r,5q] 的值异或 u。K[7]=(K[0]+0x71) mod 256。应答载荷首字节为 K 字节和低八位。DLL 允许零值跳过检查，本实现严格比对，因此部分版本可能停止。见 D540、1D45。例 UID 01..08，S=00..1D，K=34 22 20 3C 28 36 30 A5。
4. 原始 BIN 用 FF 补至 8 字节倍数。A4 04 00 后跟 u32 擦除量 max(8,ceil(补齐后字节数/1024))。见 5D2C、5D6B、876D。
5. A5 按 56 字节切片，载荷为 u32 字节偏移、一个随机字节、每片从 K[0] 开始循环异或的固件。满帧长 64。CH571 分支不追加空写。见 195D、D500、8820、8877。
6. 再执行 A3，使用新 K 逐片发送 A6，布局与 A5 相同。见 891C、17CB。A4/A5/A6 应答载荷均要求 00 00。
7. A2 01 00 01 请求复位，期待 00 00。实测设备返回成功后退出 ISP 模式。见 1E26。

## Windows 实机记录

Windows 通过 CH375DLL64 收发 USB 数据，Java 协议库生成和解析报文。

- Bootloader 2.9.0，4348:55E0，Bulk OUT 02 / IN 82，最大包 64。A1 回包 A1 00 02 00 71 13。A7 回包载荷 26 字节。A3 长度 30 至 60 的 31 组协商全部匹配。
- 测试镜像 idle.bin 仅用于已授权擦写的测试板。入口为 RISC-V 原地循环，不驱动外设。8193 字节，补 FF 至 8200 字节，SHA256（未补齐）ae64176d30aee850e15d320527a1a330237f81d9d8931d84fee92de2e56bda8c。
- A4 04 00 09 00 00 00，A5 和 A6 各 147 包（146 × 56 + 24）。两次烧录都成功。每次结束后独立 Python 实现使用全零种子，按 205 × 40 字节重新执行 A6，全部匹配。使用芯片比较功能，无明文读回。
- 首轮故意改变比较数据 1 位，返回 0A 00。重新握手后正确数据仍收到 FE 00。重新擦写后恢复。模块在校验失败时停止，不发送复位命令。
- 第二轮恢复后 A2 01 00 01 返回 A2 00 02 00 00，2 秒后 Windows 在线 USB 列表不再包含该 ISP 设备。未对 DataFlash 或 OTP 发送写指令。未恢复之前的应用。

## Android OTG 实机记录

手机通过 USB Host 连接 CH571F。一次 196608 字节整机 BIN 烧录耗时约 4.0 秒，从开始处理镜像计至收到复位应答。校验通过后，系统记录到 ISP 设备断开。

## 测试与复现

| 测试 | 结果 |
| --- | --- |
| JVM 协议 | 22 项通过，涵盖密钥向量、镜像长度、设备异常和非法输入 |
| 编码交叉验证 | 30–60 字节的每种种子长度各 100 组，共 3100 组通过 |
| Android USB 替身 | 9 组通过，涵盖权限、端点、连接、收发和释放 |
| JS 接口 | 3 项通过，涵盖输入检查、任务互斥和资源释放 |

在仓库根目录使用 PowerShell 运行。测试替身只用于 JVM 测试。

```powershell
javac -cp wch571.jar -d tests test/stubs/android/hardware/usb/*.java test/wch/*.java
java -cp "wch571.jar;tests" wch.UsbTest
java -cp "wch571.jar;tests" wch.Cross test/vectors.bin
java -cp "wch571.jar;tests" wch.Test571
node --test android/tests/usbIsp.test.mjs
```

## 分析依据

借助 AI 静态分析 `WCH55xISPDLL.dll 3.8.0.0`，独立实现报文与编码算法。上文的地址为该版本的 RVA。通过逐条模拟 `D600–D696` 的指令生成编码测试向量。

DLL SHA-256 为 `EEF0CA43AD4B316D9533A13C3C1B0C09110CF05292756E1550CA0650B58CD517`。

[原始测试归档](CH571F-ISP-hardware-test.zip) · [chprog](https://pypi.org/project/chprog/) · [其他系列实现参考](https://gist.github.com/andelf/654a8fe638c9f9aef1067f913a4f659d)
