<template>
  <div class="app-page">
    <div class="app-atmos">
      <div class="app-atmos__a" />
      <div class="app-atmos__b" />
    </div>

    <AppTopBar active="holding">
      <template #status>
        {{ catalog.total ? `全集 ${catalog.total} 只` : '全集未就绪' }}
      </template>
    </AppTopBar>

    <AppPulseBar
      :estimable-count="overview.varietyCount ?? 0"
      :total-count="overview.varietyCount ?? 0"
      :market-mood="marketValueLabel"
      :next-note="catalog.syncTime ? `全集更新 ${shortTime(catalog.syncTime)}` : ''"
    />

    <div class="app-body">
      <AppSideRail
        section-label="持仓管理"
        :items="railItems"
        :active="activePane"
        footer-label="刷新基金全集"
        :footer-icon="ICONS.refresh"
        @select="onPaneSelect"
        @footer="onSyncCatalog"
      />

      <div class="app-stage">
        <main class="app-center">
          <div class="app-center__in">
            <div class="app-head">
              <div class="app-crumb">
                持仓 <span class="app-crumb__sl">/</span>
                <b class="app-crumb__b">{{ paneTitle }}</b>
              </div>
              <div class="app-eyebrow">Holdings</div>
              <h1 class="app-h1">{{ paneHeading }}</h1>
              <p class="app-lede">
                {{
                  activePane === 'entry'
                    ? '只输入基金或 ETF 代码，名称、类型与最新净值自动带出。多义代码会列出候选并要求确认，确认后写入本地品种注册表。'
                    : activePane === 'closed'
                      ? '全部卖出的品种会离开总览，在这里仍能看到累计买卖与最后变动日，历史记录照样可以更正或删除。'
                      : '按品种聚合的持有中份额、成本与收益，买入、卖出、转换与批次更正都在这里完成；新持仓请到「录入持仓」页。'
                }}
              </p>
              <div class="app-daybar">
                <AppButton size="sm" @click="goEntry">
                  {{ activePane === 'entry' ? '查看当前持仓' : '录入新持仓' }}
                </AppButton>
                <span class="app-daybar__meta">
                  {{
                    activePane === 'entry'
                      ? '录入完成会自动跳回持仓列表'
                      : '卖出支持填写实际成交日期，补录早前的卖出不会记成今天'
                  }}
                </span>
              </div>
            </div>

            <!-- 空状态引导：尚未录入任何持仓 -->
            <div v-if="emptyState" class="app-empty">
              <div class="app-empty__ico" v-html="ICONS.compass" />
              <b>尚未录入持仓</b>
              <p>录入第一只基金或 ETF 后，总览、预估与邮件才会开始工作。输入 6 位代码开始。</p>
              <button type="button" class="app-empty__btn" @click="goEntry">开始录入</button>
            </div>

            <HoldingEntryLookup
              v-show="activePane === 'entry'"
              :code="code"
              :looking="looking"
              :degraded="Boolean(disambig.degraded)"
              :stock-hint="disambig.stockHint"
              :candidates="candidates"
              :related="related"
              :selected="selected"
              :need-category="needCategory"
              :manual-category="manualCategory"
              :manual-index="manualIndex"
              :confirming="confirming"
              :entry-error="entryError"
              :category-error="categoryError"
              :index-error="indexError"
              @code-input="onCodeInput"
              @lookup="onLookup"
              @select="select"
              @pick-related="onPickRelated"
              @update-manual-category="manualCategory = $event"
              @update-manual-index="manualIndex = $event"
              @confirm="onConfirm"
            />

            <HoldingEntrySave
              v-if="picked"
              :picked="picked"
              :latest-label="pickedLatestLabel"
              :shares="shares"
              :cost-price="costPrice"
              :open-date="openDate"
              :saving="saving"
              :form-error="formError"
              @update-shares="shares = $event"
              @update-cost-price="costPrice = $event"
              @update-open-date="openDate = $event"
              @save="onSave"
              @reset="resetEntry"
            />

            <HoldingOverviewPanel
              v-show="activePane === 'list'"
              :overview="overview"
              @buy="openBuy"
              @sell="openSell"
              @convert="openConvert"
              @changes="openHistory"
              @batches="openBatches"
              @dividend="openDividend"
            />
          </div>

          <HoldingClosedPanel
            v-show="activePane === 'closed'"
            :items="closedItems"
            @changes="openHistory"
            @changed="refreshAfterClosedChange"
          />
        </main>

        <aside class="app-aside">
          <AppAsideBlock title="录入进度">
            <div class="app-steps">
              <div
                v-for="(step, index) in steps"
                :key="index"
                class="app-step"
                :class="{ 'app-step--on': step.done }"
              >
                <i>{{ index + 1 }}</i>
                <span>{{ step.label }}</span>
              </div>
            </div>
          </AppAsideBlock>

          <AppAsideBlock title="最近变动">
            <template #count>
              <span v-if="changes.length" class="app-count">{{ changes.length }}</span>
            </template>
            <div class="app-changes">
              <div v-if="!changes.length" class="app-changes__empty">暂无买入卖出记录</div>
              <div v-for="change in changes" :key="change.id" class="app-change">
                <span
                  class="app-change__type"
                  :class="
                    change.changeType === 'BUY' ? 'app-change__type--buy' : 'app-change__type--sell'
                  "
                >
                  {{ change.changeType === 'BUY' ? '买入' : '卖出' }}
                </span>
                <div class="app-change__tx">
                  <b>{{ change.varietyName ?? change.varietyKey }}</b>
                  <span>{{ fmt(change.shares) }} 份 · 净值 {{ fmt(change.unitPrice) }}</span>
                  <span v-if="change.openDate" class="app-change__bizdate">
                    {{ change.changeType === 'BUY' ? '买入' : '卖出' }} {{ change.openDate }}
                  </span>
                </div>
                <span class="app-change__time">{{ shortTime(change.createTime) }}</span>
              </div>
            </div>
          </AppAsideBlock>

          <AppAsideBlock title="数据来源">
            <div class="app-source">
              <b>{{ catalog.total ? '基金全集已就绪' : '基金全集未就绪' }}</b>
              {{
                catalog.syncTime ? `更新于 ${shortTime(catalog.syncTime)}` : '录入前请先刷新全集'
              }}
            </div>
          </AppAsideBlock>
        </aside>
      </div>
    </div>

    <!-- 查询失败弹窗：后端原因居中展示，需要使用者确认后继续 -->
    <div v-if="lookupError" class="app-mask" @click.self="lookupError = ''">
      <div class="app-dialog">
        <h3>未能带出身份</h3>
        <p class="app-dialog__meta">{{ lookupError }}</p>
        <div class="app-dialog__ops">
          <AppButton variant="primary" @click="lookupError = ''">知道了</AppButton>
        </div>
      </div>
    </div>

    <HoldingSellDialog
      v-if="selling"
      :item="selling"
      @close="selling = null"
      @saved="refreshHoldings"
    />

    <HoldingBuyDialog
      v-if="buying"
      :item="buying"
      @close="buying = null"
      @saved="refreshHoldings"
    />

    <HoldingConvertDialog
      v-if="converting"
      :item="converting"
      :targets="overview.items ?? []"
      @close="converting = null"
      @saved="refreshHoldings"
    />

    <HoldingHistoryDialog
      v-if="historyOf"
      :item="historyOf"
      @close="historyOf = null"
      @changed="refreshAfterHistoryChange"
    />

    <HoldingBatchDialog
      v-if="batchOf"
      :item="batchOf"
      @close="batchOf = null"
      @changed="refreshHoldings"
    />

    <HoldingDividendDialog
      v-if="dividendOf"
      :item="dividendOf"
      @close="dividendOf = null"
      @changed="refreshHoldings"
    />

    <MessageHost />
  </div>
