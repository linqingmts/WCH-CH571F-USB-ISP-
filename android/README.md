# CH571F USB ISP 单设备接口

## uni-app 接入

将 [wch-usb-isp](uni_modules/wch-usb-isp/) 整个目录复制到应用源码目录下的 `uni_modules/`，再将 [usbIsp.mjs](usbIsp.mjs) 放到同级源码目录。使用支持 Kotlin 混编的 Android UTS 工具链重新构建原生宿主。仅替换网页资源不会加载新插件。插件已内置与仓库根目录相同的协议 JAR，避免重复引入。测试目录不参与打包。

### 只读识别

以下代码不会发出擦写命令。打开页面时初始化，监听事件，选择连接后按系统提示授予 USB 权限。只连接一块处于 ISP 模式的目标板。

```js
import { initIsp, connectIsp, flashIsp, disconnectIsp, destroyIsp } from '@/uni_modules/wch-usb-isp'
import { createUsbIsp } from '@/usbIsp.mjs'

const isp = createUsbIsp(
  { initIsp, connectIsp, flashIsp, disconnectIsp, destroyIsp },
  event => {
    if (event.type === 'state') console.log(event.state)
  }
)

export async function identify() {
  await isp.init({ debug: false })
  return isp.connect()
}

export async function closePage() {
  await isp.destroy()
}
```

### 确认后写入

应用负责选取可信的、从地址零开始的整机裸 BIN，核对目标硬件、镜像布局、来源与摘要。不能用 OTA 包或单独分区镜像。以下函数仅供上层在用户明确确认擦除后调用，不应挂在插入、下载完成或页面初始化事件上。

```js
export async function flashConfirmedImage(bytes, expectedSha256, onProgress) {
  if (!(bytes instanceof Uint8Array)) throw new TypeError('Uint8Array required')
  let copy
  try {
    if (!/^[0-9a-f]{64}$/i.test(expectedSha256)) throw new Error('SHA-256 required')
    copy = bytes.byteOffset || bytes.byteLength !== bytes.buffer.byteLength ? bytes.slice() : bytes
    return await isp.flash({
      base64: uni.arrayBufferToBase64(copy.buffer),
      expectedSha256, autoReset: true, onProgress
    })
  } finally {
    if (copy && copy !== bytes) copy.fill(0)
    bytes.fill(0)
  }
}
```

示例会清除传入的可写字节，调用方应传入独占缓冲。使用内存方式时模块不写固件文件，原生层清零自有可写缓冲。不可变字符串与协议库内部副本由运行时回收。诊断仅在可调试宿主中开启。对外分享前移除日志中的设备标识和报文内容。

### 自检

在仓库根目录运行 `node --test android/tests/usbIsp.test.mjs`。这些用例只验证 JS 接口与生命周期，不访问 USB。原生 Android 工程可直接使用 [Kotlin 单设备管理器](uni_modules/wch-usb-isp/utssdk/app-android/WchIsp.kt) 和一份协议 JAR，或按[根目录说明](../README.md)直接调用 Java 接口。

## 生命周期

- 同一时刻一个实例占有原生端口。所有异步操作返回 Promise，重叠操作拒绝 BUSY，不排队擦写。
- init({ debug }) 初始化一次。debug 缺省关闭。诊断时才启用详细数据，禁止向发布日志转发原始 USB 数据、UID 或固件。setLogEnabled(false) 仅停止向观察者转发日志，getLogEnabled() 返回此开关。
- connect() 自动申请权限、探测并返回 chip、uid、bootloader。设备拔出后作废之前的确认，重新连接后由工程重新确认。不得自动重试擦写。
- flash({ filePath, base64, autoReset, expectedSha256, onProgress }) 操作当前连接。filePath 与 base64 必须二选一。base64 接受标准 Base64 文本（按需补齐等号，无换行、无前缀，最多 262144 字符），不写入日志。filePath 为可读绝对路径或持有读取权限的 content:// URI。数据从地址零写入，长度 1 至 196608 字节。expectedSha256 可省略，提供时为原始文件的 64 位十六进制 SHA-256。摘要比对不能判断产品和分区适配。模块不接收偏移、型号或产品配置。
- 协议在擦除前重新核对 UID。autoReset 默认 true，仅在校验成功后请求复位。结果包含 verified、bytesWritten、elapsedMs 和 resetStatus。confirmed 表示收到复位应答，unconfirmed 表示未确认，skipped 表示跳过。即使确认也不代表业务程序已启动。
- disconnect() 释放连接，保留监听。destroy() 等待在途操作结束后释放原生资源，可重复等待。它不强行中止写入。工程在释放完成后才能创建下一实例。原生权限弹窗未返回时，释放也可能等待。
- 调用失败通过 Error 的 code 和 message 传递。公共层可能返回 CLOSED、NOT_INITIALIZED、BUSY、UNAVAILABLE、INVALID_SOURCE、INVALID_BASE64、INVALID_PATH、INVALID_RESET_OPTION、INVALID_SHA256 或 INVALID_REPLY，原生层错误码透传。校验失败不复位，恢复时重新确认设备并重新执行整次烧录。

## 事件

onEvent 接收含 type 的对象。attached、detached 表示接入和断开，state 携带 state，log 携带 message，progress 携带 stage、percent、completed、total、elapsedMs。writing 与 verifying 分阶段计量。onProgress 同时接收当前任务的 progress 事件。以任务 Promise 为最终结果，进度到达 100% 不代替校验或复位确认。观察者应同步、轻量，避免逐包刷新页面。

UTS 端口导出 initIsp(debug, events, done)、connectIsp(done)、flashIsp(filePath, autoReset, expectedSha256, done)、disconnectIsp(done)、destroyIsp(done)。桥内使用 base64: 前缀传递内存镜像，调用 JS 时不可自行拼接。events 多次交付 JSON，done 一次交付 JSON。成功携带 ok=true 与结果字段，失败携带 ok=false、code、message。
