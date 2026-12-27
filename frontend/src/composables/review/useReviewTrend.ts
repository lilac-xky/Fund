/** 误差趋势：管理选中基金、读取近期误差序列并计算零基线折线 */
import { computed, ref } from 'vue'
import { zeroBaselinePoints } from '@/services/indicators'
import { useReviewStore } from '@/stores/review'
import type { ReviewRow } from '@/stores/review'

/** 管理单只基金误差趋势的选中、读取与折线数据 */
export function useReviewTrend() {
  const store = useReviewStore()

  /** 当前选中的趋势基金 */
  const trendKey = ref('')

  /** 趋势读取中 */
  const trendLoading = ref(false)

  /** 趋势序列 */
  const trendSeries = ref<API.EstimateErrorVO[]>([])

  /** 可选趋势的已校准行 */
  const doneRows = computed<ReviewRow[]>(() => store.doneRows)

  /** 趋势标题 */
  const trendTitle = computed(() => {
    const row = store.rows.find((item) => item.varietyKey === trendKey.value)
    return row?.varietyName ?? trendKey.value
  })

  /** 趋势折线的坐标串，以误差中线的零点为基准 */
  const trendPoints = computed(() =>
    zeroBaselinePoints(
      trendSeries.value
        .map((point) => point.errorValue)
        .filter((value): value is number => value !== null && value !== undefined),
    ),
  )

  /** 清空趋势选中与序列，切换日期时调用 */
  function reset(): void {
    trendKey.value = ''
    trendSeries.value = []
  }

  /** 展示某只基金的误差趋势 */
  async function showTrend(varietyKey: string): Promise<void> {
    trendKey.value = varietyKey
    trendLoading.value = true
    try {
      trendSeries.value = await store.trendOf(varietyKey)
    } catch {
      trendSeries.value = []
    } finally {
      trendLoading.value = false
    }
  }

  return {
    doneRows,
    trendKey,
    trendLoading,
    trendSeries,
    trendTitle,
    trendPoints,
    reset,
    showTrend,
  }
}
