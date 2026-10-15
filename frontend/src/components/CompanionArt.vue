<script setup lang="ts">
withDefaults(defineProps<{ variant?: 'sun' | 'still-life' }>(), { variant: 'sun' })
</script>

<template>
  <svg v-if="variant === 'sun'" viewBox="0 0 100 100" fill="none" aria-hidden="true" class="companion-sun">
    <path d="M49 30c12-1 21 8 21 20S61 71 49 69 29 62 30 49s8-19 19-19Z" fill="currentColor" opacity=".11" />
    <g stroke="currentColor" stroke-width="3.4" stroke-linecap="round">
      <path d="m48 10 1 11m18-7-5 11m19 1-10 7m19 14-13 1m9 20-12-6M69 84l-7-11m-13 18 1-13m-20 7 7-12m-24-4 12-7M8 48l13 1m-8-23 12 8m7-21 5 12" />
      <path d="M49 31c11-1 20 8 20 19S61 70 49 69 30 61 31 49s8-18 18-18Z" stroke-width="2.2" />
    </g>
  </svg>
  <svg v-else viewBox="0 0 280 210" fill="none" aria-hidden="true" class="companion-still-life">
    <ellipse cx="140" cy="188" rx="105" ry="10" fill="currentColor" opacity=".06" />
    <path d="m34 169 121-7 30 18-120 10-31-21Z" fill="var(--art-sand)" stroke="currentColor" stroke-width="1.3" stroke-linejoin="round" />
    <path d="m34 157 121-7 30 18-120 10-31-21Z" fill="var(--art-paper)" stroke="currentColor" stroke-width="1.3" stroke-linejoin="round" />
    <path d="m66 167 80-5m-72 11 74-5m-103-6 21 12" stroke="currentColor" opacity=".35" />
    <path d="M170 125h59l-7 55c-13 10-32 9-46-1l-6-54Z" fill="var(--art-clay)" fill-opacity=".75" stroke="currentColor" stroke-width="1.6" />
    <path d="M228 135c27-5 30 31-4 27m-50-35c16 7 36 7 52 0" stroke="currentColor" stroke-width="1.6" />
    <path d="M201 124c4-24-5-44-17-65m19 45c6-27 17-46 33-59" stroke="var(--art-sage)" stroke-width="1.8" stroke-linecap="round" />
    <path d="M194 82c-21 1-30-12-29-28 16 1 25 13 29 28Zm10 4c-1-24 9-37 26-40 1 18-10 31-26 40Zm-2 22c-20-2-27-13-27-24 15-1 23 10 27 24Zm17-37c-1-22 7-34 23-37 2 14-5 29-23 37Z" fill="var(--art-sage)" fill-opacity=".32" stroke="var(--art-sage)" stroke-width="1.2" />
    <path d="m92 49 2-12m-21 22-10-5m44 10 12 1m-20 25 5 11m-32-17-8 10" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
    <path d="M98 67c5 15-19 24-24 9-4-15 18-23 24-9Z" stroke="currentColor" stroke-width="1.7" />
    <path d="M71 125c11-10 24-12 38-8" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-dasharray="2 5" />
  </svg>
</template>
