<template>
  <span class="app-spec__trend">
    <span ref="host" class="app-spec__trend-in" />
  </span>
</template>

<script setup lang="ts">
/** 股息率走势图：按升序序列绘制折线，跟随主题重绘并只在窗口变化时重排 */
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import * as echarts from 'echarts/core'
import { LineChart } from 'echarts/charts'
import {
  DataZoomComponent,
  GridComponent,
  MarkLineComponent,
  TooltipComponent,
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { buildDividendOption, readDividendChartTheme } from '@/services/dividendChart'
import type { DividendTrendPoint } from '@/services/dividendChart'
import { useTheme } from '@/composables/useTheme'

// 按需注册走势图用到的组件，避免把整个 ECharts 打进产物；全部来自本地依赖，无 CDN 请求
echarts.use([
  LineChart,
  DataZoomComponent,
  GridComponent,
  MarkLineComponent,
  TooltipComponent,
  CanvasRenderer,
])

/** 走势图数据点，按日期升序 */
const props = defineProps<{ series: DividendTrendPoint[] }>()

/** 图表容器 */
const host = ref<HTMLElement | null>(null)

/** 图表实例，跟着容器生命周期创建与销毁 */
let chart: echarts.ECharts | null = null

/** 深浅色偏好，用于在主题切换后重绘图表 */
const { theme } = useTheme()

/** 用当前序列重绘走势图，容器不可见时下一帧再试 */
function render(): void {
  const element = host.value
  if (!element || props.series.length < 2) {
    return
  }
  if (chart && chart.getDom() !== element) {
    chart.dispose()
    chart = null
  }
  if (!chart) {
    chart = echarts.init(element)
  }
  if (element.clientHeight === 0) {
    void nextTick(() => render())
    return
  }
  // 颜色跟着主题走，深浅色切换后必须重新读一遍 token 再画
  chart.setOption(buildDividendOption(props.series, readDividendChartTheme()), true)
}

/** 窗口尺寸变化只重排画布，不重画数据，否则会把使用者已拖动的缩放重置 */
function onResize(): void {
  chart?.resize()
}

onMounted(() => {
  window.addEventListener('resize', onResize)
  void nextTick(() => render())
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
  chart?.dispose()
  chart = null
})

watch(
  () => props.series,
  () => {
    void nextTick(() => render())
  },
)

// 切换深浅色后重绘：图表色是画进去的，不会跟着 CSS 变量变
watch(theme, () => {
  void nextTick(() => render())
})
</script>

<style scoped>
/* 图表画布用固定高度，ECharts 读不到高度就什么都不画 */
.app-spec__trend {
  display: block;
  width: 100%;
  margin-top: 4px;
}

.app-spec__trend-in {
  display: block;
  width: 100%;
  height: 156px;
}
</style>
