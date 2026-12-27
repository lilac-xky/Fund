<template>
  <AppGroup title="持仓当日预估" code="ESTIMATE" :meta="meta" :meta-ok="metaOk">
    <template #icon>
      <span v-html="OVERVIEW_ICONS.compass" />
    </template>

    <div v-if="!items.length" class="app-listempty">
      当前没有可给出预估的基金，原因见下方「不可预估」区块。
    </div>

    <div v-else class="app-table">
      <div class="app-table__head">
        <span class="col-name">基金</span>
        <span class="col-type">类型</span>
        <span class="col-change">当日预估</span>
        <span class="col-confidence">可信度</span>
        <span class="col-note">误差说明</span>
      </div>
      <div v-for="item in items" :key="item.varietyKey" class="app-table__row">
        <div class="col-name">
          <b class="app-name">{{ item.varietyName ?? item.varietyKey }}</b>
          <span class="app-code">{{ item.varietyCode }} · {{ item.branchLabel }}</span>
        </div>
        <div class="col-type">
          <span
            class="app-tag"
            :style="{
              color: categoryColor(item.category),
              boxShadow: `inset 0 0 0 1px ${categoryColor(item.category)}`,
            }"
          >
            {{ item.categoryLabel }}
          </span>
        </div>
        <div class="col-change">
          <span
            v-if="item.estimatedChange !== null && item.estimatedChange !== undefined"
            class="app-change"
            :class="toneClass(item.estimatedChange)"
          >
            {{ signedPercent(item.estimatedChange) }}
          </span>
          <span v-else class="app-direction" :class="toneClass(directionTone(item))">
            <b class="app-direction__v">{{ item.directionLabel ?? '—' }}</b>
            <em v-if="item.intervalLow !== null && item.intervalHigh !== null" class="app-interval">
              <span class="app-interval__bound">{{ signedPercent(item.intervalLow) }}</span>
              <span class="app-interval__sep">~</span>
              <span class="app-interval__bound">{{ signedPercent(item.intervalHigh) }}</span>
            </em>
          </span>
        </div>
        <div class="col-confidence">
          <span class="app-tier" :style="{ color: tierColor(item.tier) }">
            {{ item.tier }} 档 · {{ item.confidenceLabel }}
          </span>
        </div>
        <div class="col-note">
          <span v-for="(remark, index) in item.remarks ?? []" :key="index" class="app-remark">
            {{ remark }}
          </span>
        </div>
      </div>
    </div>

    <div class="app-foot">
      <span>整体预估 {{ signedPercent(overallChange) }}，只统计 A 档 {{ overallCount }} 只</span>
      <span v-if="overallNote" class="app-foot__note">
        {{ overallNote }}
      </span>
      <span v-if="mixedCount" class="app-foot__note">
        其中混合型 {{ mixedCount }} 只只给方向与区间，不给单一数字
      </span>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 早盘预估摘要：逐只展示当日预估、档位与误差说明，并汇总整体口径 */
import AppGroup from '@/ui/AppGroup.vue'
import { categoryColor, signedPercent, tierColor, toneClass } from '@/utils/format'
import { OVERVIEW_ICONS } from './icons'

defineProps<{
  /** 可预估的基金 */
  items: API.EstimateVO[]
  /** 分组右上角状态 */
  meta: string
  /** 状态点是否为正常色 */
  metaOk: boolean
  /** 整体预估涨跌幅，只统计 A 档 */
  overallChange: number | null
  /** 参与整体统计的只数 */
  overallCount: number
  /** 混合型只数 */
  mixedCount: number
  /** 整体涨跌口径说明 */
  overallNote?: string
}>()

/** 方向转成可用于上色的数值 */
function directionTone(item: API.EstimateVO): number | null {
  if (item.direction === 'UP') {
    return 1
  }
  if (item.direction === 'DOWN') {
    return -1
  }
  return 0
}
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-table {
  padding: 4px 0;
}

.app-table__head {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--hair-2);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--t4);
}

.app-table__row {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--hair);
}

.app-table__row:last-of-type {
  border-bottom: 0;
}

.col-name {
  flex: 1.5;
  min-width: 0;
}

.col-type {
  flex: none;
  width: 56px;
}

.col-change {
  flex: none;
  width: 118px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.col-confidence {
  flex: none;
  width: 78px;
}

.col-note {
  flex: 1.4;
  min-width: 0;
}

.app-name {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--t1);
}

.app-tag {
  display: inline-flex;
  align-items: center;
  height: 18px;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 600;
  white-space: nowrap;
}

.app-change {
  font-size: 15px;
  font-weight: 650;
  letter-spacing: -0.02em;
}

.app-direction {
  display: inline-flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 3px;
}

.app-direction__v {
  font-size: 13.5px;
  font-weight: 650;
}

/* 区间两端都要能看清正负号，负数不再缩成六号字 */
.app-interval {
  display: inline-flex;
  align-items: baseline;
  gap: 2px;
  font-size: 11.5px;
  font-style: normal;
  font-weight: 500;
  white-space: nowrap;
  color: var(--t2);
}

.app-interval__bound {
  font-variant-numeric: tabular-nums;
}

.app-interval__sep {
  color: var(--t4);
  font-size: 10px;
}

.app-tier {
  font-size: 10.5px;
  font-weight: 600;
  white-space: nowrap;
}

.app-remark {
  display: block;
  font-size: 10.5px;
  line-height: 1.55;
  color: var(--t3);
}

.app-remark + .app-remark {
  margin-top: 2px;
}

.app-foot {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 14px;
  padding: 11px 0 6px;
  border-top: 1px solid var(--hair-2);
  font-size: 11.5px;
  color: var(--t2);
}

.app-foot__note {
  color: var(--t4);
}
</style>
