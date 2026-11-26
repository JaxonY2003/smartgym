import { computed, onBeforeUnmount, ref } from 'vue'

type TimerState = 'idle' | 'running' | 'paused' | 'finished'

export function useRestTimer() {
  const state = ref<TimerState>('idle')
  const label = ref('')
  const remainingMs = ref(0)
  const seconds = computed(() => Math.ceil(remainingMs.value / 1000))
  let deadline = 0
  let intervalId: number | undefined

  function stopTicking() {
    if (intervalId !== undefined) {
      window.clearInterval(intervalId)
      intervalId = undefined
    }
    document.removeEventListener('visibilitychange', sync)
  }

  function sync() {
    if (state.value !== 'running') return
    remainingMs.value = Math.max(0, deadline - Date.now())
    if (remainingMs.value === 0) {
      state.value = 'finished'
      stopTicking()
    }
  }

  function run() {
    stopTicking()
    deadline = Date.now() + remainingMs.value
    state.value = 'running'
    document.addEventListener('visibilitychange', sync)
    intervalId = window.setInterval(sync, 200)
    sync()
  }

  function start(durationSeconds: number, exerciseName: string) {
    if (!Number.isSafeInteger(durationSeconds) || durationSeconds <= 0) return
    label.value = exerciseName
    remainingMs.value = durationSeconds * 1000
    run()
  }

  function pause() {
    if (state.value !== 'running') return
    sync()
    if (state.value !== 'running') return
    state.value = 'paused'
    stopTicking()
  }

  function resume() {
    if (state.value === 'paused') run()
  }

  function reset() {
    stopTicking()
    deadline = 0
    remainingMs.value = 0
    label.value = ''
    state.value = 'idle'
  }

  onBeforeUnmount(stopTicking)

  return { state, label, seconds, start, pause, resume, reset }
}
