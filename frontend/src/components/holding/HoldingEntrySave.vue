<template>
  <AppGroup title="填写持仓" code="SAVE" meta="份额与成本价必填，其他自动带出">
    <template #icon>
      <span v-html="ICONS.wallet" />
    </template>

    <AppField label="已确认品种" description="名称与类型来自品种注册表，不可在此修改">
      <div class="app-picked">
        <b>{{ picked.varietyName }}</b>
        <span class="app-picked__meta">{{ picked.varietyKey }}</span>
        <span v-if="latestLabel" class="app-picked__meta">{{ latestLabel }}</span>
      </div>
    </AppField>

    <AppField label="买入份额" description="必须为正数" :error="formError">
      <AppInput
        :model-value="shares"
        :numeric="true"
        :invalid="Boolean(formError)"
        inputmode="decimal"
        placeholder="1000"
        @update:model-value="emit('update-shares', $event)"
      />
      <span class="app-unit">份</span>
    </AppField>

    <AppField label="买入成本价" description="单位净值或成交价，为 0 无法计算盈亏">
      <AppInput
        :model-value="costPrice"
        :numeric="true"
        inputmode="decimal"
        placeholder="1.5000"
        @update:model-value="emit('update-cost-price', $event)"
      />
      <span class="app-unit">元/份</span>
    </AppField>

    <AppField label="建仓日期" description="留空默认今天">
      <input
        :value="openDate"
        type="date"
        class="app-input app-date"
        @input="emit('update-open-date', ($event.target as HTMLInputElement).value)"
      />
    </AppField>

    <div class="app-actions">
      <AppButton
        variant="primary"
        size="lg"
        :saving="saving"
        :disabled="saving"
        @click="emit('save')"
      >
        {{ saving ? '保存中…' : '保存持仓' }}
      </AppButton>
      <AppButton size="lg" @click="emit('reset')">重新选代码</AppButton>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 填写首次建仓的份额、成本价与建仓日期 */
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import { ICONS } from './holdingIcons'
import type { HoldingPicked } from './holdingTypes'

defineProps<{
  picked: HoldingPicked
  latestLabel: string
  shares: string
  costPrice: string
  openDate: string
  saving: boolean
  formError: string
}>()

const emit = defineEmits<{
  (event: 'update-shares', value: string): void
  (event: 'update-cost-price', value: string): void
  (event: 'update-open-date', value: string): void
  (event: 'save'): void
  (event: 'reset'): void
}>()
</script>

<style scoped src="./holding-entry.css"></style>
