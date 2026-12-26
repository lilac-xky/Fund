<template>
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog">
      <h3>加仓 {{ item.varietyName }}</h3>
      <p class="app-dialog__meta">
        当前持有 {{ fmt(item.totalShares) }} 份，加权成本 {{ fmt(item.avgCostPrice) }}。
        按支付宝订单补录：只填金额时，份额与成本价按当日净值自动折算。
      </p>
      <AppField label="买入日期" description="默认今天，补录时填实际成交日">
        <input
          :value="buyDate"
          type="date"
          class="app-input app-date"
          @input="buyDate = ($event.target as HTMLInputElement).value"
        />
      </AppField>
      <AppField
        label="买入金额"
        description="元，与份额二选一；填了金额按净值自动折算"
        :error="buyError"
      >
        <AppInput
          :model-value="buyAmount"
          :numeric="true"
          :invalid="Boolean(buyError)"
          inputmode="decimal"
          placeholder="10.00"
          @update:model-value="buyAmount = $event"
        />
        <span class="app-unit">元</span>
      </AppField>
      <AppField label="买入份额" description="与金额二选一；手填份额时金额只作参考">
        <AppInput
          :model-value="buyShares"
          :numeric="true"
          inputmode="decimal"
          placeholder="100"
          @update:model-value="buyShares = $event"
        />
        <span class="app-unit">份</span>
      </AppField>
      <AppField label="买入成本价" description="留空按当日净值带出">
        <AppInput
          :model-value="buyCostPrice"
          :numeric="true"
          inputmode="decimal"
          :placeholder="item.latestPrice != null ? String(item.latestPrice) : '1.5000'"
          @update:model-value="buyCostPrice = $event"
        />
        <span class="app-unit">元/份</span>
      </AppField>
      <div class="app-dialog__ops">
        <AppButton variant="primary" @click="onBuy">确认加仓</AppButton>
        <AppButton @click="emit('close')">取消</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 加仓弹层：按金额或份额补录买入，失败保留已填内容 */
import { ref } from 'vue'
import { buy as buyHolding } from '@/api/holdingController'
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

const buyShares = ref('')
const buyAmount = ref('')
const buyDate = ref(today())
const buyCostPrice = ref(props.item.latestPrice != null ? String(props.item.latestPrice) : '')
const buyError = ref('')

/** 提交加仓：金额与份额至少一项，成本价留空由后端按当日净值带出 */
async function onBuy(): Promise<void> {
  if (!props.item.varietyKey) {
    return
  }
  const sharesValue = buyShares.value.trim() === '' ? null : Number(buyShares.value)
  const amountValue = buyAmount.value.trim() === '' ? null : Number(buyAmount.value)
  if (sharesValue !== null && (!Number.isFinite(sharesValue) || sharesValue <= 0)) {
    buyError.value = '买入份额必须为正数'
    return
  }
  if (amountValue !== null && (!Number.isFinite(amountValue) || amountValue <= 0)) {
    buyError.value = '买入金额必须为正数'
    return
  }
  if (sharesValue === null && amountValue === null) {
    buyError.value = '买入金额与买入份额至少填一个'
    return
  }
  const costValue = buyCostPrice.value.trim() === '' ? null : Number(buyCostPrice.value)
  buyError.value = ''
  try {
    await buyHolding({
      varietyKey: props.item.varietyKey,
      ...(sharesValue !== null ? { shares: sharesValue } : {}),
      ...(amountValue !== null ? { amount: amountValue } : {}),
      ...(costValue !== null && Number.isFinite(costValue) ? { costPrice: costValue } : {}),
      ...(buyDate.value ? { openDate: buyDate.value } : {}),
    } as API.HoldingBuyRequest)
    ElMessage.success(`已加仓 ${props.item.varietyName}`)
    emit('close')
    emit('saved')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>

<style scoped src="./holding-entry.css"></style>
