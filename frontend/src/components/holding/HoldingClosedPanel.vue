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
      <AppButton
        v-if="reviewToken"
        size="sm"
        :disabled="!selectedCount || submittingDup"
        @click="onConfirmDuplicate"
      >
        {{ submittingDup ? '清理中…' : `确认清理已选 ${selectedCount} 组` }}
      </AppButton>
      <span v-if="dupNote" class="app-importbar__note">{{ dupNote }}</span>
    </div>

    <div v-if="dupRows.length" class="app-orders">
      <div v-for="(row, index) in dupRows" :key="`${row.varietyKey}-${index}`" class="app-order">
        <div class="app-order__main">
          <div class="app-order__top">
            <b class="app-order__name">{{ row.varietyName }}</b>
            <span class="app-order__action">{{
              row.reviewOnly ? '仅提示复核' : `疑似重复 ${row.count} 条`
            }}</span>
            <span class="app-order__amount">{{ fmt(row.shares) }} 份</span>
          </div>
          <div class="app-order__meta">
            <span>成本价 {{ fmt(row.costPrice) }}</span>
            <span>买入 {{ row.openDate ?? '—' }}</span>
            <span v-if="row.reviewOnly">不可清理，请人工核对原始流水</span>
            <span v-else>预计移除 {{ fmt(row.expectedRemoveShares) }} 份</span>
          </div>
          <p v-if="row.reason" class="app-cell__sub">{{ row.reason }}</p>
          <label v-if="!row.reviewOnly" class="app-check">
            <input
              type="checkbox"
              :checked="selectedGroups.has(index)"
              :disabled="submittingDup"
              @change="toggleGroup(index, ($event.target as HTMLInputElement).checked)"
            />
            <span
              >明确选择清理该组后续重复
              {{ parseIds(row.removeIds).length }} 批（保留最早一批）</span
            >
          </label>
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
import { computed, ref } from 'vue'
import { confirm as confirmDuplicate, review as reviewDuplicate } from '@/api/maintenanceController'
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
const submittingDup = ref(false)
const dupNote = ref('')
const reviewToken = ref('')
const expiresAt = ref('')
const selectedGroups = ref(new Set<number>())
const selectedCount = computed(() => selectedGroups.value.size)

/** 检查重复批次，只读不写 */
async function onPreviewDuplicate(): Promise<void> {
  dupLoading.value = true
  dupNote.value = ''
  try {
    const result = await reviewDuplicate()
    dupRows.value = result.data?.groups ?? []
    reviewToken.value = result.data?.previewToken ?? ''
    expiresAt.value = result.data?.expiresAt ?? ''
    selectedGroups.value = new Set()
    dupNote.value = dupRows.value.length
      ? `发现 ${dupRows.value.length} 组疑似重复；仅勾选可清理组并确认，预览有效期至 ${expiresAt.value || '稍后'}`
      : '没有发现可核对或清理的重复批次'
  } catch {
    dupRows.value = []
    reviewToken.value = ''
    selectedGroups.value = new Set()
  } finally {
    dupLoading.value = false
  }
}

/** 明确切换要清理的分组，默认全部不选 */
function toggleGroup(index: number, checked: boolean): void {
  const next = new Set(selectedGroups.value)
  if (checked) {
    next.add(index)
  } else {
    next.delete(index)
  }
  selectedGroups.value = next
}

/** 解析服务端逗号分隔的字符串主键，不转 Number */
function parseIds(text?: string): string[] {
  return (text ?? '')
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean)
}

/** 仅提交明确勾选分组的移除批次主键，成功后重新预览刷新 */
async function onConfirmDuplicate(): Promise<void> {
  if (!reviewToken.value || submittingDup.value || !selectedGroups.value.size) {
    return
  }
  const ids = [...selectedGroups.value].flatMap((index) =>
    parseIds(dupRows.value[index]?.removeIds),
  )
  if (!ids.length) {
    return
  }
  if (
    !window.confirm(
      `确认清理明确选中的 ${selectedGroups.value.size} 组、共 ${ids.length} 个重复批次？将逐品种回放账本，不可撤销。`,
    )
  ) {
    return
  }
  submittingDup.value = true
  try {
    const result = await confirmDuplicate({
      previewToken: reviewToken.value,
      removeHoldingIds: ids,
    })
    ElMessage.success(result.data?.message ?? '已完成确认清理')
    reviewToken.value = ''
    await onPreviewDuplicate()
    emit('changed')
  } catch {
    reviewToken.value = ''
    selectedGroups.value = new Set()
    dupNote.value = '预览已失效、范围未通过或执行失败，请重新检查后核对；未重试删除'
  } finally {
    submittingDup.value = false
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
    await resetVarietyApi({ varietyKey: key, clearEstimate: false })
    ElMessage.success('已清空')
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-rows.css"></style>
