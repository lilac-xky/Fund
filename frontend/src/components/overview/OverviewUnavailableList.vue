<template>
  <AppGroup
    title="不可预估"
    code="UNAVAILABLE"
    :meta="items.length ? `${items.length} 只` : '全部可预估'"
    :meta-ok="!items.length"
  >
    <template #icon>
      <span v-html="OVERVIEW_ICONS.unknown" />
    </template>

    <div v-if="!items.length" class="app-listempty">
      当前没有不可预估的基金。行情取不到或重仓股停牌时会出现在这里，并说明具体原因。
    </div>

    <div v-else class="app-unknown">
      <div v-for="item in items" :key="item.varietyKey" class="app-unknown__row">
        <div class="app-unknown__id">
          <b>{{ item.varietyName ?? item.varietyKey }}</b>
          <span class="app-code"> {{ item.varietyCode }} · {{ item.categoryLabel }} </span>
        </div>
        <div class="app-unknown__why">
          <span class="app-unknown__reason">{{ item.unavailableReason ?? '暂无法预估' }}</span>
          <span v-if="item.unavailableDetail" class="app-unknown__detail">
            {{ item.unavailableDetail }}
          </span>
        </div>
      </div>
    </div>

    <p class="app-disclaimer">
      行情取不到时不显示任何推算数字，这是硬性口径：宁可不给，也不给一个会误导下单的数。
    </p>
  </AppGroup>
</template>

<script setup lang="ts">
/** 早盘不可预估清单：逐只说明取不到行情、重仓股停牌等具体原因 */
import AppGroup from '@/ui/AppGroup.vue'
import { OVERVIEW_ICONS } from './icons'

defineProps<{
  /** 不可预估的基金 */
  items: API.EstimateVO[]
}>()
</script>

<style scoped src="./overview-shared.css"></style>

<style scoped>
.app-unknown {
  padding: 4px 0;
}

.app-unknown__row {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 11px 0;
  border-bottom: 1px solid var(--hair);
}

.app-unknown__row:last-of-type {
  border-bottom: 0;
}

.app-unknown__id {
  flex: 1;
  min-width: 0;
}

.app-unknown__id b {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--t1);
}

.app-unknown__why {
  flex: 1.4;
  min-width: 0;
}

.app-unknown__reason {
  display: block;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--acc);
}

.app-unknown__detail {
  display: block;
  margin-top: 3px;
  font-size: 10.5px;
  line-height: 1.5;
  color: var(--t3);
}
</style>
