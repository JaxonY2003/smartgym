/** 排空真实异步链，定时器由下方的手动时钟控制。 */
export async function flushAsync() {
  for (let index = 0; index < 30; index++) await Promise.resolve()
}

export function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

export function manualScheduler() {
  let time = 0, nextId = 0
  const timers = new Map()
  const scheduler = {
    now: () => time,
    setTimeout(callback, delayMs) {
      const id = ++nextId
      timers.set(id, { callback, due: time + delayMs })
      return id
    },
    clearTimeout: (id) => timers.delete(id),
  }
  async function advance(ms) {
    await flushAsync()
    const target = time + ms
    while (true) {
      const entry = [...timers.entries()]
        .filter(([, timer]) => timer.due <= target)
        .sort((a, b) => a[1].due - b[1].due || a[0] - b[0])[0]
      if (!entry) break
      time = entry[1].due
      timers.delete(entry[0])
      entry[1].callback()
      await flushAsync()
    }
    time = target
    await flushAsync()
  }
  return { scheduler, advance, pending: () => timers.size }
}
