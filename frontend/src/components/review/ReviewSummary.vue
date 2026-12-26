<template>
  <div class="app-summary">
    <div class="app-summary__cell">
      <div class="app-summary__k">已校准</div>
      <div class="app-summary__v">
        {{ doneCount }}<span> / {{ totalCount }}</span>
      </div>
    </div>
    <div class="app-summary__cell">
      <div class="app-summary__k">待校准</div>
      <div class="app-summary__v" :class="{ 'app-summary__v--warn': pendingCount }">
        {{ pendingCount }}
      </div>
    </div>
    <div class="app-summary__cell">
      <div class="app-summary__k">超阈值</div>
      <div class="app-summary__v" :class="{ 'app-summary__v--bad': overCount }">
        {{ overCount }}
      </div>
    </div>
    <div class="app-summary__cell">
      <div class="app-summary__k">平均绝对误差</div>
      <div class="app-summary__v">{{ signedAbs(meanAbsError) }}</div>
    </div>
    <div class="app-summary__cell">
      <div class="app-summary__k">方向命中率</div>
      <div class="app-summary__v">{{ ratio(directionAccuracy) }}</div>
    </div>
    <div class="app-summary__cell">
      <div class="app-summary__k">区间覆盖率</div>
      <div class="app-summary__v">{{ ratio(intervalCoverage) }}</div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 复盘汇总：校准进度、超阈值与平均绝对误差、方向命中率、区间覆盖率 */
defineProps<{
  /** 已校准只数 */
  doneCount: number
  /** 当日记录总数 */
  totalCount: number
  /** 待校准只数 */
  pendingCount: number
  /** 超阈值只数 */
  overCount: number
  /** 点估计平均绝对误差，无数据时为 null */
  meanAbsError: number | null
  /** 混合型方向命中率，无数据时为 null */
  directionAccuracy: number | null
  /** 混合型区间覆盖率，无数据时为 null */
  intervalCoverage: number | null
}>()

/** 平均绝对误差展示，保留四位小数 */
function signedAbs(value: number | null): string {
  if (value === null) {
    return '—'
  }
  return `${value.toFixed(4)}`
}

/** 比率展示，保留一位小数 */
function ratio(value: number | null): string {
  if (value === null) {
    return '—'
  }
  return `${value.toFixed(1)}%`
}
</script>

<style scoped src="./reviewShared.css"></style>
