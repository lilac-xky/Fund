<template>
  <AppGroup title="已留存" code="LIST" :meta="`${shots.length} 张`">
    <template #icon>
      <span v-html="ICONS.gallery" />
    </template>

    <div v-if="loading" class="app-loading">正在读取截图列表…</div>
    <AppAlert v-else-if="loadError" kind="error">{{ loadError }}</AppAlert>
    <div v-else-if="!shots.length" class="app-listempty">
      还没有截图。点上面的「选择图片」传一张，就能在这里对照。
    </div>

    <div v-else class="app-shots">
      <button
        v-for="shot in shots"
        :key="shot.fileName"
        type="button"
        class="app-shots__item"
        :class="{ 'app-shots__item--on': shot.fileName === current?.fileName }"
        @click="select(shot)"
      >
        <b>{{ shot.fileName }}</b>
        <span>{{ sizeText(shot.size) }} · {{ shortTime(shot.uploadedAt) }}</span>
      </button>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 已留存截图列表：加载态、错误态与点选切换 */
import AppAlert from '@/ui/AppAlert.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { shortTime } from '@/utils/format'
import { sizeText } from '@/composables/screenshot/shared'
import { ICONS } from './icons'
import type { ScreenshotCheckState } from '@/composables/screenshot/useScreenshotCheck'

const props = defineProps<{
  /** 截图核对状态与操作 */
  checker: ScreenshotCheckState
}>()

const { loading, loadError, shots, current, select } = props.checker
</script>

<style scoped>
.app-shots {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.app-shots__item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 10px;
  border: 1px solid var(--hair);
  border-radius: 8px;
  background: transparent;
  text-align: left;
  cursor: pointer;
  font-size: 12.5px;
  color: var(--t2);
}

.app-shots__item--on {
  border-color: var(--acc-line);
  background: var(--acc-soft);
}
</style>
