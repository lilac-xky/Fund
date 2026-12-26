/** 持仓录入表单：代码消歧、身份确认与首次建仓 */
import { computed, ref } from 'vue'
import { buy as buyHolding } from '@/api/holdingController'
import { confirm as confirmCandidate, disambiguate as disambiguateApi } from '@/api/fundController'
import { ElMessage } from '@/ui/message'
import type { HoldingPicked } from '@/components/holding/holdingTypes'

interface UseHoldingEntryOptions {
  onSaved: () => Promise<void> | void
}

/** 管理代码消歧、类型确认与首次建仓的表单状态和交互 */
export function useHoldingEntry(options: UseHoldingEntryOptions) {
  /** 输入中的代码 */
  const code = ref('')
  /** 消歧中 */
  const looking = ref(false)
  /** 消歧结果 */
  const disambig = ref<Partial<API.FundDisambiguateVO>>({})
  /** 当前选中的候选 */
  const selected = ref<API.FundCandidateVO | null>(null)
  /** 确认后的品种 */
  const picked = ref<HoldingPicked | null>(null)
  /** 确认中 */
  const confirming = ref(false)
  /** 手动指定的类型与指数 */
  const manualCategory = ref('')
  const manualIndex = ref('')
  /** 表单值 */
  const shares = ref('')
  const costPrice = ref('')
  const openDate = ref('')
  /** 保存中 */
  const saving = ref(false)
  /** 各处错误文案 */
  const entryError = ref('')
  const categoryError = ref('')
  const indexError = ref('')
  const formError = ref('')
  /** 查询失败弹窗文案，空字符串表示不显示 */
  const lookupError = ref('')

  /** 可录入的候选 */
  const candidates = computed(() =>
    (disambig.value.candidates ?? []).filter(
      (item: API.FundCandidateVO) => item.recordable !== false,
    ),
  )

  /** 名称相近的份额 */
  const related = computed(() => disambig.value.relatedShareClasses ?? [])

  /** 是否需要手动指定类型 */
  const needCategory = computed(() => Boolean(selected.value && selected.value.confirmed === false))

  /** 录入步骤进度 */
  const steps = computed(() => [
    { label: '输入 6 位代码', done: code.value.length === 6 },
    { label: '确认候选身份', done: Boolean(picked.value) },
    { label: '填写份额与成本', done: Boolean(shares.value && costPrice.value) },
  ])

  /** 代码输入：只留数字并清空上一轮结果 */
  function onCodeInput(value: string): void {
    code.value = value.replace(/\D/g, '').slice(0, 6)
    entryError.value = ''
    if (value.length !== 6) {
      disambig.value = {}
      selected.value = null
    }
  }

  /** 查询代码身份 */
  async function onLookup(): Promise<void> {
    if (code.value.length !== 6) {
      entryError.value = '代码必须是 6 位数字'
      return
    }
    looking.value = true
    entryError.value = ''
    lookupError.value = ''
    selected.value = null
    picked.value = null
    manualCategory.value = ''
    manualIndex.value = ''
    try {
      const result = await disambiguateApi({ code: code.value }, { silent: true })
      disambig.value = result.data ?? {}
      const list = disambig.value.candidates ?? []
      if (!list.some((item: API.FundCandidateVO) => item.recordable !== false)) {
        entryError.value = disambig.value.stockHint
          ? `该代码是股票「${disambig.value.stockHint}」，不从持仓入口录入`
          : '未找到可录入的基金或 ETF'
      }
    } catch (error) {
      // 查不到代码属于使用者需要面对的结果，用居中弹窗展示后端原因而不是右下角浮层
      lookupError.value =
        error instanceof Error && error.message ? error.message : '查询失败，请稍后再试'
    } finally {
      looking.value = false
    }
  }

  /** 选中一个候选 */
  function select(candidate: API.FundCandidateVO): void {
    selected.value = candidate
    categoryError.value = ''
    indexError.value = ''
  }

  /** 从相关份额改选 */
  function onPickRelated(item: API.FundCandidateVO): void {
    if (!item.varietyCode) {
      return
    }
    code.value = item.varietyCode
    void onLookup()
  }

  /** 确认身份并写入注册表 */
  async function onConfirm(): Promise<void> {
    const candidate = selected.value
    if (!candidate?.varietyCode || !candidate.varietyType) {
      entryError.value = '请先选择一个候选身份'
      return
    }
    if (candidate.confirmed === false && !manualCategory.value) {
      categoryError.value = '该基金类型无法自动判定，请手动指定'
      return
    }
    if (manualCategory.value === 'DIVIDEND' && !manualIndex.value.trim()) {
      indexError.value = '红利基金必须指定跟踪指数'
      return
    }
    confirming.value = true
    try {
      const result = await confirmCandidate({
        code: candidate.varietyCode,
        varietyType: candidate.varietyType === 'ETF' ? 'ETF' : 'OF',
        ...(manualCategory.value
          ? { category: manualCategory.value as API.FundConfirmRequest['category'] }
          : {}),
        ...(manualCategory.value === 'DIVIDEND'
          ? { trackIndexCode: manualIndex.value.trim() }
          : {}),
      })
      const variety = result.data ?? {}
      picked.value = {
        varietyKey: variety.varietyKey ?? candidate.varietyKey ?? '',
        varietyName: variety.varietyName ?? candidate.varietyName ?? '',
        code: candidate.varietyCode,
      }
      ElMessage.success(`已确认 ${picked.value.varietyName}，请填写份额与成本价`)
    } catch {
      // request 层已弹出错误
    } finally {
      confirming.value = false
    }
  }

  /** 保存持仓 */
  async function onSave(): Promise<void> {
    if (!picked.value) {
      return
    }
    const sharesValue = Number(shares.value)
    const costValue = Number(costPrice.value)
    if (!Number.isFinite(sharesValue) || sharesValue <= 0) {
      formError.value = '份额必须为正数'
      return
    }
    formError.value = ''
    if (!Number.isFinite(costValue) || costValue <= 0) {
      ElMessage.error('成本价必须为正数，为 0 无法计算盈亏')
      return
    }
    saving.value = true
    try {
      await buyHolding({
        varietyKey: picked.value.varietyKey,
        shares: sharesValue,
        costPrice: costValue,
        ...(openDate.value.trim() ? { openDate: openDate.value.trim() } : {}),
      })
      ElMessage.success(`已保存 ${picked.value.varietyName} ${sharesValue} 份`)
      resetEntry()
      await options.onSaved()
    } catch {
      // request 层已弹出具体原因
    } finally {
      saving.value = false
    }
  }

  /** 回到录入起点 */
  function resetEntry(): void {
    code.value = ''
    disambig.value = {}
    selected.value = null
    picked.value = null
    manualCategory.value = ''
    manualIndex.value = ''
    shares.value = ''
    costPrice.value = ''
    openDate.value = ''
    entryError.value = ''
    formError.value = ''
  }

  return {
    code,
    looking,
    disambig,
    selected,
    picked,
    confirming,
    manualCategory,
    manualIndex,
    shares,
    costPrice,
    openDate,
    saving,
    entryError,
    categoryError,
    indexError,
    formError,
    lookupError,
    candidates,
    related,
    needCategory,
    steps,
    onCodeInput,
    onLookup,
    select,
    onPickRelated,
    onConfirm,
    onSave,
    resetEntry,
  }
}
