<template>
  <AppAsideBlock title="今天怎么看">
    <div class="app-mood">
      <span class="app-mood__v">{{ marketMood }}</span>
      <p>{{ moodHint }}</p>
    </div>
  </AppAsideBlock>
</template>

<script setup lang="ts">
/** 右栏冷暖区：展示整体冷暖结论与按宽基指数给出的一句话解释 */
import AppAsideBlock from '@/layout/AppAsideBlock.vue'

defineProps<{
  /** 整体冷暖结论 */
  marketMood: string
  /** 冷暖的一句话解释 */
  moodHint: string
}>()
</script>

<style scoped>
.app-mood {
  padding: 13px;
  border-radius: 10px;
  background: var(--s2);
}

.app-mood__v {
  display: block;
  font-variant-numeric: tabular-nums;
  font-size: 16px;
  font-weight: 650;
  letter-spacing: -0.02em;
  color: var(--t1);
}

.app-mood p {
  margin-top: 6px;
  font-size: 11px;
  line-height: 1.65;
  color: var(--t3);
}
</style>
