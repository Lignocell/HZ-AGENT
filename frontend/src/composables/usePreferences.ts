import { reactive, watch } from 'vue'

const defaults = { enterToSend: true, autoScroll: true, fontSize: 'standard' as 'standard' | 'large' }
function readPreferences() {
  try {
    const stored = JSON.parse(localStorage.getItem('hz-agent.preferences') || '{}')
    return {
      enterToSend: typeof stored.enterToSend === 'boolean' ? stored.enterToSend : defaults.enterToSend,
      autoScroll: typeof stored.autoScroll === 'boolean' ? stored.autoScroll : defaults.autoScroll,
      fontSize: stored.fontSize === 'large' ? 'large' as const : 'standard' as const,
    }
  } catch { return { ...defaults } }
}

export const preferences = reactive(readPreferences())
watch(preferences, value => {
  try { localStorage.setItem('hz-agent.preferences', JSON.stringify(value)) } catch { /* 浏览器禁用存储时，偏好仍在本次打开中有效。 */ }
})
