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

示例会清除传入的可写字节，调用方应传入独占缓冲。使用内存方式时模块不写固件文件，原生层清零自有可写缓冲，其余内存由运行时回收。

### 自检

在仓库根目录运行 `node --test android/tests/usbIsp.test.mjs`。这些用例只验证 JS 接口与生命周期，不访问 USB。原生 Android 项目可直接使用 [Kotlin 单设备管理器](uni_modules/wch-usb-isp/utssdk/app-android/WchIsp.kt) 和一份协议 JAR，或按[根目录说明](../README.md)直接调用 Java 接口。

## JS 接口

| 方法 | 行为 |
| --- | --- |
| `init({ debug })` | 启动插拔监听。调试日志默认关闭，仅在可调试宿主中生效 |
| `connect()` | 申请权限、连接一台设备，返回 `chip`、`uid`、`bootloader` 和 `versionRaw` |
| `flash(options)` | 复核 UID，擦除、写入并校验。每次执行一个任务 |
| `disconnect()` | 释放当前连接，继续监听插拔 |
| `destroy()` | 等待当前操作结束并释放资源。下次使用时重新创建实例 |
| `setLogEnabled(enabled)` / `getLogEnabled()` | 控制和查询 JS 层的日志转发 |

### flash 参数

| 参数 | 用途 |
| --- | --- |
| `base64` 或 `filePath` | 二选一。使用标准 Base64 字符串，或传入绝对路径、已授权的 `content://` URI |
| `expectedSha256` | 可选。用 64 位十六进制摘要核对原始 BIN |
| `autoReset` | 默认 `true`，校验成功后复位 |
| `onProgress` | 接收本次任务的写入和校验进度 |

输入为从地址零开始的完整裸 BIN，长度 1–196608 字节。Base64 使用标准填充，省略前缀和换行。

### 进度与结果

`onEvent` 接收 `attached`、`detached`、`state`、`progress` 和 `log` 事件。进度事件包含 `stage`、`percent`、`completed`、`total` 和 `elapsedMs`。写入与校验分别计数，因此界面应同时显示阶段和百分比。

等待 `flash()` 返回 `verified`、`bytesWritten`、`elapsedMs` 和 `resetStatus`。复位状态为 `confirmed`（已应答）、`unconfirmed`（未收到应答）或 `skipped`（未请求复位）。

失败时读取异常的 `code` 和 `message`。遇到 `BUSY` 时等待当前任务结束。设备拔出或 UID 改变后，重新连接并确认目标。校验失败时模块不会复位。

### UTS 端口

[接口定义](uni_modules/wch-usb-isp/utssdk/interface.uts)与[原生入口](uni_modules/wch-usb-isp/utssdk/app-android/index.uts)提供五个方法。多次事件回调 `events` 与单次结果回调 `done` 均传递 JSON 字符串。

```text
initIsp(debug, events, done)
connectIsp(done)
flashIsp(filePath, autoReset, expectedSha256, done)
disconnectIsp(done)
destroyIsp(done)
```
