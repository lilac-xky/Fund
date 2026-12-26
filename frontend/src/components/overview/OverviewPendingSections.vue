<template>
  <div>
    <!-- 午盘 V2：两块位置明确显示尚未启用 -->
    <AppGroup title="情绪杀 / 行情杀" code="V2" meta="V2 尚未启用">
      <template #icon>
        <span v-html="OVERVIEW_ICONS.lock" />
      </template>
      <div class="app-pending">
        <b>尚未启用</b>
        <p>
          该区块属 V2
          范围：只用市场数据（跌幅速度、成交量、涨跌家数、跌停数量、波动率）区分两种下跌成因。
          当前版本不产出任何结论，位置先占住。
        </p>
      </div>
    </AppGroup>

    <AppGroup title="资金宏观调配倾向" code="V2" meta="V2 尚未启用">
      <template #icon>
        <span v-html="OVERVIEW_ICONS.lock" />
      </template>
      <div class="app-pending">
        <b>尚未启用</b>
        <p>
          该区块属 V2 范围：给出现金 / 债券 / 股票 /
          黄金的调配倾向。与上方情绪判断共用同一批行情数据，须同批实现。
        </p>
      </div>
    </AppGroup>
  </div>
</template>

<script setup lang="ts">
/** 午盘 V2 占位区：情绪杀 / 行情杀与资金宏观调配倾向，仅占位不产出结论 */
import AppGroup from '@/ui/AppGroup.vue'
import { OVERVIEW_ICONS } from './icons'
</script>

<style scoped>
.app-pending {
  padding: 16px 0 10px;
}

.app-pending b {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 5px;
  background: var(--s3);
  font-size: 10.5px;
  font-weight: 650;
  color: var(--t3);
}

.app-pending p {
  max-width: 560px;
  margin-top: 8px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t4);
}
</style>
