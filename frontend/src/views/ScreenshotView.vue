<template>
  <div class="app-page">
    <div class="app-atmos">
      <div class="app-atmos__a" />
      <div class="app-atmos__b" />
    </div>

    <AppTopBar active="screenshot">
      <template #status>{{ statusText }}</template>
    </AppTopBar>

    <AppPulseBar
      :estimable-count="estimableCount"
      :total-count="orders.length"
      :market-mood="marketMood"
      :next-note="nextNote"
    />

    <div class="app-body">
      <div class="app-stage app-stage--no-aside">
        <main class="app-center">
          <div class="app-center__in">
            <div class="app-head">
              <div class="app-crumb">
                持仓 <span class="app-crumb__sl">/</span>
                <b class="app-crumb__b">截图核对</b>
              </div>
              <div class="app-eyebrow">Screenshot</div>
              <h1 class="app-h1">账单导入与截图核对</h1>
              <p class="app-lede">
                传支付宝「交易记录明细」导出的文件，自动识别买入、卖出、分红与转换，逐条确认后再入库；
                也可以传一张持仓截图，与系统里的数字并排看一眼。截图只做留存，不做识别。
              </p>
            </div>

            <AppAlert kind="info">
              账单里的<strong>退款会抵消同一笔买入</strong>，转换退回余额宝的找零会
              <strong>并入转出金额</strong>；余额宝收益不算基金申赎会被跳过。
              分红只留档、不计入持仓与收益，避免与系统自动推算的除息重复。
            </AppAlert>

            <BillImportPanel :bill="bill" />
            <ScreenshotCheckPanel :checker="checker" />
          </div>
        </main>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 账单导入与截图核对页：布局、顶部状态与两块业务的顶层协调 */
import { computed } from 'vue'
import AppAlert from '@/ui/AppAlert.vue'
import AppPulseBar from '@/layout/AppPulseBar.vue'
import AppTopBar from '@/layout/AppTopBar.vue'
import BillImportPanel from '@/components/screenshot/BillImportPanel.vue'
import ScreenshotCheckPanel from '@/components/screenshot/ScreenshotCheckPanel.vue'
import { useBillImport } from '@/composables/screenshot/useBillImport'
import { useScreenshotCheck } from '@/composables/screenshot/useScreenshotCheck'

const bill = useBillImport()
const checker = useScreenshotCheck()
const { orders } = bill

/** 顶栏状态：识别中、待确认条数或截图数 */
const statusText = computed(() => {
  if (bill.importing.value) {
    return '正在识别…'
  }
  if (orders.value.length) {
    return `${orders.value.length} 条待确认`
  }
  return `${checker.shots.value.length} 张截图`
})

/** 当前待确认行里可导入的条数 */
const estimableCount = computed(() => orders.value.filter((row) => row.status === '可导入').length)

/** 行情条状态：有账单待确认时提示人工确认，否则看当前选中的截图 */
const marketMood = computed(() => {
  if (orders.value.length) {
    return '待人工确认'
  }
  return checker.current.value ? '待人工核对' : '未选择截图'
})

/** 行情条右侧提示：已勾选条数或当前截图文件名 */
const nextNote = computed(() => {
  if (orders.value.length) {
    return `已选 ${bill.selectedSeqs.value.length} 条`
  }
  return checker.current.value?.fileName ?? ''
})
</script>
