/** 因子回测：管理区间与参数表单，提交历史重放并整理结果摘要 */
import type { MaybeRefOrGetter } from 'vue'
import { computed, ref, toValue, watch } from 'vue'
import { backtest as backtestEstimate } from '@/api/estimateCalibrationController'
import { ElMessage } from '@/ui/message'
import { shiftReviewDate } from './reviewRange'

/** 管理回测表单、提交状态与结果 */
export function useReviewBacktest(tradeDate: MaybeRefOrGetter<string>) {
  /** 回测起始日，默认复盘日期往前 90 天 */
  const btStart = ref(shiftReviewDate(toValue(tradeDate), -90))

  /** 回测截止日，默认跟随复盘日期 */
  const btEnd = ref(toValue(tradeDate))

  /** 回测进行中 */
  const btLoading = ref(false)

  /** 回测结果，未跑过时为 null */
  const btResult = ref<API.BacktestResultVO | null>(null)

  /** 指数 β 回归窗口，留空即沿用后端配置；0 表示关闭 β 校正，用于与直取做对照 */
  const btBetaWindow = ref('')

  /** 黄金 β 滚动窗口，留空即沿用后端配置 */
  const btGoldWindow = ref('')

  /** 债券回归滚动窗口，留空即沿用后端配置（多代理回归默认 120 交易日） */
  const btBondWindow = ref('')

  /** 股票型误差阈值，留空即沿用后端配置 */
  const btStockThreshold = ref('')

  /** 债券型误差阈值，留空即沿用后端配置 */
  const btBondThreshold = ref('')

  /** 回测输入框的占位默认值，仅用于展示，不参与请求 */
  const btDefaults = {
    indexBetaWindow: '250',
    goldWindow: '20',
    bondWindow: '120',
    stockErrorThreshold: '0.3',
    bondErrorThreshold: '0.1',
  }

  /** 回测右上角状态 */
  const btMeta = computed(() => {
    if (!btResult.value) {
      return '换参数重放历史，看误差会变成什么样'
    }
    return `${btResult.value.varietyCount ?? 0} 只 · ${btResult.value.tradeDateCount ?? 0} 个交易日`
  })

  /** 是否有超阈值记录，用于右上角状态点 */
  const btOver = computed(() => {
    const ratioValue = btResult.value?.overThresholdRatio
    return typeof ratioValue === 'number' && ratioValue > 0
  })

  /** 复盘日期变化时同步回测区间，已有结果保留到下次手动重放 */
  watch(
    () => toValue(tradeDate),
    (next) => {
      btEnd.value = next
      btStart.value = shiftReviewDate(next, -90)
    },
  )

  /** 单只基金是否超阈，超了整行标红 */
  function btRowBad(row: API.BacktestSummaryVO): boolean {
    return (row.overThresholdCount ?? 0) > 0
  }

  /** 0~1 的比例转百分比文本，空值给破折号 */
  function btRatioText(value: number | null | undefined): string {
    if (value === null || value === undefined) {
      return '—'
    }
    return `${(value * 100).toFixed(1)}%`
  }

  /** 把输入框里的数字转成请求字段，空串表示交给后端沿用当前配置 */
  function numOrUndefined(raw: string): number | undefined {
    const trimmed = raw.trim()
    if (!trimmed) {
      return undefined
    }
    const parsed = Number(trimmed)
    return Number.isFinite(parsed) ? parsed : undefined
  }

  /** 按当前参数重放选定区间，只读接口，不改任何库表 */
  async function onBacktest(): Promise<void> {
    if (!btStart.value || !btEnd.value) {
      ElMessage.error('请先选择回测区间的起止日')
      return
    }
    if (btStart.value > btEnd.value) {
      ElMessage.error('起始日不能晚于截止日')
      return
    }
    btLoading.value = true
    try {
      const response = await backtestEstimate({
        startDate: btStart.value,
        endDate: btEnd.value,
        indexBetaWindow: numOrUndefined(btBetaWindow.value),
        goldWindow: numOrUndefined(btGoldWindow.value),
        bondWindow: numOrUndefined(btBondWindow.value),
        stockErrorThreshold: numOrUndefined(btStockThreshold.value),
        bondErrorThreshold: numOrUndefined(btBondThreshold.value),
      })
      btResult.value = response.data ?? null
      if (!btResult.value?.sampleCount) {
        ElMessage.info('该区间没有可重放的数据，原因见下方说明')
        return
      }
      ElMessage.success(`回测完成：${btResult.value.sampleCount} 条记录`)
    } catch {
      // request 层已弹出具体原因
    } finally {
      btLoading.value = false
    }
  }

  return {
    btStart,
    btEnd,
    btLoading,
    btResult,
    btBetaWindow,
    btGoldWindow,
    btBondWindow,
    btStockThreshold,
    btBondThreshold,
    btDefaults,
    btMeta,
    btOver,
    btRowBad,
    btRatioText,
    onBacktest,
  }
}
