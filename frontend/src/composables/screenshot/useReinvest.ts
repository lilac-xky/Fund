/** 红利再投补录：已确认品种下拉、表单校验与买入提交 */
import { computed, onMounted, reactive, ref } from 'vue'
import { buy as buyHolding } from '@/api/holdingController'
import { list as listVariety } from '@/api/varietyController'
import { ElMessage } from '@/ui/message'
import { messageOf } from './shared'

/** 管理红利再投补录表单和已确认品种选项 */
export function useReinvest() {
  /** 红利再投补录表单 */
  const reinvestForm = reactive({ varietyKey: '', shares: '', date: '' })
  const reinvesting = ref(false)
  const reinvestNote = ref('')
  const varieties = ref<API.VarietyVO[]>([])

  /** 已被确认的品种选项，补录红利再投时从这里挑 */
  const varietyOptions = computed(() =>
    [...varieties.value].sort((left, right) =>
      (left.varietyName ?? '').localeCompare(right.varietyName ?? '', 'zh-CN'),
    ),
  )

  /** 读取已确认的品种，供红利再投补录下拉使用 */
  async function loadVarieties(): Promise<void> {
    try {
      const result = await listVariety({ confirmed: true })
      varieties.value = (result.data ?? []).filter((item) => item.varietyKey && item.varietyName)
    } catch {
      // 品种列表只是补录用的下拉，取不到不影响账单导入
      varieties.value = []
    }
  }

  /** 补录一笔红利再投：账单不记这类份额确认，只能对着支付宝的流水手工补一批 */
  async function onReinvest(): Promise<void> {
    const shares = Number(reinvestForm.shares)
    if (!reinvestForm.varietyKey) {
      reinvestNote.value = '先选一只已注册的基金'
      return
    }
    if (!Number.isFinite(shares) || shares <= 0) {
      reinvestNote.value = '份额要填正数，按支付宝「份额确认」里的数字填'
      return
    }
    reinvesting.value = true
    reinvestNote.value = ''
    try {
      const date = reinvestForm.date || undefined
      await buyHolding({
        varietyKey: reinvestForm.varietyKey,
        shares,
        openDate: date,
        note: `红利再投，除息日 ${date ?? '未填'}，账单无记录，手工补录`,
      })
      ElMessage.success(`已补录 ${shares} 份红利再投`)
      reinvestForm.shares = ''
      reinvestForm.date = ''
    } catch (error) {
      reinvestNote.value = `补录失败：${messageOf(error)}`
    } finally {
      reinvesting.value = false
    }
  }

  onMounted(() => {
    void loadVarieties()
  })

  return {
    reinvestForm,
    reinvesting,
    reinvestNote,
    varietyOptions,
    onReinvest,
  }
}
