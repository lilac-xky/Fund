<template>
  <!-- 账单导入：识别结果逐条可改，确认后才写库 -->
  <AppGroup title="导入账单" code="IMPORT" meta="支付宝导出的交易记录明细，CSV 或 TXT">
    <template #icon>
      <span v-html="ICONS.import" />
    </template>
    <div class="app-upload">
      <input
        ref="billInput"
        type="file"
        accept=".csv,.txt,text/csv,text/plain"
        class="app-upload__input"
        :disabled="submitting"
        @change="onPickBill"
      />
      <AppButton :disabled="importing || submitting" @click="openBillPicker">
        {{ importing ? '识别中…' : '选择账单文件' }}
      </AppButton>
      <span v-if="billName" class="app-upload__name">{{ billName }}</span>
    </div>
    <p v-if="importError" class="app-upload__error">{{ importError }}</p>
    <p v-else class="app-hint">
      支付宝网页版 → 交易记录 → 选日期范围 → 下载，拿到「账单明细」那个文件即可。
      识别只读不写，确认前不会改动任何持仓。
    </p>
  </AppGroup>

  <PendingOrdersPanel v-if="orders.length" :bill="bill" @pick-bill="openBillPicker" />
  <IdentityPendingPanel v-if="pendingIdentities.length" :bill="bill" />
  <ReinvestPanel />
</template>

<script setup lang="ts">
/** 账单导入区：上传识别入口，下接待确认、身份确认与红利再投 */
import { ref } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import IdentityPendingPanel from './IdentityPendingPanel.vue'
import PendingOrdersPanel from './PendingOrdersPanel.vue'
import ReinvestPanel from './ReinvestPanel.vue'
import { ICONS } from './icons'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const { billName, importing, submitting, importError, orders, pendingIdentities, onPickBill } =
  props.bill

/** 隐藏的账单文件输入框，两个上传入口共用 */
const billInput = ref<HTMLInputElement | null>(null)

/** 打开账单文件选择 */
function openBillPicker(): void {
  if (importing.value || submitting.value) {
    return
  }
  billInput.value?.click()
}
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