</template>

<script setup lang="ts">
/** 持仓页入口：布局、页签切换、选中品种与顶层刷新协调 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  changes as holdingChanges,
  closed as holdingClosed,
  overview as holdingOverview,
} from '@/api/holdingController'
import {
  catalogStatus as catalogStatusApi,
  syncCatalog as syncCatalogApi,
} from '@/api/fundController'
import { ElMessage } from '@/ui/message'
import AppAsideBlock from '@/layout/AppAsideBlock.vue'
import AppPulseBar from '@/layout/AppPulseBar.vue'
import AppSideRail from '@/layout/AppSideRail.vue'
import AppTopBar from '@/layout/AppTopBar.vue'
import AppButton from '@/ui/AppButton.vue'
import MessageHost from '@/ui/MessageHost.vue'
import HoldingEntryLookup from '@/components/holding/HoldingEntryLookup.vue'
import HoldingEntrySave from '@/components/holding/HoldingEntrySave.vue'
import HoldingOverviewPanel from '@/components/holding/HoldingOverviewPanel.vue'
import HoldingClosedPanel from '@/components/holding/HoldingClosedPanel.vue'
import HoldingSellDialog from '@/components/holding/HoldingSellDialog.vue'
import HoldingBuyDialog from '@/components/holding/HoldingBuyDialog.vue'
import HoldingConvertDialog from '@/components/holding/HoldingConvertDialog.vue'
import HoldingHistoryDialog from '@/components/holding/HoldingHistoryDialog.vue'
import HoldingBatchDialog from '@/components/holding/HoldingBatchDialog.vue'
import HoldingDividendDialog from '@/components/holding/HoldingDividendDialog.vue'
import { ICONS } from '@/components/holding/holdingIcons'
import { fmt, fmtMoney, shortTime } from '@/components/holding/holdingFormat'
import type {
  HoldingBatchOf,
  HoldingOverviewDisplay,
  HoldingVarietyDisplay,
} from '@/components/holding/holdingTypes'
import { useHoldingEntry } from '@/composables/holding/useHoldingEntry'

/** 侧栏锚点：默认展示当前持仓，录入是独立页面 */
const railItems = [
  { key: 'list', label: '当前持仓', icon: ICONS.list! },
  { key: 'closed', label: '已清仓', icon: ICONS.archive! },
  { key: 'entry', label: '录入持仓', icon: ICONS.search! },
]

