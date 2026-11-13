import { LIQUID_IMPACT } from './liquidGeometry'
import type { Theme } from '../composables/usePreferences'

export interface ThemeSound {
  begin: (theme: Theme) => void
  update: (progress: number) => void
  finish: () => void
  stop: () => void
  feedback: (theme: Theme) => boolean
}

/** 一个懒初始化 AudioContext；动画和试听复用同一输出与音源清理路径。 */
export function createThemeSound() {
  let context: AudioContext | undefined
  let master: GainNode | undefined
  let noise: AudioBuffer | undefined
  let volume = 0
  let theme: Theme = 'light'
  let flowing: GainNode | undefined
  let impacted = false
  let active = false
  const voices = new Map<AudioScheduledSourceNode, AudioNode[]>()

  function stop() {
    active = false
    flowing = undefined
    for (const [source, nodes] of voices) {
      source.onended = null
      try { source.stop() } catch { /* 已结束的短音无需再次停止。 */ }
      source.disconnect()
      nodes.forEach(node => node.disconnect())
    }
    voices.clear()
  }

  function unlock() {
    if (!volume || document.hidden) return false
    try {
      if (!context) {
        if (!window.AudioContext) return false
        context = new AudioContext()
        master = context.createGain()
        master.gain.value = volume
        master.connect(context.destination)
        noise = context.createBuffer(1, context.sampleRate, context.sampleRate)
        const samples = noise.getChannelData(0)
        for (let index = 0; index < samples.length; index++) samples[index] = Math.random() * 2 - 1
      }
      if (context.state === 'suspended') void context.resume().catch(stop)
      return context.state !== 'closed'
    } catch { stop(); return false }
  }

  function track(source: AudioScheduledSourceNode, nodes: AudioNode[]) {
    voices.set(source, nodes)
    source.onended = () => {
      source.disconnect()
      nodes.forEach(node => node.disconnect())
      voices.delete(source)
    }
  }

  function bubble(at: number, ending = false) {
    const oscillator = context!.createOscillator()
    const gain = context!.createGain()
    const pitch = theme === 'dark' ? 350 : 650
    const duration = ending ? 0.16 : 0.12
    oscillator.frequency.setValueAtTime(pitch * (ending ? 0.85 : 1.25), at)
    oscillator.frequency.exponentialRampToValueAtTime(pitch * (ending ? 1 : 0.45), at + duration)
    gain.gain.setValueAtTime(0, at)
    gain.gain.linearRampToValueAtTime(ending ? 0.035 : 0.065, at + 0.012)
    gain.gain.exponentialRampToValueAtTime(0.0001, at + duration)
    oscillator.connect(gain).connect(master!)
    track(oscillator, [gain])
    oscillator.start(at)
    oscillator.stop(at + duration + 0.02)
  }

  function water(at: number, continuous = false) {
    const source = context!.createBufferSource()
    const filter = context!.createBiquadFilter()
    const gain = context!.createGain()
    source.buffer = noise!
    source.loop = continuous
    filter.type = 'bandpass'
    filter.frequency.value = theme === 'dark' ? 480 : 850
    filter.Q.value = 0.65
    gain.gain.setValueAtTime(0, at)
    gain.gain.linearRampToValueAtTime(continuous ? 0.025 : 0.09, at + 0.045)
    if (!continuous) gain.gain.exponentialRampToValueAtTime(0.0001, at + 0.24)
    source.connect(filter).connect(gain).connect(master!)
    track(source, [filter, gain])
    source.start(at)
    if (!continuous) source.stop(at + 0.27)
    return gain
  }

  function begin(next: Theme) {
    stop()
    theme = next
    if (!unlock()) return
    try { active = true; impacted = false; bubble(context!.currentTime) }
    catch { stop() }
  }

  function update(progress: number) {
    if (!active) return
    try {
      if (!impacted && progress >= LIQUID_IMPACT) {
        impacted = true
        water(context!.currentTime)
        flowing = water(context!.currentTime, true)
      }
      if (flowing) flowing.gain.setTargetAtTime((0.022 + Math.sin(progress * 17) * 0.006) * Math.min(1, (1 - progress) * 8), context!.currentTime, 0.045)
    } catch { stop() }
  }

  function finish() {
    const wasActive = active
    stop()
    if (wasActive && volume && !document.hidden) {
      try { bubble(context!.currentTime, true) } catch { stop() }
    }
  }

  function feedback(next: Theme) {
    stop()
    theme = next
    if (!unlock()) return false
    try { bubble(context!.currentTime, true); return true } catch { stop(); return false }
  }

  function preview(next: Theme) {
    stop()
    theme = next
    if (!unlock()) return false
    try {
      const now = context!.currentTime
      bubble(now)
      water(now + 0.13)
      bubble(now + 0.4, true)
      return true
    } catch { stop(); return false }
  }

  function setVolume(next: number) {
    volume = Math.max(0, Math.min(1, next))
    if (!volume) stop()
    if (context && master) master.gain.setTargetAtTime(volume, context.currentTime, 0.025)
  }

  function dispose() {
    stop()
    if (context) void context.close().catch(() => {})
    context = undefined
    master = undefined
    noise = undefined
  }

  return { begin, update, finish, stop, feedback, preview, setVolume, dispose }
}
