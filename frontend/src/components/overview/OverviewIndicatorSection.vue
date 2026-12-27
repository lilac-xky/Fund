<template>
  <AppGroup title="技术指标状态" code="INDICATOR" :meta="meta" meta-ok>
    <template #icon>
      <span v-html="OVERVIEW_ICONS.indicator" />
    </template>

    <div class="app-params">
      <span>RSI 周期 {{ indicatorParams.rsiPeriod }}</span>
      <span>
        MACD {{ indicatorParams.macdFast }}/{{ indicatorParams.macdSlow }}/{{
          indicatorParams.macdSignal
        }}
      </span>
    </div>

    <div v-if="!trends.length" class="app-listempty">日线未取到，指标暂不可算。</div>

    <div v-else class="app-indicators">
      <div v-for="item in trends" :key="item.symbol" class="app-indicator">
        <span class="app-indicator__name">{{ item.name }}</span>
        <span class="app-indicator__sig" :class="indicatorTone(item)">
          {{ indicatorText(item) }}
        </span>
      </div>
    </div>

    <p class="app-disclaimer">
      指标由本页按已取到的日线现算，与行情软件可能有细微差异。日线现已带回开高低价， KDJ
      的完整计算与信号参与提醒在后端 `/indicator` 接口，本页只展示 RSI 与 MACD 的当前状态；
      需要三指标一致的口径请以指标接口的返回为准。
    </p>
  </AppGroup>
</template>

<script setup lang="ts">
/** 午盘指标区：按已取到的日线现算并列出 RSI、MACD 与均线位置状态 */
import { computed } from 'vue'
import AppGroup from '@/ui/AppGroup.vue'
import type { IndicatorParams } from '@/services/indicators'
import type { TrendItem } from '@/services/overview'
import { OVERVIEW_ICONS } from './icons'

const props = defineProps<{
  /** 持仓相关指数 / ETF 的走势 */
  trends: TrendItem[]
  /** 日线最新日期，空串表示未取到 */
  trendAsOf: string
  /** 指标参数，取不到时服务层已回落内置默认值 */
  indicatorParams: IndicatorParams
}>()

/** 分组右上角状态 */
const meta = computed(() =>
  props.trendAsOf ? `按 ${props.trendAsOf} 及之前日线现算` : '待日线返回',
)

/** 指标状态文案 */
function indicatorText(item: TrendItem): string {
  if (item.rsi === null) {
    return '样本不足'
  }
  const parts: string[] = []
  if (item.rsi >= 70) {
    parts.push('RSI 超买')
  } else if (item.rsi <= 30) {
    parts.push('RSI 超卖')
  } else {
    parts.push('RSI 中性')
  }
  if (item.macdBar !== null) {
    parts.push(item.macdBar >= 0 ? 'MACD 红柱' : 'MACD 绿柱')
  }
  if (item.ma20 !== null && item.latestClose !== null) {
    parts.push(item.latestClose >= item.ma20 ? '在 MA20 上' : '在 MA20 下')
  }
  return parts.join(' · ')
}

/** 指标状态配色，超买与超卖都提示注意，中性走正文色 */
function indicatorTone(item: TrendItem): string {
  if (item.rsi === null) {
    return 'tone-flat'
  }
  if (item.rsi >= 70 || item.rsi <= 30) {
    return 'tone-warn'
  }
  return 'tone-flat'
}
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-params {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  padding: 10px 0 6px;
  font-size: 11px;
  color: var(--t4);
}

.app-indicators {
  padding: 4px 0;
}

.app-indicator {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 9px 0;
  border-bottom: 1px solid var(--hair);
  font-size: 11.5px;
}

.app-indicator:last-child {
  border-bottom: 0;
}

.app-indicator__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--t1);
}

.app-indicator__sig {
  flex: none;
  font-size: 11px;
}
</style>
