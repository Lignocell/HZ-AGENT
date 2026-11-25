<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { preferences, type Theme } from '../composables/usePreferences'
import { api, errorText, missingEndpoint } from '../services/api'
import AppIcon from './AppIcon.vue'
import AppDialog from './AppDialog.vue'
import CompanionArt from './CompanionArt.vue'

const emit = defineEmits<{
  notify: [message: string, kind?: 'info' | 'error' | 'success']
  theme: [theme: Theme]
  previewSound: []
}>()

const autoExtraction = ref(false)
const connected = ref(false)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const rebuildDialog = ref(false)

async function load() {
  loading.value = true
  try {
    const result = await api.settings()
    autoExtraction.value = result.autoExtraction
    connected.value = true
    error.value = ''
  } catch (cause) {
    connected.value = false
    error.value = missingEndpoint(cause) ? '服务端设置接口尚未接入，当前抽取开关状态未知。' : errorText(cause)
  } finally { loading.value = false }
}

async function toggleExtraction() {
  busy.value = true
  try {
    const result = await api.setAutoExtraction(!autoExtraction.value)
    autoExtraction.value = result.autoExtraction
    emit('notify', result.autoExtraction ? '已启用自动记忆抽取。' : '已关闭自动记忆抽取。', 'success')
  } catch (cause) { emit('notify', errorText(cause), 'error') }
  finally { busy.value = false }
}

async function rebuild() {
  busy.value = true
  try {
    const result = await api.rebuildIndex()
    rebuildDialog.value = false
    emit('notify', `索引重建任务已提交（#${result.taskId}），尚不代表重建完成。`, 'success')
  } catch (cause) {
    emit('notify', missingEndpoint(cause) ? '索引重建接口尚未接入。' : errorText(cause), 'error')
  } finally { busy.value = false }
}

onMounted(load)
</script>

