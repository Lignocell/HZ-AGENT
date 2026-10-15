import { reactive, watch } from 'vue'

const defaults = { enterToSend: true, autoScroll: true, fontSize: 'standard' as 'standard' | 'large', theme: 'light' as 'light' | 'dark', ambientMotion: true }
function readPreferences() {
  try {
    const stored = JSON.parse(localStorage.getItem('hz-agent.preferences') || '{}')
    return {
      enterToSend: typeof stored.enterToSend === 'boolean' ? stored.enterToSend : defaults.enterToSend,
      autoScroll: typeof stored.autoScroll === 'boolean' ? stored.autoScroll : defaults.autoScroll,
      fontSize: stored.fontSize === 'large' ? 'large' as const : 'standard' as const,
      theme: stored.theme === 'dark' ? 'dark' as const : 'light' as const,
      ambientMotion: typeof stored.ambientMotion === 'boolean' ? stored.ambientMotion : defaults.ambientMotion,
    }
  } catch { return { ...defaults } }
}

export const preferences = reactive(readPreferences())
watch(() => preferences.theme, theme => {
  document.documentElement.dataset.theme = theme
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', theme === 'dark' ? '#191917' : '#f5f4ed')
}, { immediate: true })
watch(preferences, value => {
  try { localStorage.setItem('hz-agent.preferences', JSON.stringify(value)) } catch { /* 浏览器禁用存储时，偏好仍在本次打开中有效。 */ }
})
