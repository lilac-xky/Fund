<template>
  <div v-if="loading" class="app-loading">正在读取持仓与预估…</div>

  <!-- 空状态：尚未录入持仓 -->
  <div v-else-if="empty" class="app-empty">
    <div class="app-empty__ico" v-html="OVERVIEW_ICONS.compass" />
    <b>尚未录入持仓</b>
    <p>总览页的数据来自持仓。先录入基金或 ETF 代码，预估与冷暖摘要才会开始工作。</p>
    <RouterLink to="/holding" class="app-empty__btn">前往录入持仓</RouterLink>
  </div>
</template>

<script setup lang="ts">
/** 总览页占位：首次加载提示与尚未录入持仓时的空状态 */
import { OVERVIEW_ICONS } from './icons'

defineProps<{
  /** 是否首次加载中 */
  loading: boolean
  /** 是否没有任何可展示的持仓 */
  empty: boolean
}>()
</script>

<style scoped>
.app-loading {
  padding: 40px 0;
  text-align: center;
  font-size: 12px;
  color: var(--t4);
}

.app-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 40px 24px;
  border: 1px dashed var(--hair-2);
  border-radius: 15px;
  background: var(--s1);
  text-align: center;
}

.app-empty__ico {
  width: 44px;
  height: 44px;
  color: var(--acc);
}

.app-empty__ico :deep(svg) {
  width: 100%;
  height: 100%;
  stroke: currentColor;
  fill: none;
}

.app-empty b {
  font-size: 15px;
  font-weight: 650;
  color: var(--t1);
}

.app-empty p {
  max-width: 400px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--t3);
}

.app-empty__btn {
  display: inline-flex;
  align-items: center;
  height: 34px;
  padding: 0 18px;
  border-radius: 7px;
  background: linear-gradient(180deg, var(--acc-2), var(--acc));
  color: var(--acc-on);
  font-size: 12.5px;
  font-weight: 600;
  text-decoration: none;
}
</style>
