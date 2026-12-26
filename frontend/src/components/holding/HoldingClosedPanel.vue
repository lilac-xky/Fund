<template>
  <AppGroup title="已清仓品种" code="CLOSED" :meta="`${items.length} 只`">
    <template #icon>
      <span v-html="ICONS.archive" />
    </template>

    <!-- 重复批次不修会让份额虚高、收益算错，入口放在这里，平时不占视线 -->
    <div class="app-importbar">
      <AppButton size="sm" :disabled="dupLoading" @click="onPreviewDuplicate">
        {{ dupLoading ? '检查中…' : '检查重复批次' }}
      </AppButton>
      <AppButton v-if="dupRows.length" size="sm" :disabled="dupCleaning" @click="onCleanDuplicate">
        {{ dupCleaning ? '清理中…' : `清理 ${dupRows.length} 组重复` }}
      </AppButton>
      <span v-if="dupNote" class="app-importbar__note">{{ dupNote }}</span>
    </div>

    <div v-if="dupRows.length" class="app-orders">
      <div v-for="row in dupRows" :key="`${row.varietyKey}-${row.keepId}`" class="app-order">
        <div class="app-order__main">
          <div class="app-order__top">
            <b class="app-order__name">{{ row.varietyName }}</b>
            <span class="app-order__action">重复 {{ row.count }} 条</span>
            <span class="app-order__amount">{{ fmt(row.shares) }} 份</span>
          </div>
          <div class="app-order__meta">
            <span>成本价 {{ fmt(row.costPrice) }}</span>
            <span>买入 {{ row.openDate ?? '—' }}</span>
            <span>保留最早一条，删 {{ (row.count ?? 1) - 1 }} 条</span>
          </div>
        </div>
      </div>
    </div>

    <div v-if="!items.length" class="app-listempty">
      还没有清仓过的品种。全部卖出后，品种会出现在这里，历史买卖仍可更正或删除。
    </div>

    <div v-else class="app-rows">
      <div v-for="item in items" :key="item.varietyKey" class="app-row">
        <div class="app-row__head">
          <div class="app-row__id">
            <b class="app-row__name">{{ item.varietyName ?? item.varietyKey }}</b>
            <span class="app-row__key">{{ item.varietyCode }} · {{ item.categoryLabel }}</span>
          </div>
          <div class="app-row__ops">
            <AppButton size="sm" @click="emit('changes', item)">变动</AppButton>
            <AppButton size="sm" @click="onResetClosed(item)">清空记录</AppButton>
          </div>
        </div>
        <div class="app-row__grid">
          <div class="app-cell">
            <span class="app-cell__k">累计买入</span>
            <b class="app-cell__v">{{ fmt(item.buySharesTotal) }} 份</b>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">累计卖出</span>
            <b class="app-cell__v">{{ fmt(item.sellSharesTotal) }} 份</b>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">最后变动</span>
            <b class="app-cell__v">{{ item.lastOpenDate ?? '—' }}</b>
          </div>
        </div>
        <p v-if="item.note" class="app-cell__sub">{{ item.note }}</p>
      </div>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 已清仓品种列表：重复批次清理与清空记录入口 */
import { ref } from 'vue'
import { clean as duplicateClean, preview as duplicatePreview } from '@/api/maintenanceController'
import { reset as resetVarietyApi } from '@/api/varietyController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { ICONS } from './holdingIcons'
import { fmt } from './holdingFormat'
import type { HoldingVarietyDisplay } from './holdingTypes'

defineProps<{
  items: HoldingVarietyDisplay[]
}>()

const emit = defineEmits<{
  (event: 'changes', item: HoldingVarietyDisplay): void
  (event: 'changed'): void
}>()

/** 重复批次检查结果与进行态 */
const dupRows = ref<API.DuplicateCleanVO[]>([])
const dupLoading = ref(false)
const dupCleaning = ref(false)
const dupNote = ref('')

/** 检查重复批次，只读不写 */
async function onPreviewDuplicate(): Promise<void> {
  dupLoading.value = true
  dupNote.value = ''
  try {
    const result = await duplicatePreview()
    dupRows.value = result.data ?? []
    dupNote.value = dupRows.value.length
      ? `发现 ${dupRows.value.length} 组完全重复的批次，清理后每只基金只保留最早一条`
      : '没有发现完全重复的批次'
  } catch {
    dupRows.value = []
  } finally {
    dupLoading.value = false
  }
}

/** 执行清理，二次确认后才写库 */
async function onCleanDuplicate(): Promise<void> {
  if (!dupRows.value.length) {
    return
  }
  if (!window.confirm(`确认清理 ${dupRows.value.length} 组重复？每组只保留最早一条，其余删除。`)) {
    return
  }
  dupCleaning.value = true
  try {
    const result = await duplicateClean()
    dupNote.value = result.data ?? '已清理'
    dupRows.value = []
    ElMessage.success(dupNote.value)
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  } finally {
    dupCleaning.value = false
  }
}

/** 清空某只已清仓品种的全部记录，与「改批次」里的清空重录同义 */
async function onResetClosed(item: HoldingVarietyDisplay): Promise<void> {
  const key = item.varietyKey
  if (!key) {
    return
  }
  const label = item.varietyName ?? key
  if (!window.confirm(`确认清空「${label}」的持仓与变动记录？复盘数据不受影响，此操作不可撤销。`)) {
    return
  }
  try {
    await resetVarietyApi({ varietyKey: key, clearEstimate: false } as unknown as API.resetParams)
    ElMessage.success('已清空')
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-rows.css"></style>
