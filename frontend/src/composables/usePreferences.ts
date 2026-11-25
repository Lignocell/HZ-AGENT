import { reactive, watch } from 'vue'

export type Theme = 'light' | 'dark'
const defaults = {
  enterToSend: true,
  fontSize: 'standard' as 'standard' | 'large',
  theme: 'light' as Theme,
  ambientMotion: true,
  themeSound: false,
  soundVolume: 0.3,
  sidebarCollapsed: false,
}

function readPreferences() {
  try {
    const stored = JSON.parse(localStorage.getItem('hz-agent.preferences') || '{}')
    return {
      enterToSend: typeof stored.enterToSend === 'boolean' ? stored.enterToSend : defaults.enterToSend,
      fontSize: stored.fontSize === 'large' ? 'large' as const : 'standard' as const,
      theme: stored.theme === 'dark' ? 'dark' as const : 'light' as const,
      ambientMotion: typeof stored.ambientMotion === 'boolean' ? stored.ambientMotion : defaults.ambientMotion,
      themeSound: typeof stored.themeSound === 'boolean' ? stored.themeSound : defaults.themeSound,
      soundVolume: typeof stored.soundVolume === 'number' && Number.isFinite(stored.soundVolume) ? Math.max(0, Math.min(1, stored.soundVolume)) : defaults.soundVolume,
      sidebarCollapsed: typeof stored.sidebarCollapsed === 'boolean' ? stored.sidebarCollapsed : defaults.sidebarCollapsed,
    }
  } catch { return { ...defaults } }
}

export const preferences = reactive(readPreferences())
watch(() => preferences.theme, theme => {
  document.documentElement.dataset.theme = theme
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', theme === 'dark' ? '#191917' : '#f5f4ed')
}, { immediate: true, flush: 'sync' })
watch(preferences, value => {
  try { localStorage.setItem('hz-agent.preferences', JSON.stringify(value)) } catch { /* 浏览器禁用存储时，偏好仍在本次打开中有效。 */ }
})