/** 路由，用于在「当前持仓」与「录入持仓」两个地址间切换 */
const route = useRoute()
const router = useRouter()

/** 当前侧栏页，从路由初始化，/holding/entry 直接落到录入页 */
const activePane = ref(route.name === 'holding-entry' ? 'entry' : 'list')

/** 基金全集状态 */
const catalog = ref<API.FundCatalogStatusVO>({})
/** 持仓总览 */
const overview = ref<HoldingOverviewDisplay>({})
/** 最近变动历史 */
const changes = ref<API.HoldingChangeVO[]>([])
/** 已清仓品种列表 */
const closedItems = ref<HoldingVarietyDisplay[]>([])

/** 卖出、加仓、转换、历史、批次与分红弹层的选中项 */
const selling = ref<HoldingVarietyDisplay | null>(null)
const buying = ref<HoldingVarietyDisplay | null>(null)
const converting = ref<HoldingVarietyDisplay | null>(null)
const historyOf = ref<HoldingVarietyDisplay | null>(null)
const batchOf = ref<HoldingBatchOf | null>(null)
const dividendOf = ref<HoldingVarietyDisplay | null>(null)

/** 切换侧栏页并同步地址，录入与持仓是两个独立入口 */
function onPaneSelect(key: string | number): void {
  const pane = String(key)
  activePane.value = pane
  void router.push({ name: pane === 'entry' ? 'holding-entry' : 'holding' })
  // 已清仓列表独立于总览，切进去时现拉一次
  if (pane === 'closed') {
    void loadClosed()
  }
}

/** 头部按钮：在两个页面间往返 */
function goEntry(): void {
  onPaneSelect(activePane.value === 'entry' ? 'list' : 'entry')
}

// 直达 /holding 时同步回列表页，浏览器前进后退也跟随
watch(
  () => route.name,
  (name) => {
    activePane.value = name === 'holding-entry' ? 'entry' : 'list'
  },
)

/** 拉取页面全部数据 */
async function loadAll(): Promise<void> {
  const [statusResult, overviewResult, changesResult] = await Promise.allSettled([
    catalogStatusApi(),
    holdingOverview(),
    holdingChanges({}),
  ])
  if (statusResult.status === 'fulfilled') {
    catalog.value = statusResult.value.data ?? {}
  }
  if (overviewResult.status === 'fulfilled') {
    // 生成的 typings 里批次 id 是 number，而后端已改为字符串下发，这里的转换只是对齐类型
    overview.value = (overviewResult.value.data ?? {}) as HoldingOverviewDisplay
  }
  if (changesResult.status === 'fulfilled') {
    changes.value = (changesResult.value.data ?? []).slice(0, 8)
  }
}

