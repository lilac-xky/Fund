<template>
  <!-- 批次更正弹层：头部与底部固定，只有批次列表滚动，避免批次一多就点不到按钮 -->
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog app-dialog--wide app-dialog--split">
      <div class="app-dialog__head">
        <h3>{{ detail.varietyName }} 的持仓批次</h3>
        <p class="app-dialog__meta">
          这部分是录入时的原始记录。份额或成本价填错了可直接改，「撤销」只对没卖出过的批次开放；
          改动会追加一条更正说明到变动历史，旧记录不删。分红方式选错会让现金分红差很多。
        </p>
        <AppField label="分红方式" description="红利再投时分红已折成份额，现金分红按 0 计">
          <div class="app-types">
            <button
              v-for="option in DIVIDEND_METHODS"
              :key="option.value"
              type="button"
              class="app-type"
              :class="{ 'app-type--on': detail.dividendMethod === option.value }"
              @click="onChangeDividendMethod(option.value)"
            >
              {{ option.label }}
            </button>
          </div>
        </AppField>
        <!-- 清空入口放在弹层头部：录错太多时整只推倒重录，比逐批次撤销快 -->
        <div class="app-reset">
          <div class="app-reset__tx">
            <b>清空该基金的持仓与变动记录</b>
            <span>
              删除持仓批次与变动历史；品种本身（名称、代码、类型）、净值序列与复盘数据（预估留存、误差历史）
              都保留。
            </span>
          </div>
          <AppButton size="sm" :disabled="resetting" @click="onResetVariety">
            {{ resetting ? '清空中…' : '清空重录' }}
          </AppButton>
        </div>
      </div>
      <div class="app-dialog__body">
        <div v-if="!detail.batches?.length" class="app-changes__empty">没有持有中的批次</div>
        <div v-else class="app-batches">
          <div v-for="batch in detail.batches" :key="batch.id" class="app-batch">
            <div class="app-batch__row">
              <span class="app-batch__shares">{{ fmt(batch.shares) }} 份</span>
              <span class="app-batch__cost">{{ fmt(batch.costPrice) }} 元/份</span>
              <span class="app-batch__money">成本 {{ fmtMoney(batch.costAmount) }} 元</span>
              <span class="app-batch__date">买入 {{ batch.openDate ?? '—' }}</span>
            </div>
          </div>
        </div>
      </div>
      <div class="app-dialog__foot">
        <AppButton @click="emit('close')">关闭</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 持仓批次面板：分红方式切换、清空重录与批次列表 */
import { ref } from 'vue'
import { reset as resetVarietyApi, save as saveVariety } from '@/api/varietyController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import { fmt, fmtMoney } from './holdingFormat'
import type { HoldingBatchOf } from './holdingTypes'

const props = defineProps<{
  item: HoldingBatchOf
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'changed'): void
}>()

/** 分红方式选项，红利再投时分红已折成份额，不能再算一遍现金 */
const DIVIDEND_METHODS = [
  { value: 'CASH', label: '现金分红' },
  { value: 'REINVEST', label: '红利再投' },
] as const

const detail = ref<HoldingBatchOf>({ ...props.item })
/** 清空该品种全部本地记录时的进行态，避免连点触发两次 */
const resetting = ref(false)

/** 切换分红方式，红利再投时分红已折成份额，现金分红不能再算一遍 */
async function onChangeDividendMethod(method: 'CASH' | 'REINVEST'): Promise<void> {
  const item = detail.value
  if (!item?.varietyKey || item.dividendMethod === method) {
    return
  }
  try {
    // 品种保存是按业务主键覆盖，未传的字段会被写成 null，故把已知身份字段一并回写
    await saveVariety({
      varietyKey: item.varietyKey,
      dividendMethod: method,
      ...(item.varietyCode ? { varietyCode: item.varietyCode } : {}),
      ...(item.varietyType ? { varietyType: item.varietyType } : {}),
      ...(item.varietyName ? { varietyName: item.varietyName } : {}),
      ...(item.category ? { category: item.category } : {}),
      ...(item.confirmed != null ? { confirmed: item.confirmed } : {}),
    })
    ElMessage.success(method === 'REINVEST' ? '已改为红利再投，现金分红按 0 计' : '已改为现金分红')
    detail.value = { ...item, dividendMethod: method }
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  }
}

/** 清空该品种的持仓与变动记录，品种注册与净值序列保留；复盘数据默认不动 */
async function onResetVariety(): Promise<void> {
  const item = detail.value
  const key = item?.varietyKey
  if (!key || resetting.value) {
    return
  }
  const label = item?.varietyName ?? key
  if (!window.confirm(`确认清空「${label}」的全部持仓与变动？复盘数据不受影响，此操作不可撤销。`)) {
    return
  }
  resetting.value = true
  try {
    // 生成层里 resetParams 有两份（参数重置与品种重置同名），TS 认成了 group 那份，这里按实际契约断言
    const result = await resetVarietyApi({
      varietyKey: key,
      clearEstimate: false,
    } as unknown as API.resetParams)
    ElMessage.success(result.data ? String(result.data) : '已清空，可以重新录入')
    emit('close')
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  } finally {
    resetting.value = false
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>

<style scoped src="./holding-entry.css"></style>
