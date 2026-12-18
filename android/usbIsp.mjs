'use strict'

// The native driver owns one receiver and one connection per process.
let owner = null

function failure(code, message) {
  return Object.assign(new Error(message || code), { code })
}

function invoke(port, name, ...args) {
  return new Promise((resolve, reject) => {
    if (!port || typeof port[name] !== 'function') {
      reject(failure('UNAVAILABLE', name + ' unavailable'))
      return
    }
    port[name](...args, json => {
      let result
      try { result = JSON.parse(json) } catch (_) { /* reject below */ }
      if (result && result.ok === true) resolve(result)
      else if (result && result.ok === false) reject(failure(result.code, result.message))
      else reject(failure('INVALID_REPLY', name + ' returned invalid JSON or status'))
    })
  })
}

function notify(listener, event) {
  if (typeof listener !== 'function') return
  try { listener(event) } catch (_) { /* Observers cannot interrupt native transfers. */ }
}

function sourceOf(filePath, base64) {
  if ((filePath === undefined) === (base64 === undefined)) throw failure('INVALID_SOURCE')
  if (base64 === undefined) {
    if (typeof filePath !== 'string' || !filePath.trim() || filePath.startsWith('base64:')) {
      throw failure('INVALID_PATH')
    }
    return filePath
  }
  // Standard, padded Base64. 192 KiB expands to 256 KiB of ASCII.
  if (typeof base64 !== 'string' || !base64.length || base64.length > 262144 ||
      base64.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(base64) ||
      (base64.endsWith('==') ? !/[AQgw]==$/.test(base64)
        : base64.endsWith('=') && !/[AEIMQUYcgkosw048]=$/.test(base64))) {
    throw failure('INVALID_BASE64')
  }
  return 'base64:' + base64
}

function createUsbIsp(native, onEvent) {
  let initialized = false
  let running = null
  let closing = null
  let progress = null
  let logEnabled = true
  let generation = 0

  function receive(json) {
    let event
    try { event = JSON.parse(json) } catch (_) { return }
    if (!event || typeof event.type !== 'string') return
    if (event.type === 'log' && !logEnabled) return
    if (event.type === 'progress') notify(progress, { ...event })
    notify(onEvent, event)
  }

  function execute(action, initializing = false) {
    if (closing) return Promise.reject(failure('CLOSED'))
    if (running || (owner && owner !== api)) return Promise.reject(failure('BUSY'))
    if (!initializing && !initialized) return Promise.reject(failure('NOT_INITIALIZED'))
    owner = api
    // Reserve ownership before a synchronous bridge callback can re-enter.
    running = Promise.resolve().then(action).finally(() => {
      running = null
      progress = null
      if (!initialized) owner = null
    })
    return running
  }

  const api = {
    init({ debug = false } = {}) {
      return execute(async () => {
        if (initialized) return
        const current = ++generation
        const result = await invoke(native, 'initIsp', debug === true, json => {
          if (owner === api && generation === current) receive(json)
        })
        initialized = true
        return result
      }, true)
    },
    connect() { return execute(() => invoke(native, 'connectIsp')) },
    flash({ filePath, base64, autoReset = true, expectedSha256 = '', onProgress } = {}) {
      return execute(async () => {
        const source = sourceOf(filePath, base64)
        if (typeof autoReset !== 'boolean') throw failure('INVALID_RESET_OPTION')
        if (expectedSha256 !== '' && (typeof expectedSha256 !== 'string' ||
          !/^[a-f0-9]{64}$/i.test(expectedSha256))) throw failure('INVALID_SHA256')
        progress = onProgress
        return invoke(native, 'flashIsp', source, autoReset, expectedSha256)
      })
    },
    disconnect() { return execute(() => invoke(native, 'disconnectIsp')) },
    setLogEnabled(enabled) { logEnabled = enabled === true },
    getLogEnabled() { return logEnabled },
    destroy() {
      if (closing) return closing
      // Keep the original task promise intact for its caller.
      closing = Promise.resolve(running).catch(() => {}).then(async () => {
        if (initialized) await invoke(native, 'destroyIsp')
        generation++
        onEvent = null
        initialized = false
        if (owner === api) owner = null
      }).catch(error => {
        closing = null
        throw error
      })
      return closing
    }
  }
  return api
}

export { createUsbIsp }