/** 拉取已清仓品种 */
async function loadClosed(): Promise<void> {
  try {
    const result = await holdingClosed()
    closedItems.value = (result.data ?? []) as HoldingVarietyDisplay[]
  } catch {
    closedItems.value = []
  }
}

/** 刷新基金全集 */
async function onSyncCatalog(): Promise<void> {
  try {
    const result = await syncCatalogApi()
    ElMessage.success(`基金全集已刷新，共 ${result.data?.total ?? 0} 只`)
    const status = await catalogStatusApi()
    catalog.value = status.data ?? {}
  } catch {
    // request 层已弹出错误
  }
}

/** 首次建仓保存后回到总览并刷新 */
async function onHoldingSaved(): Promise<void> {
  await loadAll()
  onPaneSelect('list')
}

/** 交易成功后刷新总览与侧栏 */
function refreshHoldings(): void {
  void loadAll()
}

/** 变动更正或删除后刷新总览，已清仓页同时刷新 */
async function refreshAfterHistoryChange(): Promise<void> {
  await loadAll()
  if (activePane.value === 'closed') {
    await loadClosed()
  }
}

/** 已清仓页清理后同时刷新总览与清仓列表 */
async function refreshAfterClosedChange(): Promise<void> {
  await loadAll()
  await loadClosed()
}

const {
  code,
  looking,
  disambig,
  selected,
  picked,
  confirming,
  manualCategory,
  manualIndex,
  shares,
  costPrice,
  openDate,
  saving,
  entryError,
  categoryError,
  indexError,
  formError,
  lookupError,
  candidates,
  related,
  needCategory,
  steps,
  onCodeInput,
  onLookup,
  select,
  onPickRelated,
  onConfirm,
  onSave,
  resetEntry,
} = useHoldingEntry({ onSaved: onHoldingSaved })

/** 打开卖出弹层 */
function openSell(item: HoldingVarietyDisplay): void {
  selling.value = item
}

/** 打开加仓弹层 */
function openBuy(item: HoldingVarietyDisplay): void {
  buying.value = item
}

/** 打开转换弹层 */
function openConvert(item: HoldingVarietyDisplay): void {
  converting.value = item
}

/** 打开单品种变动历史 */
function openHistory(item: HoldingVarietyDisplay): void {
  historyOf.value = item
}

/** 打开批次更正弹层，批次主键按字符串形态对齐 */
function openBatches(item: HoldingVarietyDisplay): void {
  batchOf.value = item as HoldingBatchOf
}

/** 打开分红明细弹层 */
function openDividend(item: HoldingVarietyDisplay): void {
  dividendOf.value = item
}

/** 当前页签的中文标题，面包屑与标题共用 */
const paneTitle = computed(() => {
  if (activePane.value === 'entry') {
    return '录入'
  }
  return activePane.value === 'closed' ? '已清仓' : '总览'
})

/** 当前页签的页面标题 */
const paneHeading = computed(() => {
  if (activePane.value === 'entry') {
    return '录入持仓'
  }
  return activePane.value === 'closed' ? '已清仓品种' : '当前持仓'
})

/** 市值摘要，用于行情条 */
const marketValueLabel = computed(() => {
  const items = overview.value.items ?? []
  if (!items.length) {
    return '—'
  }
  const day = overview.value.totalDailyProfitLoss
  const base = `市值 ${fmtMoney(overview.value.totalMarketValue)}`
  if (day == null) {
    return base
  }
  return `${base} · 今日 ${day > 0 ? '+' : ''}${fmtMoney(day)}`
})

/** 已确认品种的最新价说明 */
const pickedLatestLabel = computed(() => {
  const item = overview.value.items?.find((row) => row.varietyKey === picked.value?.varietyKey)
  if (!item?.latestPrice) {
    return ''
  }
  return `${item.priceSource ?? '最新价'} ${fmt(item.latestPrice)}`
})

/** 页面是否处于空状态：无持仓且未开始录入 */
const emptyState = computed(
  () => (overview.value.varietyCount ?? 0) === 0 && !picked.value && candidates.value.length === 0,
)

onMounted(() => {
  void loadAll()
  // 已清仓数量在侧栏不显示，但进来就拉一次，切页签时不用等
  void loadClosed()
})
</script>

<style scoped src="../components/holding/holding-page.css"></style>

<style scoped src="../components/holding/holding-dialogs.css"></style>
