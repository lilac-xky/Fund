<template>
  <AppGroup
    title="按代码录入"
    code="ENTRY"
    :meta="degraded ? '行情降级，按全集结果展示' : ''"
    :meta-ok="!degraded"
  >
    <template #icon>
      <span v-html="ICONS.search" />
    </template>

    <AppField
      label="基金 / ETF 代码"
      description="6 位数字，如 110022、510300；输入后自动带出身份"
      :error="entryError"
    >
      <AppInput
        :model-value="code"
        :numeric="true"
        :invalid="Boolean(entryError)"
        inputmode="numeric"
        placeholder="000000"
        class="app-code"
        @update:model-value="emit('code-input', $event)"
        @enter="emit('lookup')"
      />
      <AppButton variant="primary" :disabled="code.length !== 6 || looking" @click="emit('lookup')">
        {{ looking ? '查询中…' : '带出身份' }}
      </AppButton>
    </AppField>

    <!-- 同码股票提示 -->
    <div v-if="stockHint" class="app-hintbar">
      同码存在股票「{{ stockHint }}」，股票不从持仓入口录入，请核对后再确认。
    </div>

    <!-- 候选列表：多义代码必须人工确认，不自动选 -->
    <div v-if="candidates.length" class="app-cands">
      <div class="app-cands__lbl">候选身份（请确认）</div>
      <button
        v-for="candidate in candidates"
        :key="candidate.varietyKey"
        type="button"
        class="app-cand"
        :class="{
          'app-cand--on': selected?.varietyKey === candidate.varietyKey,
          'app-cand--off': candidate.recordable === false,
        }"
        :disabled="candidate.recordable === false"
        @click="emit('select', candidate)"
      >
        <span class="app-cand__type">{{ candidate.varietyTypeLabel }}</span>
        <span class="app-cand__name">{{ candidate.varietyName }}</span>
        <span class="app-cand__cat">{{ candidate.categoryLabel }}</span>
        <span v-if="candidate.registered" class="app-cand__reg">
          {{
            candidate.holdingSummary?.holding
              ? `已持有 ${candidate.holdingSummary.totalShares} 份`
              : '已注册'
          }}
        </span>
        <span v-if="candidate.recordable === false" class="app-cand__no">不可录入</span>
      </button>
    </div>

    <!-- 相关份额：A/C 类并列展示供核对 -->
    <div v-if="related.length" class="app-cands app-cands--related">
      <div class="app-cands__lbl">名称相近的其他份额，请核对代码</div>
      <div v-for="item in related" :key="item.varietyKey" class="app-rel">
        <span class="app-rel__code">{{ item.varietyCode }}</span>
        <span class="app-rel__name">{{ item.varietyName }}</span>
        <button type="button" class="app-rel__btn" @click="emit('pick-related', item)">
          改选这只
        </button>
      </div>
    </div>

    <!-- 待确认类型：黄金 / 红利判断不确定时手动指定 -->
    <AppField
      v-if="needCategory"
      label="基金类型"
      description="该基金无法自动判定类型，请手动指定后才能录入"
      :error="categoryError"
    >
      <div class="app-types">
        <button
          v-for="option in CATEGORY_OPTIONS"
          :key="option.value"
          type="button"
          class="app-type"
          :class="{ 'app-type--on': manualCategory === option.value }"
          @click="emit('update-manual-category', option.value)"
        >
          {{ option.label }}
        </button>
      </div>
    </AppField>

    <AppField
      v-if="needCategory && manualCategory === 'DIVIDEND'"
      label="跟踪指数代码"
      description="红利基金必须带跟踪指数才能取股息率，如 000922"
      :error="indexError"
    >
      <AppInput
        :model-value="manualIndex"
        :numeric="false"
        inputmode="text"
        placeholder="000922"
        @update:model-value="emit('update-manual-index', $event)"
      />
    </AppField>

    <div class="app-actions">
      <AppButton
        variant="primary"
        size="lg"
        :disabled="!selected || confirming"
        @click="emit('confirm')"
      >
        {{ confirming ? '确认中…' : needCategory ? '指定类型并确认' : '确认身份' }}
      </AppButton>
      <span v-if="selected" class="app-actions__picked">
        已选：{{ selected.varietyName }}（{{ selected.varietyCode }}）
      </span>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 按代码检索基金并确认身份，消歧前不展示填写表单 */
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import { ICONS } from './holdingIcons'

defineProps<{
  code: string
  looking: boolean
  degraded: boolean
  stockHint?: string
  candidates: API.FundCandidateVO[]
  related: API.FundCandidateVO[]
  selected: API.FundCandidateVO | null
  needCategory: boolean
  manualCategory: string
  manualIndex: string
  confirming: boolean
  entryError: string
  categoryError: string
  indexError: string
}>()

const emit = defineEmits<{
  (event: 'code-input', value: string): void
  (event: 'lookup'): void
  (event: 'select', candidate: API.FundCandidateVO): void
  (event: 'pick-related', candidate: API.FundCandidateVO): void
  (event: 'update-manual-category', value: string): void
  (event: 'update-manual-index', value: string): void
  (event: 'confirm'): void
}>()

/** 手动指定的类型选项，只给 PRD 定义的四类 */
const CATEGORY_OPTIONS = [
  { value: 'STOCK', label: '股票型' },
  { value: 'MIXED', label: '混合型' },
  { value: 'BOND', label: '债券型' },
  { value: 'GOLD', label: '黄金' },
  { value: 'DIVIDEND', label: '红利' },
]
</script>

<style scoped src="./holding-entry.css"></style>
