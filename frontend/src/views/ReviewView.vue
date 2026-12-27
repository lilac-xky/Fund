<template>
  <div class="app-page">
    <div class="app-atmos">
      <div class="app-atmos__a" />
      <div class="app-atmos__b" />
    </div>

    <AppTopBar active="review">
      <template #status>
        {{ store.isOffline ? '离线，显示缓存' : store.busy ? '处理中…' : '在线' }}
      </template>
    </AppTopBar>

    <AppPulseBar
      :estimated-change="null"
      :estimable-count="store.doneRows.length"
      :total-count="store.rows.length"
      :market-mood="store.doneRows.length ? `超阈值 ${store.overRows.length} 只` : '待校准'"
      :data-as-of="dataAsOfLabel"
      :next-note="store.pendingRows.length ? `${store.pendingRows.length} 只待校准` : ''"
    />

    <div class="app-body">
      <AppSideRail
        section-label="复盘视角"
        :items="railItems"
        :active="activePane"
        footer-label="重跑晚间校准"
        :footer-icon="REVIEW_ICONS.refresh"
        @select="activePane = $event"
        @footer="onCalibrate"
      />

      <div class="app-stage">
        <main class="app-center">
          <div class="app-center__in">
            <div class="app-head">
              <div class="app-crumb">
                复盘 <span class="app-crumb__sl">/</span>
                <b class="app-crumb__b">{{ store.tradeDate }}</b>
              </div>
              <div class="app-eyebrow">Review</div>
              <h1 class="app-h1">晚间复盘</h1>
              <p class="app-lede">
                用当日实际净值反向检验白天的预估。误差超阈值的基金会标出来，
                供你判断这只基金的预估值后续是否还值得采信。
              </p>
              <div class="app-daybar">
                <label class="app-daybar__lab" for="review-date">复盘日期</label>
                <input
                  id="review-date"
                  :value="store.tradeDate"
                  type="date"
                  class="app-input app-date"
                  @input="onDateChange(($event.target as HTMLInputElement).value)"
                />
                <AppButton size="sm" :disabled="store.busy" @click="onReload">重新读取</AppButton>
                <AppButton size="sm" :disabled="reporting" @click="onGenerateReport">
                  生成复盘报告
                </AppButton>
                <span v-if="store.calibratedAt !== '—'" class="app-daybar__meta">
                  最近校准 {{ store.calibratedAt }}
                </span>
              </div>
              <div class="app-daybar">
                <label class="app-daybar__lab" for="export-from">导出区间</label>
                <input
                  id="export-from"
                  v-model="exportStart"
                  type="date"
                  class="app-input app-date"
                />
                <span class="app-daybar__sep">至</span>
                <input v-model="exportEnd" type="date" class="app-input app-date" />
                <AppButton size="sm" :disabled="reporting" @click="onExportRange">
                  {{ reporting ? '导出中…' : '导出区间 CSV' }}
                </AppButton>
                <span class="app-daybar__meta">
                  逐只明细，含代码、名称、类型、分支与区间上下界，供修正因子
                </span>
              </div>
            </div>

            <AppAlert v-if="store.isOffline" kind="warn" title="当前网络不可用">
              正在显示 {{ store.dataAsOf }} 取回的数据，恢复联网后会自动补取最新结果。
            </AppAlert>
            <AppAlert v-else-if="store.showingCache" kind="warn" title="本次取数未成功">
              接口未返回有效数据，当前显示的是 {{ store.dataAsOf }} 的结果，恢复后会自动补取。
            </AppAlert>
            <AppAlert v-if="failures.length" kind="error" title="部分环节出错">
              <span
                v-for="item in failures"
                :key="`${item.stage}-${item.happenedAt}`"
                class="app-fail"
              >
                {{ item.stage }}：{{ item.message }}（{{ fullTime(item.happenedAt) }}）
              </span>
              页面保留上一次成功的结果，未显示空白。
            </AppAlert>

            <div v-if="store.loading" class="app-loading">正在读取当日误差记录…</div>

            <div v-else-if="!store.rows.length" class="app-empty">
              <div class="app-empty__ico" v-html="REVIEW_ICONS.compass" />
              <b>没有可复盘的持仓</b>
              <p>
                {{
                  store.tradeDate === todayStr
                    ? '当日还没有持仓。录入持仓后，晚间净值公布即可在这里逐只对照。'
                    : '该日期没有持仓记录，也没有对应的误差数据。'
                }}
              </p>
              <RouterLink to="/holding" class="app-empty__btn">前往录入持仓</RouterLink>
            </div>

            <ReviewSummary
              v-show="showPanels"
              :done-count="store.doneRows.length"
              :total-count="store.rows.length"
              :pending-count="pendingCount"
              :over-count="overCount"
              :mean-abs-error="store.meanAbsError"
              :direction-accuracy="store.directionAccuracy"
              :interval-coverage="store.intervalCoverage"
            />
            <ReviewComparePanel
              v-show="showPanels && activePane === 'compare'"
              :rows="store.rows"
              :done-count="store.doneRows.length"
              :pending-count="pendingCount"
              :over-count="overCount"
              :trade-date="store.tradeDate"
              :notice="store.payload.notice"
              :reason-of="store.reasonOf"
            />
            <ReviewSuspendPanel
              v-show="showPanels && activePane === 'compare'"
              :hints="store.suspendHints"
            />
            <ReviewTrendPanel ref="trendRef" v-show="showPanels && activePane === 'trend'" />
            <ReviewBacktestPanel
              v-show="showPanels && activePane === 'backtest'"
              :trade-date="store.tradeDate"
            />
          </div>
        </main>

        <aside class="app-aside">
          <AppAsideBlock title="数据截止">
            <div class="app-source">
              <b>{{ store.showingCache ? '本地缓存' : '本次请求' }}</b>
              补取于 {{ store.dataAsOf }}<br />
              复盘日期 {{ store.tradeDate }}
            </div>
          </AppAsideBlock>

          <AppAsideBlock title="怎么读这张表">
            <ul class="app-rules">
              <li v-for="(rule, index) in rules" :key="index">{{ rule }}</li>
            </ul>
          </AppAsideBlock>

          <AppAsideBlock title="阈值口径">
            <div class="app-source">
              <b>按类型分档</b>
              股票型 / 场内 ETF / 红利 / 黄金 0.3 个百分点；债券型单独分档，可在参数页改；
              混合型不参与点估计，只看方向命中与区间覆盖。
            </div>
          </AppAsideBlock>
        </aside>
      </div>
    </div>

    <MessageHost />
  </div>
