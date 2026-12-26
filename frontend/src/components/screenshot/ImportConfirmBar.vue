<template>
  <div class="app-actions">
    <AppButton
      variant="primary"
      size="lg"
      :disabled="!selectedSeqs.length || submitting"
      @click="onSubmit"
    >
      {{ submitting ? '提交中…' : `确认导入 ${selectedSeqs.length} 条` }}
    </AppButton>
    <AppButton size="lg" :disabled="pullingNav" @click="pullSelectedNetWorth">
      {{ pullingNav ? '补拉中…' : '补拉所选基金的净值' }}
    </AppButton>
    <label class="app-check">
      <input v-model="replaceManual" type="checkbox" />
      <span>以账单为准（先删掉所选基金的手工录入）</span>
    </label>
    <span v-if="submitNote" class="app-order__reason">{{ submitNote }}</span>
  </div>
</template>

<script setup lang="ts">
/** 导入确认操作栏：提交勾选行、补拉选中基金净值与替换手工录入选项 */
import AppButton from '@/ui/AppButton.vue'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const {
  selectedSeqs,
  submitting,
  onSubmit,
  pullingNav,
  pullSelectedNetWorth,
  replaceManual,
  submitNote,
} = props.bill
</script>

<style scoped>
/* 筛选与补录行里的标签块，带上控件边框 */
.app-check {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--t3);
}

.app-order__reason {
  margin: 5px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--t3);
}

@media (max-width: 720px) {
  .app-check {
    flex: 1 1 100%;
  }
}
</style>
