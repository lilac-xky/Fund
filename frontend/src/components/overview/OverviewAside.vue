<template>
  <aside class="app-aside">
    <AppAsideBlock title="数据截止">
      <div class="app-source">
        <b>{{ showingCache ? '本地缓存' : '本次请求' }}</b>
        补取于 {{ dataAsOf }}<br />
        行情日期 {{ quoteDate }}
      </div>
    </AppAsideBlock>

    <OverviewMarketMoodBlock :market-mood="marketMood" :mood-hint="moodHint" />

    <AppAsideBlock title="预估口径">
      <ul class="app-rules">
        <li v-for="(rule, index) in rules" :key="index">{{ rule }}</li>
      </ul>
    </AppAsideBlock>

    <OverviewHoldingsSummary
      :total-count="totalCount"
      :estimable-count="estimableCount"
      :unavailable-count="unavailableCount"
      :catalog="catalog"
    />
  </aside>
</template>

<script setup lang="ts">
/** 总览页右栏：数据截止、整体冷暖、预估口径与持仓概览 */
import AppAsideBlock from '@/layout/AppAsideBlock.vue'
import OverviewHoldingsSummary from './OverviewHoldingsSummary.vue'
import OverviewMarketMoodBlock from './OverviewMarketMoodBlock.vue'

defineProps<{
  /** 是否正在展示缓存 */
  showingCache: boolean
  /** 当前展示数据的补取时间 */
  dataAsOf: string
  /** 行情日期 */
  quoteDate: string
  /** 整体冷暖 */
  marketMood: string
  /** 冷暖的一句话解释 */
  moodHint: string
  /** 持仓只数 */
  totalCount: number
  /** 可预估只数 */
  estimableCount: number
  /** 不可预估只数 */
  unavailableCount: number
  /** 基金全集状态 */
  catalog: API.FundCatalogStatusVO
}>()

/** 全站通用口径，右栏常驻，避免每次都重新解释 */
const rules = [
  '预估基于季度披露的重仓股与指数推算，与实际净值存在误差',
  '股票型 / 场内 ETF / 红利 / 黄金按 0.3 个百分点验收，债券型单独分档',
  '混合型不承诺点估计，只给方向与区间，主动调仓频繁',
  '取不到行情时不显示任何推算数字，宁可空着',
]
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-rules {
  padding-left: 15px;
  font-size: 11px;
  line-height: 1.7;
  color: var(--t3);
}

.app-rules li + li {
  margin-top: 5px;
}
</style>