</template>

<script setup lang="ts">
/** 晚间复盘页：协调页面布局、日期切换与顶层加载状态，业务视图交由复盘子组件 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import AppAlert from '@/ui/AppAlert.vue'
import AppAsideBlock from '@/layout/AppAsideBlock.vue'
import AppButton from '@/ui/AppButton.vue'
import AppPulseBar from '@/layout/AppPulseBar.vue'
import AppSideRail from '@/layout/AppSideRail.vue'
import AppTopBar from '@/layout/AppTopBar.vue'
import MessageHost from '@/ui/MessageHost.vue'
import ReviewBacktestPanel from '@/components/review/ReviewBacktestPanel.vue'
import ReviewComparePanel from '@/components/review/ReviewComparePanel.vue'
import ReviewSummary from '@/components/review/ReviewSummary.vue'
import ReviewSuspendPanel from '@/components/review/ReviewSuspendPanel.vue'
import ReviewTrendPanel from '@/components/review/ReviewTrendPanel.vue'
import { REVIEW_ICONS } from '@/components/review/reviewIcons'
import { useReviewReports } from '@/composables/review/useReviewReports'
import { ElMessage } from '@/ui/message'
import { today } from '@/services/review'
import { useReviewStore } from '@/stores/review'
import { fullTime } from '@/utils/format'

/** 读表口径，右栏常驻 */
const rules = [
  '误差 = 预估 − 实际，正数是估高了，负数是估低了',
  '超阈值只说明这一次不准，连续多期超标才会进入停用建议',
  '待校准不是出错：晚间净值还没公布时本来就没有可对照的数字',
  '混合型看方向与区间，不给单一误差值',
]

/** 今天的日期，用于判断空状态文案 */
const todayStr = today()

const store = useReviewStore()

/** 当前视角 */
const activePane = ref('compare')

/** 趋势子组件，切换日期时清空其选中与序列 */
const trendRef = ref<InstanceType<typeof ReviewTrendPanel> | null>(null)

const { reporting, exportStart, exportEnd, onExportRange, onGenerateReport } = useReviewReports(
  () => store.tradeDate,
)

/** 监听上下线的取消函数 */
let stopWatching: (() => void) | null = null

/** 侧栏锚点 */
const railItems = [
  { key: 'compare', label: '预估对照', icon: REVIEW_ICONS.compare! },
  { key: 'trend', label: '误差趋势', icon: REVIEW_ICONS.trend! },
  { key: 'backtest', label: '因子回测', icon: REVIEW_ICONS.backtest! },
]

/** 失败环节 */
const failures = computed(() => store.failures)

/** 待校准只数 */
const pendingCount = computed(() => store.pendingRows.length)

/** 超阈值只数 */
const overCount = computed(() => store.overRows.length)

/** 加载完成且当日有记录时才展示汇总与业务面板 */
const showPanels = computed(() => !store.loading && store.rows.length > 0)

/** 数据截止时间 */
const dataAsOfLabel = computed(() =>
  store.shownAt ? `${store.stale ? '缓存' : ''}截至 ${store.dataAsOf}` : '',
)

/** 切换日期 */
function onDateChange(value: string): void {
  if (!value) {
    return
  }
  store.setTradeDate(value)
  trendRef.value?.reset()
  void store.load()
}

/** 重新读取 */
async function onReload(): Promise<void> {
  await store.load(true)
  if (!store.failures.length) {
    ElMessage.success('已重新读取')
  }
}

/** 手动重跑晚间校准 */
async function onCalibrate(): Promise<void> {
  try {
    const result = await store.calibrate()
    const gapCount = result.gapCount ?? 0
    ElMessage.success(
      `校准完成：${result.calibratedCount ?? 0} 只，其中超阈值 ${result.overThresholdCount ?? 0} 只` +
        (gapCount ? `，${gapCount} 只待净值公布` : ''),
    )
  } catch {
    // request 层已弹出具体原因
  }
}

onMounted(() => {
  stopWatching = store.trackConnectivity()
  void store.bootstrap()
})

onBeforeUnmount(() => {
  stopWatching?.()
})
</script>

<style scoped src="../components/review/reviewShared.css"></style>

<style scoped src="../components/review/reviewPage.css"></style>
