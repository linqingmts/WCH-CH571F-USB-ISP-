import test from 'node:test'
import assert from 'node:assert/strict'
import { createUsbIsp } from '../usbIsp.mjs'

function port() {
  const calls = []
  return {
    calls,
    initIsp(debug, events, done) { this.events = events; done('{"ok":true}') },
    flashIsp(...args) {
      const done = args.pop()
      calls.push(args)
      done('{"ok":true,"verified":true}')
    },
    destroyIsp(done) { done('{"ok":true}') }
  }
}

test('source encoding, digest and reset option reach the port unchanged', async t => {
  const native = port()
  const isp = createUsbIsp(native)
  t.after(() => isp.destroy())
  await isp.init()
  const expectedSha256 = 'ab'.repeat(32)
  for (const size of [1, 2, 3, 196608]) {
    const base64 = Buffer.alloc(size, 255).toString('base64')
    await isp.flash({ base64, expectedSha256, autoReset: false })
    assert.deepEqual(native.calls.pop(), ['base64:' + base64, false, expectedSha256])
  }
  for (const filePath of ['content://files/1', '/private/firmware.bin']) {
    await isp.flash({ filePath })
    assert.deepEqual(native.calls.pop(), [filePath, true, ''])
  }
})

test('invalid inputs never reach the native flash port', async t => {
  const native = port()
  const isp = createUsbIsp(native)
  t.after(() => isp.destroy())
  await isp.init()
  for (const input of [{}, { filePath: '/x', base64: 'AA==' }]) {
    await assert.rejects(isp.flash(input), { code: 'INVALID_SOURCE' })
  }
  for (const base64 of [null, '', 'AA', 'AB==', 'AAB=', 'A===', 'aA=/', 'AA==\n', 'A'.repeat(262148)]) {
    await assert.rejects(isp.flash({ base64 }), { code: 'INVALID_BASE64' })
  }
  await assert.rejects(isp.flash({ filePath: 'base64:AA==' }), { code: 'INVALID_PATH' })
  await assert.rejects(isp.flash({ base64: 'AA==', expectedSha256: 'abc' }), { code: 'INVALID_SHA256' })
  assert.equal(native.calls.length, 0)
})

test('single owner, error propagation, progress isolation and shutdown', async () => {
  const native = port()
  let finish
  native.flashIsp = (...args) => { finish = args.pop() }
  const events = []
  const isp = createUsbIsp(native, e => events.push(e))
  await isp.init()
  const second = createUsbIsp(native)
  await assert.rejects(second.init(), { code: 'BUSY' })
  const task = isp.flash({ base64: 'AA==', onProgress() { throw Error('observer') } })
  await assert.rejects(isp.flash({ base64: 'AA==' }), { code: 'BUSY' })
  native.events('{"type":"progress"}')
  const close = isp.destroy()
  finish('{"ok":false,"code":"VERIFY_FAILED","message":"failed"}')
  await assert.rejects(task, { code: 'VERIFY_FAILED' })
  await close
  native.events('{"type":"log"}')
  assert.deepEqual(events, [{ type: 'progress' }])
  await second.init()
  await second.destroy()
})