<template>
  <section class="page-workspace settings-workspace">
    <header class="page-heading">
      <div>
        <p class="eyebrow">MAKE YOURSELF AT HOME</p>
        <h1>把这里，调成你的习惯。</h1>
        <p>少一点打扰，多一点自在。让这个空间以你喜欢的方式运行。</p>
      </div>
    </header>

    <div class="settings-layout">
      <div class="settings-main">
        <section class="settings-card appearance-card">
          <header>
            <AppIcon name="sun" :size="20" />
            <div>
              <h2>空间氛围</h2>
              <p>纸张的温度，和一点缓慢流动的光。</p>
            </div>
          </header>

          <div class="theme-options">
            <button
              class="theme-option"
              data-theme-choice="light"
              :class="{ active: preferences.theme === 'light' }"
              :aria-pressed="preferences.theme === 'light'"
              @click="emit('theme', 'light')"
            >
              <span class="theme-swatch paper"><i></i><i></i><i></i></span>
              <span><strong>暖纸</strong><small>羊皮纸 · 赤陶</small></span>
              <AppIcon class="theme-selected-mark" name="check" :size="17" />
            </button>

            <button
              class="theme-option"
              data-theme-choice="dark"
              :class="{ active: preferences.theme === 'dark' }"
              :aria-pressed="preferences.theme === 'dark'"
              @click="emit('theme', 'dark')"
            >
              <span class="theme-swatch night"><i></i><i></i><i></i></span>
              <span><strong>夜读</strong><small>暖炭黑 · 柔光</small></span>
              <AppIcon class="theme-selected-mark" name="check" :size="17" />
            </button>
          </div>

          <p class="appearance-hint">此处切换立即生效；点击右上角主题按钮可体验流动过渡特效。</p>

          <div class="setting-row">
            <div>
              <strong>流动背景</strong>
              <p>柔和光影以约半分钟一次的速度缓慢漂移，关闭后停在当前位置。系统开启“减少动态效果”时不播放。</p>
            </div>
            <button
              class="toggle"
              :class="{ on: preferences.ambientMotion }"
              role="switch"
              :aria-checked="preferences.ambientMotion"
              aria-label="流动背景"
              @click="preferences.ambientMotion = !preferences.ambientMotion"
            >
              <span></span>
            </button>
          </div>

          <div class="setting-row">
            <div>
              <strong>主题切换音效</strong>
              <p>轻柔的滴落与流水声，默认关闭，只在切换时响起。</p>
            </div>
            <button
              class="toggle"
              :class="{ on: preferences.themeSound }"
              role="switch"
              :aria-checked="preferences.themeSound"
              aria-label="主题切换音效"
              @click="preferences.themeSound = !preferences.themeSound"
            >
              <span></span>
            </button>
          </div>

          <div class="sound-volume">
            <label>
              音量
              <input
                type="range"
                min="0"
                max="100"
                step="1"
                aria-label="主题音效音量"
                :value="Math.round(preferences.soundVolume * 100)"
                :disabled="!preferences.themeSound"
                @input="preferences.soundVolume = Number(($event.target as HTMLInputElement).value) / 100"
              />
              <output>{{ Math.round(preferences.soundVolume * 100) }}%</output>
            </label>
            <button
              class="button secondary small"
              :disabled="!preferences.themeSound || preferences.soundVolume === 0"
              @click="emit('previewSound')"
            >
              <AppIcon name="spark" :size="14" />试听水声
            </button>
          </div>
        </section>

        <section class="settings-card">
          <header>
            <AppIcon name="chat" :size="20" />
            <div>
              <h2>聊天方式</h2>
              <p>这些偏好只保存在当前浏览器。回复默认跟随最新内容，上翻阅读时自动停止。</p>
            </div>
          </header>

          <div class="setting-row">
            <div>
              <strong>Enter 发送消息</strong>
              <p>关闭后，Enter 用于换行，点击发送按钮提交。</p>
            </div>
            <button
              class="toggle"
              :class="{ on: preferences.enterToSend }"
              role="switch"
              :aria-checked="preferences.enterToSend"
              aria-label="Enter 发送消息"
              @click="preferences.enterToSend = !preferences.enterToSend"
            >
              <span></span>
            </button>
          </div>

          <div class="setting-row">
            <div>
              <strong>阅读字号</strong>
              <p>为长一点的对话，找到舒服的大小。</p>
            </div>
            <div class="segmented">
              <button
                :class="{ active: preferences.fontSize === 'standard' }"
                :aria-pressed="preferences.fontSize === 'standard'"
                @click="preferences.fontSize = 'standard'"
              >
                标准
              </button>
              <button
                :class="{ active: preferences.fontSize === 'large' }"
                :aria-pressed="preferences.fontSize === 'large'"
                @click="preferences.fontSize = 'large'"
              >
                偏大
              </button>
            </div>
          </div>
        </section>

        <section class="settings-card">
          <header>
            <AppIcon name="memory" :size="20" />
            <div>
              <h2>记忆与学习</h2>
              <p>由你决定，哪些信息值得被留下。</p>
            </div>
            <button class="icon-button" :disabled="loading" aria-label="刷新抽取设置" @click="load">
              <AppIcon name="refresh" :size="16" />
            </button>
          </header>

          <div class="setting-row">
            <div>
              <strong>
                自动提取长期记忆
                <span v-if="!connected" class="small-tag">状态未知</span>
              </strong>
              <p>回复结束后，整理你明确提到的个人信息、偏好与重要经历。关闭后暂停自动记录，已开始的一次可能继续完成；已有记忆和手动添加不受影响。</p>
            </div>
            <button
              class="toggle"
              :class="{ on: connected && autoExtraction }"
              :disabled="!connected || loading || busy"
              role="switch"
              :aria-checked="connected && autoExtraction"
              aria-label="自动提取长期记忆"
              @click="toggleExtraction"
            >
              <span></span>
            </button>
          </div>

          <p v-if="error" class="setting-inline-note">
            <AppIcon name="info" :size="14" />{{ error }}
          </p>

          <div class="setting-row">
            <div>
              <strong>重建语义索引</strong>
              <p>从有效记忆重新建立索引，不修改权威记忆数据。</p>
            </div>
            <button class="button secondary small" @click="rebuildDialog = true">重建索引</button>
          </div>
        </section>

        <section class="settings-card">
          <header>
            <AppIcon name="shield" :size="20" />
            <div>
              <h2>数据与使用边界</h2>
              <p>知道数据在哪里，也知道系统能做什么。</p>
            </div>
          </header>

          <div class="setting-text">
            <p>保存会话与记忆以服务端数据库为准，临时对话仅在本次打开中可见。浏览器本地存储只保存界面偏好，不保存对话正文。</p>
            <p>完整个人数据导出与备份需要后端提供导出方法。当前前端没有把“已加载的部分历史”冒充完整备份。</p>
            <p>语音、移动端后台唤醒与远程访问属于后续版本。当前版本专注文字对话、会话管理和可控记忆。</p>
          </div>
        </section>
      </div>

      <aside class="settings-aside">
        <CompanionArt variant="still-life" />
        <p class="eyebrow">BUILT TO STAY WITH YOU</p>
        <h3>一个慢慢<br />了解你的空间。</h3>
        <p>不是每件事都需要被记住，<br />但每段对话都值得被认真对待。</p>
        <div class="version-pill">HZ Agent · V1.0</div>
      </aside>
    </div>

    <AppDialog v-if="rebuildDialog" title="重新整理语义索引？" :busy="busy" @close="rebuildDialog = false">
      <div class="dialog-form">
        <p class="dialog-description">
          重建任务将读取当前有效记忆。重建期间语义召回可能暂停，核心对话仍应能够降级运行。是否接受任务由服务端决定。
        </p>
        <footer class="dialog-actions">
          <button class="button secondary" :disabled="busy" @click="rebuildDialog = false">取消</button>
          <button class="button primary" :disabled="busy" @click="rebuild">
            {{ busy ? '提交中…' : '提交重建任务' }}
          </button>
        </footer>
      </div>
    </AppDialog>
  </section>
</template>
