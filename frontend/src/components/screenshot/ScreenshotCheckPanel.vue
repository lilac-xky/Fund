<template>
  <ScreenshotUploadGroup :checker="checker" />
  <ScreenshotListGroup :checker="checker" />
  <ScreenshotCompareGroup :checker="checker" />
</template>

<script setup lang="ts">
/** 截图核对区：并排展示上传留存、已留存列表与核对表 */
import ScreenshotCompareGroup from './ScreenshotCompareGroup.vue'
import ScreenshotListGroup from './ScreenshotListGroup.vue'
import ScreenshotUploadGroup from './ScreenshotUploadGroup.vue'
import type { ScreenshotCheckState } from '@/composables/screenshot/useScreenshotCheck'

defineProps<{
  /** 截图核对状态与操作 */
  checker: ScreenshotCheckState
}>()
</script>
