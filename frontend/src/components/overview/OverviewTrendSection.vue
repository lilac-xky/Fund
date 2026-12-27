<template>
  <AppGroup
    title="持仓对标的指数 / ETF 走势"
    code="TREND"
    :meta="meta"
    :meta-ok="Boolean(trendAsOf)"
  >
    <template #icon>
      <span v-html="OVERVIEW_ICONS.trend" />
    </template>

    <div v-if="!trends.length" class="app-listempty">
      尚未取到持仓相关指数的日线，稍后重试或点左下角刷新。
    </div>

    <div v-else class="app-trends">
      <OverviewTrendCard v-for="item in trends" :key="item.symbol" :item="item" />
    </div>

    <p class="app-disclaimer">
      卡片标题是对标指数或 ETF 的名称与代码，右侧百分比是指数自己的当日涨跌，
      不是基金净值涨跌。基金的当日预估见「早盘」页，两者口径不同，不要混用。
    </p>
  </AppGroup>
</template>

<script setup lang="ts">
/** 午盘走势区：列出持仓相关指数 / ETF 的走势卡，并标明日线日期 */
import { computed } from 'vue'
import AppGroup from '@/ui/AppGroup.vue'
import type { TrendItem } from '@/services/overview'
import { OVERVIEW_ICONS } from './icons'
import OverviewTrendCard from './OverviewTrendCard.vue'

const props = defineProps<{
  /** 持仓相关指数 / ETF 的走势 */
  trends: TrendItem[]
  /** 日线最新日期，空串表示未取到 */
  trendAsOf: string
}>()

/** 分组右上角状态 */
const meta = computed(() => (props.trendAsOf ? `日线截至 ${props.trendAsOf}` : '日线未取到'))
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-trends {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding: 12px 0 6px;
}

@media (max-width: 720px) {
  .app-trends {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
