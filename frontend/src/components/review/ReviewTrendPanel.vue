<template>
  <AppGroup title="误差趋势" code="TREND" meta="点一只基金看近期误差序列">
    <template #icon>
      <span v-html="REVIEW_ICONS.trend" />
    </template>

    <div class="app-pickers">
      <button
        v-for="row in doneRows"
        :key="row.varietyKey"
        type="button"
        class="app-picker"
        :class="{ 'app-picker--on': trendKey === row.varietyKey }"
        @click="showTrend(row.varietyKey)"
      >
        {{ row.varietyName ?? row.varietyKey }}
      </button>
    </div>

    <div v-if="!doneRows.length" class="app-listempty">还没有已校准的基金，无法展示误差趋势。</div>

    <div v-else-if="!trendKey" class="app-listempty">
      选择上方任意一只基金，查看它近期的误差序列。
    </div>

    <div v-else class="app-trendbox">
      <div class="app-trendbox__head">
        <b>{{ trendTitle }}</b>
        <span class="app-code">{{ trendSeries.length }} 期</span>
      </div>

      <div v-if="trendLoading" class="app-listempty">读取中…</div>
      <div v-else-if="trendSeries.length < 2" class="app-listempty">
        样本不足两期，还画不出趋势。继续每日校准后会自动累积。
      </div>

      <template v-else>
        <AppSparkline :points="trendPoints" :tone="0" />
        <div class="app-zeroaxis" />
        <div class="app-trendbox__list">
          <div
            v-for="point in trendSeries.slice().reverse()"
            :key="point.tradeDate"
            class="app-trendpoint"
          >
            <span class="app-trendpoint__d">{{ point.tradeDate }}</span>
            <span class="app-trendpoint__v">
              预估 {{ signedPercent(point.estimatedChange) }} · 实际
              <span :class="toneClass(point.actualChange)">
                {{ signedPercent(point.actualChange) }}
              </span>
            </span>
            <span class="app-trendpoint__e" :class="point.overThreshold ? 'app-error' : ''">
              {{ signedPercent(point.errorValue) }}
            </span>
          </div>
        </div>
      </template>

      <p class="app-disclaimer">
        误差 = 预估 − 实际。折线以零为中线，向上是估高、向下是估低；
        连续偏离同一侧说明该基金的推算有系统性偏差，可考虑调整跟踪标的。
      </p>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 误差趋势：选择已校准基金，展示近期误差折线与逐日样本 */
import AppGroup from '@/ui/AppGroup.vue'
import AppSparkline from '@/ui/AppSparkline.vue'
import { useReviewTrend } from '@/composables/review/useReviewTrend'
import { signedPercent, toneClass } from '@/utils/format'
import { REVIEW_ICONS } from './reviewIcons'

const { doneRows, trendKey, trendLoading, trendSeries, trendTitle, trendPoints, reset, showTrend } =
  useReviewTrend()

defineExpose({ reset })
</script>

<style scoped src="./reviewShared.css"></style>

<style scoped>
.app-pickers {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  padding: 12px 0 8px;
}

.app-picker {
  height: 27px;
  padding: 0 11px;
  border: 1px solid var(--hair-2);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t2);
  font: inherit;
  font-size: 11.5px;
  cursor: pointer;
  transition:
    border-color 0.15s,
    box-shadow 0.15s;
}

.app-picker:hover {
  border-color: var(--hair-3);
}

.app-picker--on {
  border-color: var(--acc);
  box-shadow: 0 0 0 3px var(--acc-glow);
  color: var(--acc);
  font-weight: 600;
}

.app-trendbox {
  padding: 12px 0 6px;
}

.app-trendbox__head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 10px;
}

.app-trendbox__head b {
  font-size: 13px;
  font-weight: 600;
  color: var(--t1);
}

.app-zeroaxis {
  height: 1px;
  margin-top: -15px;
  margin-bottom: 14px;
  background: var(--hair-2);
}

.app-trendbox__list {
  padding-top: 4px;
}

.app-trendpoint {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 7px 0;
  border-bottom: 1px solid var(--hair);
  font-size: 11px;
}

.app-trendpoint:last-child {
  border-bottom: 0;
}

.app-trendpoint__d {
  flex: none;
  width: 88px;
  font-variant-numeric: tabular-nums;
  color: var(--t4);
}

.app-trendpoint__v {
  flex: 1;
  min-width: 0;
  font-variant-numeric: tabular-nums;
  color: var(--t2);
}

.app-trendpoint__e {
  flex: none;
  width: 70px;
  text-align: right;
  font-variant-numeric: tabular-nums;
  font-weight: 600;
}
</style>
