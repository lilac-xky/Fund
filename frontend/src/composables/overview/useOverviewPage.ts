/** 总览页顶层状态协调：数据仓库生命周期、盘中视角、刷新与摘要文案 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useOverviewStore } from '@/stores/overview'
import { ElMessage } from '@/ui/message'

/** 盘中视角 */
export type OverviewPane = 'morning' | 'noon'

/** 总览页顶层状态与派生展示数据，挂载时启动取数与联网监听 */
export function useOverviewPage() {
  const store = useOverviewStore()

  /** 当前盘中视角 */
  const activePane = ref<OverviewPane>('morning')

  /** 监听上下线的取消函数 */
  let stopWatching: (() => void) | null = null

  /** 当前失败的环节 */
  const failures = computed(() => store.failures)

  /** 可预估的基金 */
  const items = computed(() => store.items)

  /** 不可预估的基金 */
  const unavailableItems = computed(() => store.unavailableItems)

  /** 参与整体统计的只数 */
  const overallCount = computed(() => store.payload.estimate.overallCount ?? 0)

  /** 混合型只数 */
  const mixedCount = computed(() => store.payload.estimate.mixedCount ?? 0)

  /** 页面是否为空状态：没有任何持仓 */
  const emptyState = computed(
    () =>
      !store.loading &&
      (store.payload.holding.varietyCount ?? 0) === 0 &&
      items.value.length === 0 &&
      unavailableItems.value.length === 0,
  )

  /** 数据截止时间，任何时候都显示，否则用户无从判断数据有多旧 */
  const dataAsOfLabel = computed(() =>
    store.shownAt ? `${store.stale ? '缓存' : ''}截至 ${store.dataAsOf}` : '',
  )

  /** 行情条右侧说明 */
  const pulseNote = computed(() => {
    if (store.payload.estimate.notice) {
      return store.payload.estimate.notice
    }
    if (store.payload.estimate.degraded) {
      return '有基金走了降级缓存'
    }
    return store.payload.estimate.tradingHours ? '盘中实时行情' : '非交易时段，取上一交易日'
  })

  /** 预估区块右上角状态 */
  const estimateMeta = computed(() => {
    const estimate = store.payload.estimate
    if (estimate.notice) {
      return estimate.notice
    }
    return `可预估 ${store.estimableCount} / ${store.totalCount} 只 · 行情 ${store.quoteDate}`
  })

  /** 冷暖的一句话解释 */
  const moodHint = computed(() => {
    const changes = store.payload.indexes.map((item) => item.change)
    const usable = changes.filter((value): value is number => value !== null)
    if (!usable.length) {
      return '四个宽基指数都没取到行情，今日不做方向判断。'
    }
    const down = usable.filter((value) => value < 0).length
    if (down === 0) {
      return '宽基全红，按普涨处理，可偏进攻；仍以各自持仓的预估为准。'
    }
    if (down === usable.length) {
      return '宽基全绿，按普跌处理，宜偏防守；先看不可预估区块有没有异常。'
    }
    return '宽基涨跌不一，分歧市，按持仓结构判断而不是看总指数。'
  })

  /** 切换盘中视角 */
  function selectPane(key: string): void {
    activePane.value = key === 'noon' ? 'noon' : 'morning'
  }

  /** 强制重算预估 */
  async function onRefresh(): Promise<void> {
    await store.load(true)
    if (store.failures.length === 0) {
      ElMessage.success('预估已重新计算')
    }
  }

  onMounted(() => {
    stopWatching = store.trackConnectivity()
    void store.bootstrap()
  })

  onBeforeUnmount(() => {
    stopWatching?.()
  })

  return {
    store,
    activePane,
    failures,
    items,
    unavailableItems,
    overallCount,
    mixedCount,
    emptyState,
    dataAsOfLabel,
    pulseNote,
    estimateMeta,
    moodHint,
    selectPane,
    onRefresh,
  }
}
