<template>
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog app-dialog--wide">
      <h3>转换 {{ item.varietyName }}</h3>
      <p class="app-dialog__meta">
        一次提交同时完成转出与转入，任一步失败整笔回滚，不会出现「已卖未买」。
        转出按先进先出扣减，转入份额与成本价按实际成交填写。
      </p>
      <AppField label="转出份额" description="不超过当前持有合计" :error="convertError">
        <AppInput
          :model-value="convertShares"
          :numeric="true"
          :invalid="Boolean(convertError)"
          inputmode="decimal"
          :placeholder="fmt(item.totalShares)"
          @update:model-value="convertShares = $event"
        />
        <span class="app-unit">份</span>
      </AppField>
      <AppField label="转换日期" description="默认今天，补录时填实际确认日">
        <input
          :value="convertDate"
          type="date"
          class="app-input app-date"
          @input="convertDate = ($event.target as HTMLInputElement).value"
        />
      </AppField>
      <AppField label="转入基金" description="从当前持仓里选，不含转出这一只">
        <select
          class="app-input app-select"
          :value="convertTarget"
          @change="onConvertTargetChange(($event.target as HTMLSelectElement).value)"
        >
          <option value="">请选择转入基金</option>
          <option v-for="row in convertTargets" :key="row.varietyKey" :value="row.varietyKey">
            {{ row.varietyName }}（{{ row.varietyCode }}）
          </option>
        </select>
      </AppField>
      <AppField label="转入份额" description="按实际成交份额填写">
        <AppInput
          :model-value="convertToShares"
          :numeric="true"
          inputmode="decimal"
          placeholder="100"
          @update:model-value="convertToShares = $event"
        />
        <span class="app-unit">份</span>
      </AppField>
      <AppField label="转入成本价" description="转入基金的成交净值">
        <AppInput
          :model-value="convertToCost"
          :numeric="true"
          inputmode="decimal"
          placeholder="1.5000"
          @update:model-value="convertToCost = $event"
        />
        <span class="app-unit">元/份</span>
      </AppField>
      <div class="app-dialog__ops">
        <AppButton variant="primary" @click="onConvert">确认转换</AppButton>
        <AppButton @click="emit('close')">取消</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 转换弹层：同一事务提交转出与转入，失败时保留已填内容 */
import { computed, ref } from 'vue'
import { convert as convertHolding } from '@/api/holdingController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import AppInput from '@/ui/AppInput.vue'
import { fmt, today } from './holdingFormat'
import type { HoldingVarietyDisplay } from './holdingTypes'

const props = defineProps<{
  item: HoldingVarietyDisplay
  targets: HoldingVarietyDisplay[]
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'saved'): void
}>()

const convertShares = ref('')
const convertDate = ref(today())
const convertTarget = ref('')
const convertToShares = ref('')
const convertToCost = ref('')
const convertError = ref('')

/** 可转入的品种，供转换弹层选择 */
const convertTargets = computed(() =>
  props.targets.filter((item) => item.varietyKey !== props.item.varietyKey),
)

/** 选中转入品种时带出它的最新净值作为成本价默认值 */
function onConvertTargetChange(value: string): void {
  convertTarget.value = value
  const target = convertTargets.value.find((item) => item.varietyKey === value)
  convertToCost.value = target?.latestPrice != null ? String(target.latestPrice) : ''
}

/** 提交转换，后端同一事务内先卖出再买入 */
async function onConvert(): Promise<void> {
  const source = props.item
  if (!source?.varietyKey || !convertTarget.value) {
    convertError.value = '请选择要转入的基金'
    return
  }
  const outShares = Number(convertShares.value)
  const inShares = Number(convertToShares.value)
  const inCost = Number(convertToCost.value)
  if (!Number.isFinite(outShares) || outShares <= 0) {
    convertError.value = '转出份额必须为正数'
    return
  }
  if (source.totalShares != null && outShares > source.totalShares) {
    convertError.value = `转出份额超过当前持有 ${fmt(source.totalShares)} 份`
    return
  }
  if (!Number.isFinite(inShares) || inShares <= 0) {
    convertError.value = '转入份额必须为正数'
    return
  }
  if (!Number.isFinite(inCost) || inCost <= 0) {
    convertError.value = '转入成本价必须为正数'
    return
  }
  convertError.value = ''
  try {
    const result = await convertHolding({
      fromVarietyKey: source.varietyKey,
      toVarietyKey: convertTarget.value,
      shares: outShares,
      toShares: inShares,
      toCostPrice: inCost,
      ...(convertDate.value ? { openDate: convertDate.value } : {}),
    })
    ElMessage.success(result.data?.note ?? '转换已完成')
    emit('close')
    emit('saved')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>

<style scoped src="./holding-entry.css"></style>
