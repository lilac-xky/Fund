<template>
  <div class="app-trend">
    <div class="app-trend__head">
      <b>{{ item.name }}</b>
      <span class="app-code">{{ item.symbol }}</span>
      <span class="app-trend__chg" :class="toneClass(item.change)">
        {{ signedPercent(item.change) }}
      </span>
    </div>
    <!-- 这里的数字是对标标的自己的涨跌，不是持仓基金的净值涨跌，必须写清 -->
    <p v-if="item.funds.length" class="app-trend__who">用于预估：{{ item.funds.join('、') }}</p>
    <AppSparkline :points="item.points" :tone="item.change" />
    <div class="app-trend__metrics">
      <span>
        <i>MA20</i>
        {{ plain(item.ma20) }}
      </span>
      <span>
        <i>RSI</i>
        {{ plain(item.rsi, 1) }}
      </span>
      <span>
        <i>MACD</i>
        {{ plain(item.macdBar, 3) }}
      </span>
    </div>
    <p class="app-trend__note">{{ item.maNote }}</p>
  </div>
</template>

<script setup lang="ts">
/** 单条指数 / ETF 走势卡：缩略走势、当日涨跌、均线与指标读数 */
import AppSparkline from '@/ui/AppSparkline.vue'
import type { TrendItem } from '@/services/overview'
import { plain, signedPercent, toneClass } from '@/utils/format'

defineProps<{
  /** 持仓相关的一条走势 */
  item: TrendItem
}>()
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-trend {
  padding: 12px 14px;
  border: 1px solid var(--hair);
  border-radius: 11px;
  background: var(--inp-bg);
}

.app-trend__head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 6px;
}

.app-trend__head b {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  font-weight: 600;
  color: var(--t1);
}

.app-trend__chg {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
  font-size: 12.5px;
  font-weight: 650;
}

.app-trend__metrics {
  display: flex;
  gap: 12px;
  margin-top: 6px;
  font-variant-numeric: tabular-nums;
  font-size: 11px;
  color: var(--t2);
}

.app-trend__metrics i {
  margin-right: 3px;
  font-style: normal;
  font-size: 9.5px;
  font-weight: 700;
  letter-spacing: 0.05em;
  color: var(--t4);
}

.app-trend__note {
  margin-top: 6px;
  font-size: 10.5px;
  color: var(--t3);
}

/* 说明这条曲线服务的是哪几只持仓基金，避免把指数涨跌误读成基金涨跌 */
.app-trend__who {
  margin-bottom: 6px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10.5px;
  color: var(--t4);
}
</style>
