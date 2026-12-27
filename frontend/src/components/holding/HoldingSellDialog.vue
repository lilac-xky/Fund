<template>
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog">
      <h3>卖出 {{ item.varietyName }}</h3>
      <p class="app-dialog__meta">
        当前持有 {{ fmt(item.totalShares) }} 份，按先进先出扣减，历史逐笔保留。
        补录早前的成交请改卖出日期，只会扣减建仓日不晚于该日的批次。
      </p>
      <AppField label="卖出份额" description="不超过当前持有合计" :error="sellError">
        <AppInput
          :model-value="sellShares"
          :numeric="true"
          :invalid="Boolean(sellError)"
          inputmode="decimal"
          @update:model-value="sellShares = $event"
        />
        <span class="app-unit">份</span>
      </AppField>
      <AppField label="卖出日期" description="默认今天，补录时填实际成交日">
        <input
          :value="sellDate"
          type="date"
          class="app-input app-date"
          @input="sellDate = ($event.target as HTMLInputElement).value"
        />
      </AppField>
      <AppField label="卖出净值" description="元/份，按支付宝订单填；留空按先进先出加权成本记账">
        <AppInput
          :model-value="sellUnitPrice"
          :numeric="true"
          inputmode="decimal"
          :placeholder="item.latestPrice != null ? String(item.latestPrice) : '1.5000'"
          @update:model-value="sellUnitPrice = $event"
        />
        <span class="app-unit">元/份</span>
      </AppField>
      <div class="app-dialog__ops">
        <AppButton variant="primary" :disabled="!sellShares" @click="onSell">确认卖出</AppButton>
        <AppButton @click="emit('close')">取消</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 卖出弹层：按先进先出扣减持有份额并保留逐笔历史 */
import { ref } from 'vue'
import { sell as sellHolding } from '@/api/holdingController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import AppInput from '@/ui/AppInput.vue'
import { fmt, today } from './holdingFormat'
import type { HoldingVarietyDisplay } from './holdingTypes'

const props = defineProps<{
  item: HoldingVarietyDisplay
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'saved'): void
}>()

const sellShares = ref('')
const sellDate = ref(today())
const sellUnitPrice = ref('')
const sellError = ref('')

/** 提交卖出，日期默认今天；填了净值按订单记账，留空按先进先出加权成本 */
async function onSell(): Promise<void> {
  if (!props.item.varietyKey) {
    return
  }
  const value = Number(sellShares.value)
  if (!Number.isFinite(value) || value <= 0) {
    sellError.value = '卖出份额必须为正数'
    return
  }
  sellError.value = ''
  const priceValue = sellUnitPrice.value.trim() === '' ? null : Number(sellUnitPrice.value)
  try {
    await sellHolding({
      varietyKey: props.item.varietyKey,
      shares: value,
      ...(sellDate.value ? { tradeDate: sellDate.value } : {}),
      ...(priceValue !== null && Number.isFinite(priceValue) && priceValue > 0
        ? { unitPrice: priceValue }
        : {}),
    } as API.HoldingSellRequest)
    ElMessage.success(`已卖出 ${props.item.varietyName} ${value} 份`)
    emit('close')
    emit('saved')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>

<style scoped src="./holding-entry.css"></style>
