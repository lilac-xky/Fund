<template>
  <AppGroup title="待确认" code="CONFIRM" :meta="`${selectedSeqs.length} / ${orders.length} 已选`">
    <template #icon>
      <span v-html="ICONS.compare" />
    </template>

    <div class="app-importbar">
      <label class="app-check">
        <input
          ref="selectAllBox"
          type="checkbox"
          :checked="allSelected"
          :disabled="!selectableInView.length"
          @change="toggleAll(($event.target as HTMLInputElement).checked)"
        />
        <span>全选当前筛选（{{ selectableInView.length }} 条）</span>
      </label>
      <AppButton size="sm" :disabled="importing || submitting" @click="emit('pick-bill')">
        重新选账单
      </AppButton>
      <AppButton
        v-if="selectedSeqs.length"
        size="sm"
        :disabled="submitting"
        @click="clearSelection"
      >
        清空勾选
      </AppButton>
      <span class="app-importbar__note">
        共 {{ orders.length }} 条，当前筛选出 {{ filteredOrders.length }} 条； 已勾选
        {{ selectedSeqs.length }} 条
        <template v-if="selectedSeqs.length > selectedInView">
          （含其他筛选下已选的 {{ selectedSeqs.length - selectedInView }} 条）
        </template>
      </span>
    </div>

    <!-- 账单动辄上百条，先按基金与动作缩小到要看的那几条 -->
    <div class="app-importbar">
      <label class="app-check">
        <span>基金</span>
        <select v-model="filterFund" class="app-select">
          <option value="">全部基金</option>
          <option v-for="name in fundNames" :key="name" :value="name">{{ name }}</option>
        </select>
      </label>
      <label class="app-check">
        <span>动作</span>
        <select v-model="filterAction" class="app-select">
          <option value="">全部动作</option>
          <option v-for="item in actionOptions" :key="item.value" :value="item.value">
            {{ item.label }}
          </option>
        </select>
      </label>
      <label class="app-check">
        <input v-model="onlyImportable" type="checkbox" />
        <span>只看可导入</span>
      </label>
      <label class="app-check">
        <input v-model="onlyAutoConfirmed" type="checkbox" />
        <span>只看免确认（{{ autoConfirmedCount }} 条）</span>
      </label>
      <label class="app-check">
        <input v-model="onlyNeedsIdentity" type="checkbox" />
        <span>只看待确认身份（{{ needsIdentityCount }} 条）</span>
      </label>
      <label class="app-check">
        <input v-model="hideImported" type="checkbox" />
        <span>隐藏已导入（{{ importedCount }} 条）</span>
      </label>
      <AppButton size="sm" @click="clearFilter">清除筛选</AppButton>
    </div>

    <div v-if="!filteredOrders.length" class="app-listempty">
      当前筛选条件下没有记录，换个基金或清除筛选。
    </div>

    <div v-else class="app-orders">
      <BillOrderRow v-for="row in filteredOrders" :key="row.seq" :row="row" :bill="bill" />
    </div>

    <ImportConfirmBar :bill="bill" />
  </AppGroup>
</template>

<script setup lang="ts">
/** 待确认账单：全选、筛选、逐条勾选与导入确认入口 */
import { ref, watchEffect } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import BillOrderRow from './BillOrderRow.vue'
import ImportConfirmBar from './ImportConfirmBar.vue'
import { ICONS } from './icons'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const emit = defineEmits<{ (event: 'pick-bill'): void }>()

const {
  importing,
  submitting,
  orders,
  selectedSeqs,
  selectableInView,
  filteredOrders,
  selectedInView,
  allSelected,
  partlySelected,
  filterFund,
  filterAction,
  onlyImportable,
  onlyAutoConfirmed,
  onlyNeedsIdentity,
  hideImported,
  fundNames,
  actionOptions,
  autoConfirmedCount,
  needsIdentityCount,
  importedCount,
  toggleAll,
  clearSelection,
  clearFilter,
} = props.bill

/** 全选框元素，半选态只能改 DOM 属性，没有对应 attribute */
const selectAllBox = ref<HTMLInputElement | null>(null)

// 半选态必须写 DOM，模板里没有 :indeterminate 这种绑定方式
watchEffect(() => {
  if (selectAllBox.value) {
    selectAllBox.value.indeterminate = partlySelected.value
  }
})
</script>

<style scoped>
.app-importbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;
}

.app-importbar__note {
  font-size: 11px;
  color: var(--t4);
}

/* 筛选与补录行里的标签块，带上控件边框 */
.app-check {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--t3);
}

.app-select {
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--hair);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font-size: 12px;
  font-family: inherit;
  max-width: 220px;
}

.app-orders {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 520px;
  overflow-y: auto;
}

@media (max-width: 720px) {
  .app-importbar {
    gap: 8px;
  }

  .app-check {
    flex: 1 1 100%;
  }

  .app-select {
    flex: 1;
    max-width: none;
    width: auto;
  }

  .app-orders {
    max-height: none;
  }
}
</style>
