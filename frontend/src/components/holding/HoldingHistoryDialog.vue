<template>
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog app-dialog--wide">
      <h3>{{ item.varietyName }} 的变动历史</h3>
      <div class="app-history">
        <div v-if="!historyRows.length" class="app-changes__empty">暂无记录</div>
        <div v-for="row in historyRows" :key="row.id" class="app-change">
          <span
            class="app-change__type"
            :class="row.changeType === 'BUY' ? 'app-change__type--buy' : 'app-change__type--sell'"
          >
            {{ recordTypeLabel(row) }}
          </span>
          <div class="app-change__tx">
            <b>{{ fmt(row.shares) }} 份 · 净值 {{ fmt(row.unitPrice) }}</b>
            <span v-if="row.amount != null" class="app-change__amt">
              {{ fmtMoney(row.amount) }} 元
            </span>
            <span v-if="row.openDate" class="app-change__bizdate">{{ row.openDate }}</span>
            <span class="app-change__note">{{ row.note }}</span>
            <span v-if="row.needsReview" class="app-change__note">
              用途无法确认，请复核原始记录后再操作
            </span>
          </div>
          <span class="app-change__ops">
            <!-- 更正与删除只对后端确认的真实交易开放 -->
            <button
              v-if="canEditChange(row)"
              type="button"
              class="app-cell__link"
              @click="startEditChange(row)"
            >
              更正
            </button>
            <button
              v-if="row.changeType === 'BUY' && canEditChange(row)"
              type="button"
              class="app-cell__link"
              @click="onDeleteChange(row)"
            >
              删除
            </button>
            <span>{{ shortTime(row.createTime) }}</span>
          </span>
        </div>
      </div>
      <div v-if="editingSell" class="app-selledit">
        <b>
          {{ editingSell.changeType === 'BUY' ? '更正买入' : '更正卖出' }}记录
          {{ editingSell.id }}
        </b>
        <div class="app-selledit__row">
          <label>{{ editingSell.changeType === 'BUY' ? '建仓日期' : '卖出日期' }}</label>
          <input v-model="sellEditDate" type="date" class="app-input app-date" />
        </div>
        <div v-if="editingSell.changeType === 'BUY'" class="app-selledit__row">
          <label>份额</label>
          <AppInput
            :model-value="buyEditShares"
            :numeric="true"
            inputmode="decimal"
            @update:model-value="buyEditShares = $event"
          />
        </div>
        <div class="app-selledit__row">
          <label>{{ editingSell.changeType === 'BUY' ? '成本价' : '订单净值' }}</label>
          <AppInput
            :model-value="sellEditPrice"
            :numeric="true"
            inputmode="decimal"
            @update:model-value="sellEditPrice = $event"
          />
        </div>
        <div class="app-dialog__ops">
          <AppButton variant="primary" :disabled="sellEditSaving" @click="onSaveSellEdit">
            {{ sellEditSaving ? '保存中…' : '保存更正' }}
          </AppButton>
          <AppButton @click="editingSell = null">取消</AppButton>
        </div>
      </div>
      <div class="app-dialog__ops">
        <AppButton @click="emit('close')">关闭</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 单品种变动历史：按结构化用途展示、更正或删除真实交易 */
import { ref, watch } from 'vue'
import {
  changes as holdingChanges,
  deleteChange as deleteChangeApi,
  updateChange as updateSellChangeApi,
} from '@/api/holdingController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import AppInput from '@/ui/AppInput.vue'
import { fmt, fmtMoney, shortTime } from './holdingFormat'
import type { HoldingChangeDisplay, HoldingVarietyDisplay } from './holdingTypes'

const props = defineProps<{
  item: HoldingVarietyDisplay
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'changed'): void
}>()

/** 变动历史行，带 recordType 与 needsReview 的本地扩展 */
const historyRows = ref<HoldingChangeDisplay[]>([])
/** 更正态，只改业务日期与订单净值，买入时可改份额 */
const editingSell = ref<HoldingChangeDisplay | null>(null)
const sellEditDate = ref('')
const sellEditPrice = ref('')
/** 买入更正时的份额，卖出更正不用这个字段 */
const buyEditShares = ref('')
const sellEditSaving = ref(false)

