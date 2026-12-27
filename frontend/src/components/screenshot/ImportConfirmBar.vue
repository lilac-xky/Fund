<template>
  <div class="app-actions">
    <AppButton
      variant="primary"
      size="lg"
      :disabled="!selectedSeqs.length || submitting || importing"
      @click="onSubmit"
    >
      {{ submitting ? '提交中…' : `确认导入 ${selectedSeqs.length} 条` }}
    </AppButton>
    <AppButton size="lg" :disabled="pullingNav" @click="pullSelectedNetWorth">
      {{ pullingNav ? '补拉中…' : '补拉所选基金的净值' }}
    </AppButton>
    <label class="app-check">
      <input v-model="replaceManual" type="checkbox" />
      <span>以账单为准（仅替换下方明确勾选的手工流水）</span>
    </label>
    <span class="app-importbar__note">
      共选 {{ selectedSeqs.length }} 条，当前可见 {{ selectedInView }} 条，隐藏
      {{ hiddenSelectedCount }} 条
    </span>
    <AppButton
      v-if="hiddenSelectedCount > 0"
      size="sm"
      :disabled="submitting"
      @click="revealSelected"
    >
      查看已选
    </AppButton>
    <span v-if="submitNote" class="app-order__reason">{{ submitNote }}</span>
  </div>
  <div v-if="replaceManual && manualReplaceOptions.length" class="app-manual-replace">
    <p class="app-manual-replace__hint">
      检测到
      {{ manualReplaceOptions.length }}
      条手工流水候选。默认全部保留；只有明确选择对应账单的原流水才会被替换，未选择对应方案的歧义基金组会暂停导入。
    </p>
    <div v-for="item in manualReplaceOptions" :key="item.id" class="app-manual-replace__item">
      <div class="app-manual-replace__head">
        <span>
          原流水 {{ item.id }} · {{ item.changeType ?? '交易' }} ·
          {{ item.openDate ?? '日期未知' }} · {{ item.amount ?? '—' }} 元
        </span>
        <span v-if="item.ambiguous" class="app-manual-replace__warn">
          {{ item.reason ?? '存在多个候选账单，请明确选择' }}
        </span>
      </div>
      <label
        v-for="option in item.options"
        :key="option.tradeNos.join('|')"
        class="app-manual-replace__option"
      >
        <input
          type="checkbox"
          :checked="isManualMatchSelected(item.id, option.tradeNos)"
          :disabled="submitting || importing || !option.selected"
          @change="toggleManualMatch(item, option.tradeNos)"
        />
        <span>对应账单 {{ option.tradeNos.join('、') }}</span>
        <span v-if="!option.selected" class="app-manual-replace__tip">
          相关账单未全部勾选，无法作为对应方案
        </span>
        <span v-else-if="manualOptionRole(item, option.tradeNos)" class="app-manual-replace__role">
          {{ manualOptionRole(item, option.tradeNos) }}
        </span>
      </label>
      <span v-if="item.impact" class="app-manual-replace__impact">{{ item.impact }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 导入确认操作栏：提交勾选行、补拉选中基金净值与手工流水对应关系选择 */
import AppButton from '@/ui/AppButton.vue'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const {
  selectedSeqs,
  selectedInView,
  hiddenSelectedCount,
  manualReplaceOptions,
  toggleManualMatch,
  isManualMatchSelected,
  manualOptionRole,
  revealSelected,
  importing,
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

.app-manual-replace {
  margin-top: 8px;
  padding: 9px 11px;
  border: 1px solid var(--hair-2);
  border-radius: 8px;
  background: var(--s2);
}

.app-manual-replace__hint {
  margin: 0 0 7px;
  font-size: 11.5px;
  line-height: 1.65;
  color: var(--t3);
}

.app-manual-replace__item {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 8px;
  padding-top: 7px;
  border-top: 1px dashed var(--hair-2);
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--t2);
}

.app-manual-replace__head {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px;
}

.app-manual-replace__warn {
  color: var(--up);
}

.app-manual-replace__option {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding-left: 8px;
  color: var(--t2);
  cursor: pointer;
}

.app-manual-replace__tip {
  color: var(--t4);
}

.app-manual-replace__role {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--acc-soft);
  color: var(--acc);
}

.app-manual-replace__impact {
  padding-left: 8px;
  color: var(--t3);
}

@media (max-width: 720px) {
  .app-check {
    flex: 1 1 100%;
  }
}
</style>
