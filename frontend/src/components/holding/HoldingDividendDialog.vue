<template>
  <!-- 分红明细弹层：逐笔列出除息日与每份金额，供与平台核对；每笔可单独改现金/再投 -->
  <div class="app-mask" @click.self="emit('close')">
    <div class="app-dialog app-dialog--wide">
      <h3>{{ detail.varietyName }} 的除息明细</h3>
      <p class="app-dialog__meta">{{ detail.dividendNote ?? '' }}</p>
      <div class="app-history">
        <div v-for="row in detail.dividendDetails ?? []" :key="row.date" class="app-change">
          <span class="app-change__type app-change__type--buy">{{ row.date }}</span>
          <div class="app-change__tx">
            <b>每份 {{ fmt(row.perShare) }} 元</b>
            <span class="app-change__note">
              {{
                overrideOf(row.date) === 'REINVEST' ? '红利再投（折份额，不计现金）' : '现金分红'
              }}
              · 除息日持有 {{ fmt(row.shares) }} 份，计
              {{ overrideOf(row.date) === 'REINVEST' ? '0' : fmtMoney(row.amount) }} 元
            </span>
          </div>
          <span class="app-change__ops">
            <button
              type="button"
              class="app-cell__link"
              @click="toggleDividendOverride(row.date as string)"
            >
              {{ overrideOf(row.date) === 'REINVEST' ? '改为现金' : '改为再投' }}
            </button>
          </span>
        </div>
      </div>
      <div class="app-dialog__ops">
        <AppButton @click="emit('close')">关闭</AppButton>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 除息明细面板：按次查看分红与切换现金/再投口径 */
import { ref } from 'vue'
import { save as saveVariety } from '@/api/varietyController'
import { ElMessage } from '@/ui/message'
import AppButton from '@/ui/AppButton.vue'
import { fmt, fmtMoney } from './holdingFormat'
import type { HoldingVarietyDisplay } from './holdingTypes'

const props = defineProps<{
  item: HoldingVarietyDisplay
}>()

const emit = defineEmits<{
  (event: 'close'): void
  (event: 'changed'): void
}>()

const detail = ref<HoldingVarietyDisplay>({ ...props.item })

/** 取某次除息生效的分红方式：覆盖优先，未覆盖跟随品种默认 */
function overrideOf(date?: string): string {
  if (!date) {
    return 'CASH'
  }
  const overrides = parseOverrides(detail.value.dividendOverrides)
  if (overrides[date]) {
    return overrides[date]!
  }
  return detail.value.dividendMethod === 'REINVEST' ? 'REINVEST' : 'CASH'
}

/** 解品种上的覆盖 JSON，坏串按空表处理 */
function parseOverrides(raw?: string | null): Record<string, 'CASH' | 'REINVEST'> {
  if (!raw) {
    return {}
  }
  try {
    return JSON.parse(raw) as Record<string, 'CASH' | 'REINVEST'>
  } catch {
    return {}
  }
}

/** 切换某次除息的分红方式，写入品种覆盖表后刷新总览 */
async function toggleDividendOverride(date: string): Promise<void> {
  const item = detail.value
  if (!item?.varietyKey) {
    return
  }
  const overrides = parseOverrides(item.dividendOverrides)
  const next = overrideOf(date) === 'REINVEST' ? 'CASH' : 'REINVEST'
  overrides[date] = next
  try {
    // 品种保存是按业务主键覆盖，身份字段一并回写防止被清空
    await saveVariety({
      varietyKey: item.varietyKey,
      dividendOverrides: JSON.stringify(overrides),
      ...(item.varietyCode ? { varietyCode: item.varietyCode } : {}),
      ...(item.varietyType ? { varietyType: item.varietyType } : {}),
      ...(item.varietyName ? { varietyName: item.varietyName } : {}),
      ...(item.category ? { category: item.category } : {}),
      ...(item.confirmed != null ? { confirmed: item.confirmed } : {}),
    } as unknown as API.VarietySaveRequest)
    ElMessage.success(`${date} 已改为${next === 'REINVEST' ? '红利再投' : '现金分红'}`)
    detail.value = { ...item, dividendOverrides: JSON.stringify(overrides) }
    emit('changed')
  } catch {
    // request 层已弹出具体原因
  }
}
</script>

<style scoped src="./holding-dialogs.css"></style>
