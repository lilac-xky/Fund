<template>
  <AppGroup title="预估与实际对照" code="COMPARE" :meta="compareMeta" :meta-ok="!overCount">
    <template #icon>
      <span v-html="REVIEW_ICONS.compare" />
    </template>

    <div class="app-table">
      <div class="app-table__head">
        <span class="col-name">基金</span>
        <span class="col-num">预估</span>
        <span class="col-num">实际</span>
        <span class="col-num">误差</span>
        <span class="col-verdict">判定</span>
        <span class="col-remark">说明</span>
      </div>
      <div
        v-for="row in rows"
        :key="row.varietyKey"
        class="app-table__row"
        :class="{ 'app-table__row--bad': row.overThreshold }"
      >
        <div class="col-name">
          <b class="app-name">{{ row.varietyName ?? row.varietyKey }}</b>
          <span class="app-code">
            {{ row.varietyCode ?? row.varietyKey }}
            <template v-if="row.categoryLabel"> · {{ row.categoryLabel }}</template>
          </span>
        </div>
        <div class="col-num">
          <span v-if="row.estimated !== null && row.estimated !== undefined">
            {{ signedPercent(row.estimated) }}
          </span>
          <span v-else-if="row.outputTier === 'B'" class="app-muted">方向区间</span>
          <span v-else-if="row.pending" class="app-muted">—</span>
          <span v-else class="app-muted">未给数字</span>
        </div>
        <div class="col-num">
          <span
            v-if="row.actual !== null && row.actual !== undefined"
            :class="toneClass(row.actual)"
          >
            {{ signedPercent(row.actual) }}
          </span>
          <span v-else class="app-muted">待公布</span>
        </div>
        <div class="col-num">
          <span
            v-if="row.error !== null && row.error !== undefined"
            :class="row.overThreshold ? 'app-error' : ''"
          >
            {{ signedPercent(row.error) }}
          </span>
          <span v-else class="app-muted">—</span>
        </div>
        <div class="col-verdict">
          <span v-if="row.pending" class="app-pill app-pill--pending">待校准</span>
          <span v-else-if="row.overThreshold" class="app-pill app-pill--bad">超阈值</span>
          <span v-else-if="row.category === 'MIXED'" class="app-pill" :class="mixedPill(row)">
            {{ mixedVerdict(row) }}
          </span>
          <span v-else class="app-pill app-pill--ok">合格</span>
        </div>
        <div class="col-remark">
          <span v-if="row.pending" class="app-remark app-remark--warn">
            {{ row.pendingReason ?? reasonOf(row.varietyKey) }}
          </span>
          <span v-else class="app-remark">
            阈值 {{ plain(row.threshold) }} 个百分点<template v-if="row.category === 'MIXED'">
              · 不参与点估计判定</template
            >
          </span>
          <span v-if="row.pending" class="app-remark app-remark--dim">
            净值公布后会自动补一次校准，不用手工干预
          </span>
        </div>
      </div>
    </div>

    <div class="app-foot">
      <span v-if="overCount" class="app-foot__warn">{{ overCount }} 只超阈值，已在上表标红</span>
      <span v-else-if="doneCount">全部在阈值内</span>
      <span v-if="pendingCount" class="app-foot__note">
        {{ pendingCount }} 只待校准，未参与统计
      </span>
      <span v-if="notice" class="app-foot__note">{{ notice }}</span>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 校准明细：逐只对照预估与实际，标出待校准、超阈值与混合型判定 */
import { computed } from 'vue'
import AppGroup from '@/ui/AppGroup.vue'
import type { ReviewRow } from '@/stores/review'
import { plain, signedPercent, toneClass } from '@/utils/format'
import { REVIEW_ICONS } from './reviewIcons'

const props = defineProps<{
  /** 当日逐只对照 */
  rows: ReviewRow[]
  /** 已校准只数 */
  doneCount: number
  /** 待校准只数 */
  pendingCount: number
  /** 超阈值只数 */
  overCount: number
  /** 复盘交易日 */
  tradeDate: string
  /** 本次校准说明 */
  notice?: string
  /** 待校准行的原因查询 */
  reasonOf: (varietyKey: string) => string
}>()

/** 对照区右上角状态 */
const compareMeta = computed(() => {
  if (!props.rows.length) {
    return '当日无记录'
  }
  return `已校准 ${props.doneCount} / ${props.rows.length} 只 · ${props.tradeDate}`
})

/** 混合型方向与区间的判定文案 */
function mixedVerdict(row: ReviewRow): string {
  if (row.directionHit && row.inInterval) {
    return '方向命中且落区间'
  }
  if (row.directionHit) {
    return '方向命中 · 出区间'
  }
  if (row.inInterval) {
    return '方向未中 · 落区间'
  }
  return '方向未中且出区间'
}

/** 混合型判定的配色 */
function mixedPill(row: ReviewRow): string {
  return row.directionHit || row.inInterval ? 'app-pill--ok' : 'app-pill--bad'
}
</script>

<style scoped src="./reviewShared.css"></style>

<style scoped>
.col-verdict {
  flex: none;
  width: 108px;
}

.col-remark {
  flex: 1.2;
  min-width: 0;
}

.app-pill {
  display: inline-flex;
  align-items: center;
  height: 19px;
  padding: 0 7px;
  border-radius: 4px;
  background: var(--s3);
  color: var(--t3);
  font-size: 10px;
  font-weight: 650;
  white-space: nowrap;
}

.app-pill--ok {
  background: var(--dn-soft);
  color: var(--dn);
}

.app-pill--bad {
  background: var(--acc-soft);
  color: var(--acc);
}

.app-pill--pending {
  background: color-mix(in oklab, var(--warn) 14%, transparent);
  color: var(--warn);
}

.app-remark {
  display: block;
  font-size: 10.5px;
  line-height: 1.55;
  color: var(--t3);
}

.app-remark--warn {
  color: var(--warn);
}

.app-remark--dim {
  margin-top: 2px;
  color: var(--t4);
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

.app-foot__warn {
  font-weight: 600;
  color: var(--acc);
}

.app-foot__note {
  color: var(--t4);
}
</style>
