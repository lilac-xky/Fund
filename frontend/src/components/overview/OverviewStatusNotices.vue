<template>
  <!-- 断网或降级时的数据截止说明，必须与数据同屏，不能只给数据不说何时截止 -->
  <AppAlert v-if="offline" kind="warn" title="当前网络不可用">
    正在显示 {{ dataAsOf }} 取回的数据，恢复联网后会自动补取最新结果。
  </AppAlert>
  <AppAlert v-else-if="showingCache" kind="warn" title="本次取数未成功">
    接口未返回有效数据，当前显示的是 {{ dataAsOf }} 的结果，恢复后会自动补取。
  </AppAlert>
  <AppAlert v-if="failures.length" kind="error" title="部分环节出错">
    <span v-for="item in failures" :key="`${item.stage}-${item.happenedAt}`" class="app-fail">
      {{ item.stage }}：{{ item.message }}（{{ fullTime(item.happenedAt) }}）
    </span>
    页面保留上一次成功的结果，未显示空白。
  </AppAlert>
</template>

<script setup lang="ts">
/** 总览页提示区：断网、缓存回放与局部取数失败的说明，仍保留上一次成功结果 */
import AppAlert from '@/ui/AppAlert.vue'
import type { LoadFailure } from '@/services/overview'
import { fullTime } from '@/utils/format'

defineProps<{
  /** 是否处于断网状态 */
  offline: boolean
  /** 是否正在展示缓存 */
  showingCache: boolean
  /** 当前展示数据的补取时间 */
  dataAsOf: string
  /** 本次各环节的失败记录 */
  failures: LoadFailure[]
}>()
</script>

<style scoped>
.app-fail {
  display: block;
}
</style>
