<template>
  <div class="app-order__pick">
    <span>赎回费（元）</span>
    <input
      class="app-date"
      type="number"
      step="0.01"
      min="0"
      :value="feeOf(row)"
      @input="onInput"
    />
    <span class="app-order__reason">转出按 {{ transferOutOf(row) }} 元记账</span>
  </div>
</template>

<script setup lang="ts">
/** 转换赎回费调整：补填手续费并显示转出记账金额 */
import { feeOf, transferOutOf } from '@/composables/screenshot/billRules'

const props = defineProps<{
  /** 待确认的转换行 */
  row: API.AlipayImportRow
}>()

const emit = defineEmits<{ (event: 'change', value: string): void }>()

/** 只上报原始输入，合法性由统一的手续费规则判断 */
function onInput(event: Event): void {
  emit('change', (event.target as HTMLInputElement).value)
}
</script>

<style scoped>
.app-order__pick {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--t3);
}

.app-order__reason {
  margin: 5px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--t3);
}

.app-date {
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--hair);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font-size: 12px;
  font-family: inherit;
  width: 138px;
}

@media (max-width: 720px) {
  .app-date {
    flex: 1;
    max-width: none;
    width: auto;
  }
}
</style>
