<template>
  <div class="app-head">
    <div class="app-crumb">
      总览 <span class="app-crumb__sl">/</span>
      <b class="app-crumb__b">{{ pane === 'morning' ? '早盘' : '午盘' }}</b>
    </div>
    <div class="app-eyebrow">Overview</div>
    <h1 class="app-h1">{{ pane === 'morning' ? '早盘看大局' : '午盘看延续' }}</h1>
    <p class="app-lede">
      {{
        pane === 'morning'
          ? '全部持仓的当日方向与整体冷暖，用来确认今天该偏进攻还是偏防守；此时不做买卖决策。'
          : '上午行情是否延续早盘方向，看持仓相关指数的盘中走势与技术指标状态。'
      }}
    </p>
  </div>
</template>

<script setup lang="ts">
/** 总览页头部：按早盘 / 午盘切换面包屑、标题与视角说明 */
defineProps<{
  /** 当前盘中视角 */
  pane: 'morning' | 'noon'
}>()
</script>

<style scoped>
.app-head {
  margin-bottom: 22px;
}

.app-crumb {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 14px;
  font-size: 12px;
  color: var(--t4);
}

.app-crumb__sl {
  opacity: 0.55;
}

.app-crumb__b {
  font-weight: 500;
  color: var(--t3);
}

.app-eyebrow {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 5px;
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
  color: var(--acc);
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.07em;
  text-transform: uppercase;
}

.app-h1 {
  margin-top: 11px;
  font-size: 28px;
  font-weight: 600;
  line-height: 1.18;
  letter-spacing: -0.033em;
}

.app-lede {
  max-width: 620px;
  margin-top: 9px;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--t3);
}
</style>
