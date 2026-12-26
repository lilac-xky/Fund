<template>
  <AppAsideBlock title="持仓概览">
    <div class="app-source">
      <b>{{ totalCount }} 只持仓</b>
      可预估 {{ estimableCount }} 只，不可预估 {{ unavailableCount }} 只<br />
      {{ catalogText }}
    </div>
  </AppAsideBlock>
</template>

<script setup lang="ts">
/** 右栏持仓概览：持仓、可预估与不可预估只数，以及基金全集同步状态 */
import { computed } from 'vue'
import AppAsideBlock from '@/layout/AppAsideBlock.vue'
import { shortTime } from '@/utils/format'

const props = defineProps<{
  /** 持仓只数 */
  totalCount: number
  /** 可预估只数 */
  estimableCount: number
  /** 不可预估只数 */
  unavailableCount: number
  /** 基金全集状态 */
  catalog: API.FundCatalogStatusVO
}>()

/** 基金全集状态文案 */
const catalogText = computed(() =>
  props.catalog.total
    ? `基金全集 ${props.catalog.total} 只，更新于 ${shortTime(props.catalog.syncTime)}`
    : '基金全集未就绪，首次消歧会自动同步',
)
</script>

<style scoped src="./overview-shared.css"></style>
