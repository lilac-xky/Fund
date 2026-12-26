<template>
  <AppGroup title="上传截图" code="UPLOAD" meta="png / jpg / webp，≤ 10MB">
    <template #icon>
      <span v-html="ICONS.upload" />
    </template>
    <div class="app-upload">
      <input
        ref="fileInput"
        type="file"
        accept="image/png,image/jpeg,image/webp"
        class="app-upload__input"
        @change="onPick"
      />
      <AppButton :disabled="uploading" @click="fileInput?.click()">
        {{ uploading ? '上传中…' : '选择图片' }}
      </AppButton>
      <span v-if="pickedName" class="app-upload__name">{{ pickedName }}</span>
    </div>
    <p v-if="uploadError" class="app-upload__error">{{ uploadError }}</p>
    <p v-else class="app-hint">选图后立刻上传留存，文件名按上传时间生成；原图不改写、不压缩。</p>
  </AppGroup>
</template>

<script setup lang="ts">
/** 上传截图：本地校验扩展名与大小后立刻留存 */
import { ref } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { ICONS } from './icons'
import type { ScreenshotCheckState } from '@/composables/screenshot/useScreenshotCheck'

const props = defineProps<{
  /** 截图核对状态与操作 */
  checker: ScreenshotCheckState
}>()

const { uploading, pickedName, uploadError, onPick } = props.checker

/** 隐藏的图片文件输入框 */
const fileInput = ref<HTMLInputElement | null>(null)
</script>

<style scoped>
.app-upload {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.app-upload__input {
  display: none;
}

.app-upload__name {
  font-size: 12px;
  color: var(--t3);
}

.app-upload__error {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--up);
}
</style>
