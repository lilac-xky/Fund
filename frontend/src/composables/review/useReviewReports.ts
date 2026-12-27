/** 复盘报告导出：维护导出区间与提交状态，生成当日报告或区间误差 CSV */
import type { MaybeRefOrGetter } from 'vue'
import { ref, toValue, watch } from 'vue'
import { exportErrors, generate as generateReport } from '@/api/reviewReportController'
import { ElMessage } from '@/ui/message'
import { shiftReviewDate } from './reviewRange'

/** 管理复盘报告的生成与误差 CSV 导出 */
export function useReviewReports(tradeDate: MaybeRefOrGetter<string>) {
  /** 导出区间起始日，默认复盘日期往前 30 天 */
  const exportStart = ref(shiftReviewDate(toValue(tradeDate), -30))

  /** 导出区间截止日，默认跟随复盘日期 */
  const exportEnd = ref(toValue(tradeDate))

  /** 报告生成或导出中 */
  const reporting = ref(false)

  /** 复盘日期变化时同步导出区间，避免还在导上一次的时间段 */
  watch(
    () => toValue(tradeDate),
    (next) => {
      exportEnd.value = next
      exportStart.value = shiftReviewDate(next, -30)
    },
  )

  /** 按自选区间导出误差明细 CSV，文件落在服务器 data/report 下，页面只回路径 */
  async function onExportRange(): Promise<void> {
    if (!exportStart.value || !exportEnd.value) {
      ElMessage.error('请先选择导出区间的起止日')
      return
    }
    if (exportStart.value > exportEnd.value) {
      ElMessage.error('起始日不能晚于截止日')
      return
    }
    reporting.value = true
    try {
      const result = await exportErrors({
        startDate: exportStart.value,
        endDate: exportEnd.value,
      })
      const message = result.data ?? ''
      if (!message || message.startsWith('导出失败')) {
        ElMessage.error(message || '导出失败，未返回说明')
        return
      }
      ElMessage.success(message)
    } catch {
      // request 层已弹出具体原因
    } finally {
      reporting.value = false
    }
  }

  /** 生成当日复盘报告并留存在 data/report 下，供归档 */
  async function onGenerateReport(): Promise<void> {
    reporting.value = true
    try {
      const result = await generateReport({ tradeDate: toValue(tradeDate) })
      const data = result.data
      if (!data?.savedPath) {
        ElMessage.error('报告生成失败，未返回留存路径')
        return
      }
      ElMessage.success(`报告已留存到 ${data.savedPath}`)
    } catch {
      // request 层已弹出具体原因
    } finally {
      reporting.value = false
    }
  }

  return { exportStart, exportEnd, reporting, onExportRange, onGenerateReport }
}
