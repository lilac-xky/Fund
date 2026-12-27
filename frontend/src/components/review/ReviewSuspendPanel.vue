<template>
  <AppGroup title="停用建议" code="SUSPEND" :meta="meta" :meta-ok="!hints.length">
    <template #icon>
      <span v-html="REVIEW_ICONS.alert" />
    </template>

    <div v-if="!hints.length" class="app-listempty">
      连续多期超阈值才会出现在这里。当前没有需要停用预估的基金。
    </div>

    <div v-else class="app-hints">
      <div v-for="item in hints" :key="item.varietyKey" class="app-hint">
        <div class="app-hint__id">
          <b>{{ item.varietyName ?? item.varietyKey }}</b>
          <span class="app-code">{{ item.varietyCode }} · {{ item.categoryLabel }}</span>
        </div>
        <div class="app-hint__why">
          <span class="app-hint__bad">连续 {{ item.consecutiveOverCount }} 期超阈值</span>
          <span class="app-hint__meta">
            中位误差 {{ plain(item.medianAbsError) }} 个百分点
            <template v-if="item.mae !== null && item.mae !== undefined">
              · MAE {{ plain(item.mae) }}
            </template>
          </span>
          <span class="app-hint__tip">
            该基金的预估值已连续不可信，建议后续不再据此下单；停用开关在 ISSUE-026 提供。
          </span>
        </div>
      </div>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 停用建议：列出连续多期超阈值的基金、滚动中位误差与 MAE */
import { computed } from 'vue'
import AppGroup from '@/ui/AppGroup.vue'
import { plain } from '@/utils/format'
import { REVIEW_ICONS } from './reviewIcons'

const props = defineProps<{
  /** 建议停用预估的基金 */
  hints: API.EstimateErrorTrendVO[]
}>()

/** 停用建议右上角状态 */
const meta = computed(() =>
  props.hints.length ? `${props.hints.length} 只建议停用` : '无建议停用',
)
</script>

<style scoped src="./reviewShared.css"></style>

<style scoped>
.app-hints {
  padding: 4px 0;
}

.app-hint {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 12px 0;
  border-bottom: 1px solid var(--hair);
}

.app-hint:last-of-type {
  border-bottom: 0;
}

.app-hint__id {
  flex: 1;
  min-width: 0;
}

.app-hint__id b {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--t1);
}

.app-hint__why {
  flex: 1.6;
  min-width: 0;
}

.app-hint__bad {
  display: block;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--acc);
}

.app-hint__meta {
  display: block;
  margin-top: 3px;
  font-variant-numeric: tabular-nums;
  font-size: 10.5px;
  color: var(--t3);
}

.app-hint__tip {
  display: block;
  margin-top: 3px;
  font-size: 10.5px;
  line-height: 1.55;
  color: var(--t4);
}
</style>
