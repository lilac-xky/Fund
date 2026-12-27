<template>
  <AppGroup title="当前持仓" code="LIST" :meta="overview.notice ?? ''" :meta-ok="!overview.notice">
    <template #icon>
      <span v-html="ICONS.list" />
    </template>

    <div v-if="!overview.items?.length" class="app-listempty">
      还没有持有中的持仓，切到「录入」开始第一笔。
    </div>

    <div v-else class="app-rows">
      <div v-for="item in overview.items" :key="item.varietyKey" class="app-row">
        <div class="app-row__head">
          <div class="app-row__id">
            <b class="app-row__name">{{ item.varietyName ?? item.varietyKey }}</b>
            <span class="app-row__key"> {{ item.varietyCode }} · {{ item.categoryLabel }} </span>
            <span v-if="item.confirmed === false" class="app-row__unknown">类型待确认</span>
            <span
              v-if="item.dividendMethod === 'REINVEST'"
              class="app-row__unknown"
              title="分红折成份额，不再单列现金"
            >
              红利再投
            </span>
          </div>
          <div class="app-row__ops">
            <AppButton size="sm" @click="emit('buy', item)">买入</AppButton>
            <AppButton size="sm" @click="emit('sell', item)">卖出</AppButton>
            <AppButton size="sm" @click="emit('convert', item)">转换</AppButton>
            <AppButton size="sm" @click="emit('changes', item)">变动</AppButton>
            <AppButton size="sm" @click="emit('batches', item)">改批次</AppButton>
          </div>
        </div>
        <!-- 每个数字都带标签，不让人猜「+2.01」是金额还是百分比 -->
        <div class="app-row__grid">
          <div class="app-cell">
            <span class="app-cell__k">总收益（含分红）</span>
            <b class="app-cell__v" :class="toneClass(item.totalProfitLoss)">
              {{ signedMoney(item.totalProfitLoss) }}
            </b>
            <span class="app-cell__sub" :class="toneClass(item.totalProfitRate)">
              {{ signedPercent(item.totalProfitRate) }}
            </span>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">今日收益</span>
            <b class="app-cell__v" :class="toneClass(item.dailyProfitLoss)">
              {{ signedMoney(item.dailyProfitLoss) }}
            </b>
            <span class="app-cell__sub" :class="toneClass(item.dailyChangePercent)">
              {{ signedPercent(item.dailyChangePercent) }}
            </span>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">市值</span>
            <b class="app-cell__v">{{ fmtMoney(item.marketValue) }}</b>
            <span class="app-cell__sub">{{ fmt(item.totalShares) }} 份</span>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">成本</span>
            <b class="app-cell__v">{{ fmtMoney(item.costAmount) }}</b>
            <span class="app-cell__sub">{{ fmt(item.avgCostPrice) }} 元/份</span>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">最新净值</span>
            <b class="app-cell__v">{{ fmt(item.latestPrice) }}</b>
            <span class="app-cell__sub">{{ item.latestPriceDate ?? '—' }}</span>
          </div>
          <div class="app-cell">
            <span class="app-cell__k">现金分红</span>
            <b class="app-cell__v" :class="item.dividendMethod === 'REINVEST' ? '' : 'app-tone-up'">
              {{ item.dividendMethod === 'REINVEST' ? '折份额' : fmtMoney(item.dividendAmount) }}
            </b>
            <button
              v-if="item.dividendDetails?.length"
              type="button"
              class="app-cell__link"
              title="按每笔除息发生时实际持有的份额计算，已计入总收益"
              @click="emit('dividend', item)"
            >
              {{ item.dividendDetails.length }} 次除息
            </button>
            <span v-else class="app-cell__sub">无除息</span>
          </div>
        </div>
      </div>
      <div v-if="overview.items?.length" class="app-total">
        成本合计 <b>{{ fmtMoney(totalCost) }}</b> <span>市值合计</span>
        <b>{{ fmtMoney(overview.totalMarketValue) }}</b>
        <span :class="toneClass(totalProfitLoss)">总收益</span>
        <b :class="toneClass(totalProfitLoss)">{{ signedMoney(totalProfitLoss) }}</b>
        <span :class="toneClass(totalProfitRate)">({{ signedPercent(totalProfitRate) }})</span>
        <span :class="toneClass(overview.totalDailyProfitLoss)">今日收益</span>
        <b :class="toneClass(overview.totalDailyProfitLoss)">
          {{ signedMoney(overview.totalDailyProfitLoss) }}
        </b>
      </div>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 当前持仓总览：按品种展示收益与业务操作入口 */
import { computed } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { ICONS } from './holdingIcons'
import { fmt, fmtMoney, signedMoney, signedPercent, toneClass } from './holdingFormat'
import type { HoldingOverviewDisplay, HoldingVarietyDisplay } from './holdingTypes'

const props = defineProps<{
  overview: HoldingOverviewDisplay
}>()

const emit = defineEmits<{
  (event: 'buy', item: HoldingVarietyDisplay): void
  (event: 'sell', item: HoldingVarietyDisplay): void
  (event: 'convert', item: HoldingVarietyDisplay): void
  (event: 'changes', item: HoldingVarietyDisplay): void
  (event: 'batches', item: HoldingVarietyDisplay): void
  (event: 'dividend', item: HoldingVarietyDisplay): void
}>()

/** 成本合计，用后端汇总值，缺省时按逐只累加兜底 */
const totalCost = computed(
  () =>
    props.overview.totalCostAmount ??
    (props.overview.items ?? []).reduce((sum, item) => sum + (item.costAmount ?? 0), 0),
)

/** 含分红的总收益合计，与支付宝「持有收益」同口径 */
const totalProfitLoss = computed(
  () =>
    props.overview.totalProfitLoss ??
    (props.overview.items ?? []).reduce((sum, item) => sum + (item.totalProfitLoss ?? 0), 0),
)

const totalProfitRate = computed(() =>
  props.overview.totalProfitRate != null
    ? props.overview.totalProfitRate
    : totalCost.value > 0
      ? (totalProfitLoss.value / totalCost.value) * 100
      : 0,
)
</script>

<style scoped src="./holding-rows.css"></style>