/** 拉取当前品种的变动历史 */
async function loadHistory(): Promise<void> {
  try {
    const result = await holdingChanges({ varietyKey: props.item.varietyKey })
    historyRows.value = result.data ?? []
  } catch {
    historyRows.value = []
  }
}

watch(
  () => props.item.varietyKey,
  () => {
    editingSell.value = null
    void loadHistory()
  },
  { immediate: true },
)

/** 是否允许更正或删除，只认后端给出的结构化用途 */
function canEditChange(row: HoldingChangeDisplay): boolean {
  return row.recordType === 'TRADE' && !row.needsReview
}

/** 历史行用途标签，真实交易沿用买入或卖出文案 */
function recordTypeLabel(row: HoldingChangeDisplay): string {
  if (row.recordType === 'CORRECTION') {
    return '审计更正'
  }
  if (row.recordType === 'REVOCATION') {
    return '撤销说明'
  }
  if (row.recordType === 'UNKNOWN' || row.needsReview) {
    return '待复核'
  }
  return row.recordType === 'TRADE' ? (row.changeType === 'BUY' ? '买入' : '卖出') : '待确认'
}

/** 进入更正态，买入与卖出共用一套表单，字段按类型显隐 */
function startEditChange(row: HoldingChangeDisplay): void {
  editingSell.value = row
  sellEditDate.value = row.openDate ?? ''
  sellEditPrice.value = row.unitPrice != null ? String(row.unitPrice) : ''
  buyEditShares.value = row.shares != null ? String(row.shares) : ''
}

/** 保存更正：买入可改份额、成本价与日期，卖出只改日期与净值 */
async function onSaveSellEdit(): Promise<void> {
  const row = editingSell.value
  if (row?.id == null) {
    return
  }
  const isBuy = row.changeType === 'BUY'
  if (
    !sellEditDate.value &&
    sellEditPrice.value.trim() === '' &&
    !(isBuy && buyEditShares.value.trim())
  ) {
    ElMessage.info('日期、份额与净值至少改一个')
    return
  }
  const priceValue = sellEditPrice.value.trim() === '' ? null : Number(sellEditPrice.value)
  if (priceValue !== null && (!Number.isFinite(priceValue) || priceValue <= 0)) {
    ElMessage.error(isBuy ? '成本价必须为正数' : '订单净值必须为正数')
    return
  }
  const sharesValue = buyEditShares.value.trim() === '' ? null : Number(buyEditShares.value)
  if (isBuy && sharesValue !== null && (!Number.isFinite(sharesValue) || sharesValue <= 0)) {
    ElMessage.error('份额必须为正数')
    return
  }
  sellEditSaving.value = true
  try {
    await updateSellChangeApi(
      {
        id: row.id,
        ...(sellEditDate.value ? { tradeDate: sellEditDate.value } : {}),
        ...(priceValue !== null ? { unitPrice: priceValue } : {}),
        ...(isBuy && sharesValue !== null ? { shares: sharesValue } : {}),
      },
      { silent: true },
    )
    ElMessage.success('已更正，变动历史里追加了一条说明')
    editingSell.value = null
    await loadHistory()
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  } finally {
    sellEditSaving.value = false
  }
}

/** 删除一条买入变动，卖出不支持直接删，后端会拒绝并说明原因 */
async function onDeleteChange(row: HoldingChangeDisplay): Promise<void> {
  if (row.id == null) {
    return
  }
  if (!window.confirm(`确认删除这条买入记录？对应的持仓批次也会一并删除。`)) {
    return
  }
  try {
    await deleteChangeApi({ id: row.id } as unknown as API.HoldingChangeRevokeRequest, {
      silent: true,
    })
    ElMessage.success('已删除')
    await loadHistory()
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>
