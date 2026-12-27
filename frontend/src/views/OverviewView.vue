<template>
  <div class="app-page">
    <div class="app-atmos">
      <div class="app-atmos__a" />
      <div class="app-atmos__b" />
    </div>

    <AppTopBar active="overview">
      <template #status>
        {{ store.isOffline ? '离线，显示缓存' : store.refreshing ? '刷新中…' : '在线' }}
      </template>
    </AppTopBar>

    <AppPulseBar
      :estimated-change="store.overallChange"
      :estimable-count="store.estimableCount"
      :total-count="store.totalCount"
      :market-mood="store.marketMood"
      :indexes="store.indexes"
      :market-value="store.payload.holding.totalMarketValue"
      :data-as-of="dataAsOfLabel"
      :next-note="pulseNote"
      :track="store.track"
    />

    <div class="app-body">
      <AppSideRail
        section-label="盘中视角"
        :items="railItems"
        :active="activePane"
        footer-label="强制重算预估"
        :footer-icon="OVERVIEW_ICONS.refresh"
        @select="selectPane"
        @footer="onRefresh"
      />

      <div class="app-stage">
        <main class="app-center">
          <div class="app-center__in">
            <OverviewHeading :pane="activePane" />
            <OverviewStatusNotices
              :offline="store.isOffline"
              :showing-cache="store.showingCache"
              :data-as-of="store.dataAsOf"
              :failures="failures"
            />
            <OverviewEmptyState :loading="store.loading" :empty="emptyState" />

            <template v-if="!store.loading && !emptyState">
              <OverviewEstimateSummary
                v-show="activePane === 'morning'"
                :items="items"
                :meta="estimateMeta"
                :meta-ok="!store.payload.estimate.degraded"
                :overall-change="store.overallChange"
                :overall-count="overallCount"
                :mixed-count="mixedCount"
                :overall-note="store.payload.estimate.overallNote"
              />
              <OverviewUnavailableList
                v-show="activePane === 'morning'"
                :items="unavailableItems"
              />
              <OverviewTrendSection
                v-show="activePane === 'noon'"
                :trends="store.trends"
                :trend-as-of="store.trendAsOf"
              />
              <OverviewIndicatorSection
                v-show="activePane === 'noon'"
                :trends="store.trends"
                :trend-as-of="store.trendAsOf"
                :indicator-params="store.payload.indicatorParams"
              />
              <OverviewPendingSections v-show="activePane === 'noon'" />
            </template>
          </div>
        </main>

        <OverviewAside
          :showing-cache="store.showingCache"
          :data-as-of="store.dataAsOf"
          :quote-date="store.quoteDate"
          :market-mood="store.marketMood"
          :mood-hint="moodHint"
          :total-count="store.totalCount"
          :estimable-count="store.estimableCount"
          :unavailable-count="store.unavailableItems.length"
          :catalog="store.payload.catalog"
        />
      </div>
    </div>

    <MessageHost />
  </div>
</template>

<script setup lang="ts">
/** 总览页：组合预估摘要、持仓概览与午盘行情图表，断网时回放缓存 */
import OverviewAside from '@/components/overview/OverviewAside.vue'
import OverviewEmptyState from '@/components/overview/OverviewEmptyState.vue'
import OverviewEstimateSummary from '@/components/overview/OverviewEstimateSummary.vue'
import OverviewHeading from '@/components/overview/OverviewHeading.vue'
import OverviewIndicatorSection from '@/components/overview/OverviewIndicatorSection.vue'
import OverviewPendingSections from '@/components/overview/OverviewPendingSections.vue'
import OverviewStatusNotices from '@/components/overview/OverviewStatusNotices.vue'
import OverviewTrendSection from '@/components/overview/OverviewTrendSection.vue'
import OverviewUnavailableList from '@/components/overview/OverviewUnavailableList.vue'
import { OVERVIEW_ICONS } from '@/components/overview/icons'
import { useOverviewPage } from '@/composables/overview/useOverviewPage'
import AppPulseBar from '@/layout/AppPulseBar.vue'
import AppSideRail from '@/layout/AppSideRail.vue'
import AppTopBar from '@/layout/AppTopBar.vue'
import MessageHost from '@/ui/MessageHost.vue'

const {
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
} = useOverviewPage()

/** 侧栏锚点 */
const railItems = [
  { key: 'morning', label: '早盘总览', icon: OVERVIEW_ICONS.compass },
  { key: 'noon', label: '午盘延续', icon: OVERVIEW_ICONS.trend },
]
</script>
