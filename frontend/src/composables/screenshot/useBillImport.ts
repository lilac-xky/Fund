/** 账单导入：预览识别、筛选勾选、身份确认、净值补拉与批量入库 */
import { computed, ref, watch } from 'vue'
import { preview as previewBill } from '@/api/alipayImportController'
import {
  confirm as confirmCandidate,
  refreshNetWorth,
  resolve as resolveFundCode,
} from '@/api/fundController'
import { importBatch } from '@/api/holdingController'
import { ElMessage } from '@/ui/message'
import { reconcileImportResult, rowKeyOf, toImportRow } from './billRules'
import { messageOf } from './shared'

/** 身份待确认栏里的一只基金，由多笔交易聚合而来 */
export interface PendingIdentity {
  /** 聚合键，同一只基金的多笔共用 */
  key: string
  /** 账单里的原始名称，名称始终以账单为准 */
  billName: string
  /** 库内识别到的名称，仅供核对 */
  varietyName?: string
  varietyType?: string
  fundCode?: string
  /** 涉及笔数 */
  count: number
  /** 涉及金额合计 */
  amount: number
  /** 最早一笔的下单日 */
  firstDate?: string
  /** 候选代码列表，没有唯一代码时让人自己选 */
  candidates: API.Candidate[]
  /** 其中第一笔的交易号，手填代码时用作回显 */
  sampleTradeNo?: string
  /** 手填代码查到后的提示语，供确认前再核对一眼 */
  resolvedHint?: string
}

/** 预览行上本轮新增的手工对应信息，待 Apifox 重新生成后并入生成类型 */
type BillRowDetail = API.AlipayImportRow & {
  manualReplaceCandidates?: ManualCandidateDetail[]
  manualMatchReason?: string
}

/** 手工候选的预览明细，含候选交易号与分组方案 */
type ManualCandidateDetail = API.ManualReplaceCandidate & {
  tradeNos?: string[]
  candidateSets?: { tradeNos?: string[] }[]
  ambiguous?: boolean
  reason?: string
}

/** 一条手工流水的一组可选账单对应方案 */
export interface ManualMatchOption {
  /** 该方案认领的账单交易号，单笔一项、汇总为完整一组 */
  tradeNos: string[]
  /** 方案涉及的账单行序号 */
  seqs: number[]
  /** 方案涉及的账单是否仍全部勾选 */
  selected: boolean
}

/** 可明确勾选替换的手工流水候选，主键按字符串保留 */
export interface ManualReplaceOption {
  /** 字符串形式的手工流水主键，提交前不做 Number 转换 */
  id: string
  revision: string
  /** 买入或卖出 */
  changeType?: string
  /** 业务日期 */
  openDate?: string
  /** 当时金额，元 */
  amount?: number
  /** 预计变化说明 */
  impact?: string
  /** 是否存在多个或共享候选，需要使用者明确选择 */
  ambiguous: boolean
  /** 歧义或选择说明 */
  reason?: string
  /** 可选的账单对应方案，默认不选 */
  options: ManualMatchOption[]
}

/** 一条已选定的原手工流水与账单交易号对应关系 */
export interface ReplaceChangeMatch {
  /** 原手工流水主键，保持字符串 */
  changeId: string
  /** 原手工流水的预览版本 */
  revision: string
  /** 对应的账单交易号，单笔一项、汇总为完整一组 */
  tradeNos: string[]
}

/** 管理账单导入的全部状态与操作 */
export function useBillImport() {
  /** 账单轮次：每次实际选择新文件都递增，异步结果只允许更新所属轮次 */
  let activeRound = 0
  const billName = ref('')
  const importing = ref(false)
  const submitting = ref(false)
  const importError = ref('')
  const submitNote = ref('')
  const orders = ref<API.AlipayImportRow[]>([])
  const selectedSeqs = ref<number[]>([])

  /** 正在确认身份的行的序号 */
  const registering = ref(new Set<string>())

  /** 正在做代码反查的行序号 */
  const resolving = ref(new Set<string>())

  /** 正在补拉净值 */
  const pullingNav = ref(false)

  /** 导入时是否以账单为准，先删掉所选基金的手工录入记录 */
  const replaceManual = ref(true)

  /** 用户明确选择的手工流水对应关系，默认不选 */
  const replaceChangeMatches = ref<ReplaceChangeMatch[]>([])

  /** 当前展开手填代码的标识，行内用 seq、身份栏用聚合键 */
  const codeEntrySeq = ref<string | number | null>(null)

  /** 手填代码输入框的内容 */
  const codeEntry = ref('')

  /** 手填代码的提示语，查不到时给出可读原因 */
  const codeHint = ref('')

  /** 筛选条件：基金名、动作、只看可导入、只看免确认、隐藏已导入 */
  const filterFund = ref('')
  const filterAction = ref('')
  const onlyImportable = ref(false)

  /** 只看免确认：名称唯一命中且金额整除净值，这批不用逐条看 */
  const onlyAutoConfirmed = ref(false)

  /** 只看待确认身份：这批必须先确认身份才能导入 */
  const onlyNeedsIdentity = ref(false)

  /** 上次已导入过的行默认藏起来，避免以为要重导一遍 */
  const hideImported = ref(true)

  /** 已导入条数，供开关回显 */
  const importedCount = computed(() => orders.value.filter((row) => row.status === '已导入').length)

  /** 免确认条数，供开关回显 */
  const autoConfirmedCount = computed(
    () => orders.value.filter((row) => row.autoConfirmed && row.status !== '已导入').length,
  )

  /** 待确认身份条数，供开关回显 */
  const needsIdentityCount = computed(
    () => orders.value.filter((row) => row.needsIdentity && row.status !== '已导入').length,
  )

  /** 按基金聚合的待确认身份，同一只基金只出现一次 */
  const pendingIdentities = computed<PendingIdentity[]>(() => {
    const map = new Map<string, PendingIdentity>()
    for (const row of orders.value) {
      if (!row.needsIdentity || row.status === '已导入') {
        continue
      }
      // 优先按已识别到的代码聚合，没有代码时退回账单名
      const key = row.fundCode ?? row.fundName ?? `seq-${row.seq}`
      const existing = map.get(key)
      const amount = Number(row.amount ?? 0)
      if (existing) {
        existing.count += 1
        existing.amount = Math.round((existing.amount + amount) * 100) / 100
        if (row.orderDate && (!existing.firstDate || row.orderDate < existing.firstDate)) {
          existing.firstDate = row.orderDate
        }
        // 候选取并集里最全的一份
        if ((row.candidates?.length ?? 0) > existing.candidates.length) {
          existing.candidates = row.candidates ?? []
        }
        continue
      }
      map.set(key, {
        key,
        billName: row.fundName ?? '（未知基金）',
        varietyName: row.varietyName,
        varietyType: row.varietyType,
        fundCode: row.fundCode,
        count: 1,
        amount,
        firstDate: row.orderDate,
        candidates: row.candidates ?? [],
        sampleTradeNo: row.tradeNo,
      })
    }
    return [...map.values()].sort((left, right) => right.count - left.count)
  })

  /** 可选的基金名，去重后按名称排序 */
  const fundNames = computed(() =>
    [
      ...new Set(orders.value.map((row) => row.fundName).filter((name): name is string => !!name)),
    ].sort((left, right) => left.localeCompare(right, 'zh-CN')),
  )

  /** 可选的动作品类，只列出账单里实际出现的 */
  const actionOptions = computed(() =>
    [
      ...new Set(
        orders.value.map((row) => row.action).filter((action): action is string => !!action),
      ),
    ]
      .map((action) => ({
        value: action,
        label: orders.value.find((row) => row.action === action)?.actionLabel ?? action,
      }))
      .sort((left, right) => left.label.localeCompare(right.label, 'zh-CN')),
  )

  /** 按筛选条件过滤后的行 */
  const filteredOrders = computed(() =>
    orders.value.filter((row) => {
      if (hideImported.value && row.status === '已导入') {
        return false
      }
      if (filterFund.value && row.fundName !== filterFund.value) {
        return false
      }
      if (filterAction.value && row.action !== filterAction.value) {
        return false
      }
      if (onlyAutoConfirmed.value && !row.autoConfirmed) {
        return false
      }
      if (onlyNeedsIdentity.value && !row.needsIdentity) {
        return false
      }
      return !(onlyImportable.value && !row.selectable)
    }),
  )

  /** 当前筛选结果里可勾选的行，全选与勾选态都只看这一批 */
  const selectableInView = computed(() =>
    filteredOrders.value.filter((row) => row.selectable && row.seq != null),
  )

  /** 当前筛选结果里已勾选的行数 */
  const selectedInView = computed(() => {
    const seqs = new Set(selectableInView.value.map((row) => row.seq as number))
    return selectedSeqs.value.filter((seq) => seqs.has(seq)).length
  })

  /** 当前筛选结果是否已全选，筛选后不会再拿全量去比 */
  const allSelected = computed(
    () =>
      selectableInView.value.length > 0 && selectedInView.value === selectableInView.value.length,
  )

  /** 全选框的半选态：勾了一部分 */
  const partlySelected = computed(
    () => selectedInView.value > 0 && selectedInView.value < selectableInView.value.length,
  )

  /** 当前筛选下看不见、但仍被勾选的行数 */
  const hiddenSelectedCount = computed(() =>
    Math.max(0, selectedSeqs.value.length - selectedInView.value),
  )

  /** 当前已选账单行涉及的手工流水候选，同一流水跨多行只列一次 */
  const manualReplaceOptions = computed<ManualReplaceOption[]>(() => {
    const seqByTradeNo = new Map<string, number>()
    for (const row of orders.value as BillRowDetail[]) {
      if (row.seq != null && typeof row.tradeNo === 'string' && row.tradeNo) {
        seqByTradeNo.set(row.tradeNo, row.seq)
      }
    }
    const groups = new Map<
      string,
      {
        id: string
        revision: string
        changeType?: string
        openDate?: string
        amount?: number
        impact?: string
        ambiguous: boolean
        reason?: string
        optionTradeNos: string[][]
        fallbackTradeNos: string[]
        hasExplicitSets: boolean
      }
    >()
    for (const row of orders.value as BillRowDetail[]) {
      if (row.seq == null) {
        continue
      }
      for (const candidate of row.manualReplaceCandidates ?? []) {
        const id: unknown = candidate.id
        const revision = candidate.revision
        if (typeof id !== 'string' || !id || typeof revision !== 'string' || !revision) {
          continue
        }
        let group = groups.get(id)
        if (!group) {
          group = {
            id,
            revision,
            changeType: candidate.changeType,
            openDate: candidate.openDate,
            amount: candidate.amount,
            impact: candidate.impact,
            ambiguous: candidate.ambiguous === true,
            reason: typeof candidate.reason === 'string' ? candidate.reason : undefined,
            optionTradeNos: [],
            fallbackTradeNos: [],
            hasExplicitSets: false,
          }
          groups.set(id, group)
        }
        const sets = candidate.candidateSets ?? []
        if (sets.length) {
          group.hasExplicitSets = true
          for (const set of sets) {
            const tradeNos = (set.tradeNos ?? []).filter(
              (tradeNo): tradeNo is string => typeof tradeNo === 'string' && !!tradeNo,
            )
            if (
              tradeNos.length &&
              !group.optionTradeNos.some((item) => sameTradeNos(item, tradeNos))
            ) {
              group.optionTradeNos.push(tradeNos)
            }
          }
        } else if (typeof row.tradeNo === 'string' && row.tradeNo) {
          if (!group.fallbackTradeNos.includes(row.tradeNo)) {
            group.fallbackTradeNos.push(row.tradeNo)
          }
        }
      }
    }
    const picked = new Set(selectedSeqs.value)
    return [...groups.values()].flatMap((group) => {
      const tradeNoSets = group.hasExplicitSets
        ? group.optionTradeNos
        : group.fallbackTradeNos.length
          ? [group.fallbackTradeNos]
          : []
      const options: ManualMatchOption[] = tradeNoSets.map((tradeNos) => {
        const seqs = tradeNos
          .map((tradeNo) => seqByTradeNo.get(tradeNo))
          .filter((seq): seq is number => seq != null)
        return {
          tradeNos: [...tradeNos],
          seqs,
          selected: seqs.length === tradeNos.length && seqs.every((seq) => picked.has(seq)),
        }
      })
      if (!options.length) {
        return []
      }
      return [
        {
          id: group.id,
          revision: group.revision,
          changeType: group.changeType,
          openDate: group.openDate,
          amount: group.amount,
          impact: group.impact,
          ambiguous: group.ambiguous,
          reason: group.reason,
          options,
        },
      ]
    })
  })

  /** 比较两组交易号是否指向同一组账单，忽略顺序 */
  function sameTradeNos(left: string[], right: string[]): boolean {
    if (left.length !== right.length) {
      return false
    }
    const a = [...left].sort()
    const b = [...right].sort()
    return a.every((value, index) => value === b[index])
  }

  /** 清理已失效的绑定：候选消失、版本变化或对应账单不再全部勾选 */
  function pruneReplaceMatches(): void {
    const optionById = new Map(manualReplaceOptions.value.map((item) => [item.id, item]))
    replaceChangeMatches.value = replaceChangeMatches.value.filter((binding) => {
      const option = optionById.get(binding.changeId)
      if (!option || option.revision !== binding.revision) {
        return false
      }
      const found = option.options.find((item) => sameTradeNos(item.tradeNos, binding.tradeNos))
      return !!found && found.selected
    })
  }

  watch(replaceManual, (enabled) => {
    if (!enabled) {
      replaceChangeMatches.value = []
    }
  })

  watch([selectedSeqs, manualReplaceOptions], pruneReplaceMatches, { flush: 'post' })

  /** 为一条手工流水选择或取消一组账单对应方案，同一条手工流水只保留一组 */
  function toggleManualMatch(option: ManualReplaceOption, tradeNos: string[]): void {
    if (!replaceManual.value) {
      return
    }
    const chosen = option.options.find((item) => sameTradeNos(item.tradeNos, tradeNos))
    if (!chosen || !chosen.selected) {
      return
    }
    const exists = replaceChangeMatches.value.some(
      (binding) => binding.changeId === option.id && sameTradeNos(binding.tradeNos, tradeNos),
    )
    if (exists) {
      replaceChangeMatches.value = replaceChangeMatches.value.filter(
        (binding) => !(binding.changeId === option.id && sameTradeNos(binding.tradeNos, tradeNos)),
      )
      return
    }
    replaceChangeMatches.value = [
      ...replaceChangeMatches.value.filter((binding) => binding.changeId !== option.id),
      { changeId: option.id, revision: option.revision, tradeNos: [...tradeNos] },
    ]
  }

  /** 判断某条手工流水的某组账单方案是否已被选中 */
  function isManualMatchSelected(changeId: string, tradeNos: string[]): boolean {
    return replaceChangeMatches.value.some(
      (binding) => binding.changeId === changeId && sameTradeNos(binding.tradeNos, tradeNos),
    )
  }

  /** 判断某条手工流水的某组账单方案在确认页上的角色 */
  function manualOptionRole(option: ManualReplaceOption, tradeNos: string[]): string {
    if (!option.options.some((item) => sameTradeNos(item.tradeNos, tradeNos) && item.selected)) {
      return ''
    }
    if (isManualMatchSelected(option.id, tradeNos)) {
      return '替换手工记录'
    }
    if (option.options.some((item) => isManualMatchSelected(option.id, item.tradeNos))) {
      return '作为独立交易导入'
    }
    return ''
  }

  /** 取某条账单行在本次替换选择中的角色，供逐行确认 */
  function manualRoleOf(row: API.AlipayImportRow): string {
    if (!replaceManual.value || typeof row.tradeNo !== 'string' || !row.tradeNo) {
      return ''
    }
    const detail = row as BillRowDetail
    if (
      !(detail.manualReplaceCandidates?.length ?? 0) ||
      !selectedSeqs.value.includes(row.seq ?? -1)
    ) {
      return ''
    }
    if (
      replaceChangeMatches.value.some((binding) => binding.tradeNos.includes(row.tradeNo as string))
    ) {
      return '替换手工记录'
    }
    const ids = new Set(
      (detail.manualReplaceCandidates ?? [])
        .map((candidate) => candidate.id)
        .filter((id): id is string => typeof id === 'string' && !!id),
    )
    return replaceChangeMatches.value.some((binding) => ids.has(binding.changeId))
      ? '作为独立交易导入'
      : ''
  }

  /** 品种变化后清掉该行不再可信的手工对应信息与绑定 */
  function resetManualInfo(rows: API.AlipayImportRow[]): void {
    const affected = new Set<string>()
    for (const row of rows) {
      if (typeof row.tradeNo === 'string' && row.tradeNo) {
        affected.add(row.tradeNo)
      }
      const detail = row as BillRowDetail
      detail.manualReplaceCandidates = undefined
      detail.manualMatchReason = undefined
      row.hasManualRecord = false
      row.manualAmount = undefined
    }
    if (affected.size && replaceChangeMatches.value.length) {
      replaceChangeMatches.value = replaceChangeMatches.value.filter((binding) =>
        binding.tradeNos.every((tradeNo) => !affected.has(tradeNo)),
      )
    }
  }

  /** 选中账单文件后上传识别，结果只进内存不写库 */
  async function onPickBill(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    // 清空 value，同一个文件再选一次也能触发 change
    input.value = ''
    if (!file) {
      return
    }
    if (submitting.value) {
      return
    }
    const round = ++activeRound
    billName.value = file.name
    orders.value = []
    selectedSeqs.value = []
    filterFund.value = ''
    filterAction.value = ''
    onlyImportable.value = false
    onlyAutoConfirmed.value = false
    onlyNeedsIdentity.value = false
    hideImported.value = true
    replaceManual.value = true
    replaceChangeMatches.value = []
    codeEntrySeq.value = null
    codeEntry.value = ''
    codeHint.value = ''
    registering.value = new Set()
    resolving.value = new Set()
    pullingNav.value = false
    importError.value = ''
    submitNote.value = ''
    importing.value = true
    try {
      const result = await previewBill({}, file, { silent: true })
      if (round !== activeRound) {
        return
      }
      orders.value = result.data ?? []
      // 默认只勾上识别完且能直接落库的行，其余留给人处理
      selectedSeqs.value = orders.value
        .filter((row) => row.selectable && row.seq != null)
        .map((row) => row.seq as number)
      if (!orders.value.length) {
        importError.value = '账单里没有识别到基金申赎记录，确认选的是「交易记录明细」文件'
      } else {
        ElMessage.success(`识别出 ${orders.value.length} 条，请逐条确认`)
      }
    } catch (error) {
      if (round !== activeRound) {
        return
      }
      orders.value = []
      selectedSeqs.value = []
      importError.value = `识别失败：${messageOf(error)}`
    } finally {
      if (round === activeRound) {
        importing.value = false
      }
    }
  }

  /** 清除筛选，回到全部记录 */
  function clearFilter(): void {
    filterFund.value = ''
    filterAction.value = ''
    onlyImportable.value = false
    onlyAutoConfirmed.value = false
    onlyNeedsIdentity.value = false
    hideImported.value = true
  }

  /** 清掉会隐藏已勾选行的筛选，保留当前勾选 */
  function revealSelected(): void {
    filterFund.value = ''
    filterAction.value = ''
    onlyImportable.value = false
    onlyAutoConfirmed.value = false
    onlyNeedsIdentity.value = false
    hideImported.value = false
  }

  /** 勾选或取消一行 */
  function toggleRow(row: API.AlipayImportRow): void {
    const seq = row.seq
    if (seq == null || !row.selectable) {
      return
    }
    selectedSeqs.value = selectedSeqs.value.includes(seq)
      ? selectedSeqs.value.filter((item) => item !== seq)
      : [...selectedSeqs.value, seq]
  }

  /** 全选或全不选当前筛选结果里可导入的行，只动这一批 */
  function toggleAll(checked: boolean): void {
    const inView = selectableInView.value.map((row) => row.seq as number)
    if (checked) {
      // 保留其他筛选下已勾选的，再并入本屏这批，避免切换筛选时丢失已选
      selectedSeqs.value = [...new Set([...selectedSeqs.value, ...inView])]
      return
    }
    const drop = new Set(inView)
    selectedSeqs.value = selectedSeqs.value.filter((seq) => !drop.has(seq))
  }

  /** 清空全部勾选，跨筛选保留时用它一键归零 */
  function clearSelection(): void {
    selectedSeqs.value = []
  }

  /** 给勾选行涉及的每只基金补拉净值，导入报缺净值后一键解决 */
  async function pullSelectedNetWorth(): Promise<void> {
    const round = activeRound
    const picked = orders.value.filter(
      (row) => row.seq != null && selectedSeqs.value.includes(row.seq),
    )
    const codes = [
      ...new Set(picked.map((row) => row.fundCode).filter((code): code is string => !!code)),
    ]
    if (!codes.length) {
      submitNote.value = '勾选的行都还没有代码，先确认身份再来补拉'
      return
    }
    pullingNav.value = true
    submitNote.value = ''
    let total = 0
    const failed: string[] = []
    for (const code of codes) {
      try {
        const result = await refreshNetWorth({ fundCode: code })
        if (round !== activeRound) {
          return
        }
        const added = result.data ?? 0
        if (added < 0) {
          failed.push(code)
        } else {
          total += added
        }
      } catch (error) {
        failed.push(`${code}（${messageOf(error)}）`)
      }
    }
    if (round !== activeRound) {
      return
    }
    pullingNav.value = false
    submitNote.value = failed.length
      ? `补拉完成，新增 ${total} 条；失败 ${failed.join('、')}`
      : `补拉完成，共新增 ${total} 条净值`
    // 补到了就提醒可以重试
    if (total > 0) {
      ElMessage.success(`已补入 ${total} 条净值，可以重新导入`)
    }
  }

  /** 给某只已选定的基金补拉净值，缺净值导致导入失败时用它就地解决 */
  async function pullNetWorth(item: PendingIdentity): Promise<void> {
    const round = activeRound
    const code = item.fundCode
    if (!code) {
      codeHint.value = '还没有代码，请先选定或手填代码'
      return
    }
    const key = `nav-${item.key}`
    resolving.value = new Set([...resolving.value, key])
    codeHint.value = ''
    try {
      const result = await refreshNetWorth({ fundCode: code, fundName: item.billName })
      if (round !== activeRound) {
        return
      }
      const added = result.data ?? 0
      if (added < 0) {
        codeHint.value = `补拉 ${code} 的净值失败，请稍后再试或到持仓页手动补录`
        return
      }
      codeHint.value =
        added > 0
          ? `已为 ${code} 补入 ${added} 条净值，可以重新导入`
          : `${code} 的净值已是最新，没有新增`
    } catch (error) {
      if (round === activeRound) {
        codeHint.value = `补拉净值失败：${messageOf(error)}`
      }
    } finally {
      if (round === activeRound) {
        const next = new Set(resolving.value)
        next.delete(key)
        resolving.value = next
      }
    }
  }

  /** 多候选行选定一只基金，选定后该行才可勾选 */
  function pickCandidate(row: API.AlipayImportRow, fundCode: string): void {
    const candidate = (row.candidates ?? []).find((item) => item.fundCode === fundCode)
    const changed = row.varietyKey !== candidate?.varietyKey || row.fundCode !== candidate?.fundCode
    row.fundCode = candidate?.fundCode
    row.varietyKey = candidate?.varietyKey
    // 选到已注册的那只才能提交，未注册的仍要先回去确认身份
    row.selectable = Boolean(candidate?.registered)
    if (changed) {
      resetManualInfo([row])
    }
    if (!row.selectable && row.seq != null) {
      selectedSeqs.value = selectedSeqs.value.filter((seq) => seq !== row.seq)
    }
  }

  /** 提交勾选的行，一次请求，服务端按基金分组各走一个事务，某只基金不合只跳过它自己 */
  async function onSubmit(): Promise<void> {
    if (submitting.value || importing.value) {
      return
    }
    const round = activeRound
    const picked = orders.value.filter(
      (row) => row.seq != null && selectedSeqs.value.includes(row.seq),
    )
    if (!picked.length) {
      return
    }
    if (hiddenSelectedCount.value > 0) {
      if (selectedInView.value === 0) {
        submitNote.value = `当前筛选隐藏了全部 ${selectedSeqs.value.length} 条已选记录，请先点「查看已选」核对后再提交`
        return
      }
      if (
        !window.confirm(
          `有 ${hiddenSelectedCount.value} 条已选记录不在当前筛选结果中；本次仍会一并提交共 ${selectedSeqs.value.length} 条，确认继续？`,
        )
      ) {
        submitNote.value = `已取消提交；当前筛选隐藏了 ${hiddenSelectedCount.value} 条已选记录，请先核对`
        return
      }
    }
    const replaceEnabled = replaceManual.value
    const candidates = manualReplaceOptions.value
    const bindings = replaceEnabled
      ? replaceChangeMatches.value.filter((binding) => {
          const option = candidates.find((item) => item.id === binding.changeId)
          return (
            !!option &&
            option.revision === binding.revision &&
            option.options.some(
              (item) => item.selected && sameTradeNos(item.tradeNos, binding.tradeNos),
            )
          )
        })
      : []
    if (replaceEnabled && candidates.length > 0 && bindings.length === 0) {
      if (
        !window.confirm(
          `本账单涉及 ${candidates.length} 条手工流水候选，你尚未明确选择对应账单。继续后服务端会安全拒绝相关基金组，保留手工流水；仍要提交其他行？`,
        )
      ) {
        submitNote.value =
          '已取消提交；请先明确选择要替换的手工流水与对应账单，或不勾选「以账单为准」'
        return
      }
    }
    if (bindings.length > 0) {
      if (
        !window.confirm(
          `本次仅替换明确勾选的 ${bindings.length} 条手工流水；其余候选保留，未确认对应关系的基金组会被服务端暂停。确认继续导入？`,
        )
      ) {
        submitNote.value = '已取消提交，替换选择仍保留供核对'
        return
      }
    }
    if (!replaceEnabled && candidates.length > 0) {
      if (
        !window.confirm(
          '已关闭「以账单为准」：原手工流水与所选账单会同时保留，可能重复入账。确认继续导入？',
        )
      ) {
        submitNote.value = '已取消提交；如需避免重复入账，请恢复「以账单为准」并选择对应账单'
        return
      }
    }
    submitting.value = true
    submitNote.value = ''
    // 先本地拦一次：未确认身份的行不能提交，直接列出是哪几只
    const blocked = picked.filter((row) => row.needsIdentity)
    if (blocked.length) {
      submitting.value = false
      const names = [...new Set(blocked.map((row) => row.varietyName ?? row.fundName ?? '未知'))]
      submitNote.value = `有 ${blocked.length} 行还没确认身份，请先确认再导入：${names.join('、')}`
      onlyNeedsIdentity.value = true
      return
    }
    try {
      const body: API.HoldingImportRequest & {
        replaceChangeMatches?: ReplaceChangeMatch[]
      } = {
        rows: picked.map(toImportRow),
        replaceManual: replaceEnabled,
      }
      if (bindings.length) {
        body.replaceChangeMatches = bindings.map((binding) => ({
          changeId: binding.changeId,
          revision: binding.revision,
          tradeNos: [...binding.tradeNos],
        }))
      }
      const result = await importBatch(body)
      if (round !== activeRound) {
        return
      }
      const vo = result.data
      if (bindings.length) {
        replaceChangeMatches.value = []
      }
      const checked = reconcileImportResult(picked, vo)
      const confirmed = new Set(checked.confirmedSeqs)
      const unknown = new Map(checked.unknown.map((item) => [item.seq, item.message]))
      const failed = new Map(checked.failed.map((item) => [item.seq, item.message]))
      if (confirmed.size) {
        orders.value = orders.value.filter((row) => row.seq == null || !confirmed.has(row.seq))
      }
      selectedSeqs.value = selectedSeqs.value.filter(
        (seq) => !confirmed.has(seq) && !unknown.has(seq),
      )
      checked.failed.forEach((item) => {
        const row = orders.value.find((entry) => entry.seq === item.seq)
        if (row) {
          row.status = '导入失败'
          row.reason = item.message
          row.selectable = true
        }
      })
      checked.unknown.forEach((item) => {
        const row = orders.value.find((entry) => entry.seq === item.seq)
        if (row) {
          row.status = '结果未知'
          row.reason = `${item.message}；已取消默认重试，请先核对持仓流水或重新预览`
          row.selectable = false
        }
      })
      const notes: string[] = []
      if (confirmed.size) {
        ElMessage.success(`已确认导入 ${confirmed.size} 条`)
      }
      if (checked.anomalies.length) {
        notes.push(`回执明细异常：${checked.anomalies.join('；')}`)
      }
      if (checked.failed.length) {
        notes.push(`明确失败 ${checked.failed.length} 条，已保留原因，可修正后重试`)
      }
      if (checked.unknown.length) {
        notes.push(
          `结果未知 ${checked.unknown.length} 条，已保留并取消默认重试，请先核对流水或重新预览`,
        )
      }
      if (!confirmed.size && vo?.note) {
        notes.push(vo.note)
      }
      if (
        !confirmed.size &&
        !checked.failed.length &&
        !checked.unknown.length &&
        !checked.anomalies.length
      ) {
        notes.push('没有收到可确认的成功明细，请核对回执')
      }
      submitNote.value = notes.join('；')
      if (failed.size && confirmed.size === 0 && !unknown.size) {
        const firstFailure = checked.failed[0]?.message
        if (firstFailure) {
          submitNote.value += `；首个原因：${firstFailure}`
        }
      }
    } catch (error) {
      if (round === activeRound) {
        replaceChangeMatches.value = []
        const submitted = new Set(picked.map((row) => row.seq))
        selectedSeqs.value = selectedSeqs.value.filter((seq) => !submitted.has(seq))
        for (const row of orders.value) {
          if (submitted.has(row.seq)) {
            row.selectable = false
            row.status = '结果未知'
            row.reason = '未收到导入结果，请先核对流水或重新预览'
          }
        }
        submitNote.value = `未能确认本次提交结果，已取消默认重试。请先核对流水或重新预览（${messageOf(error)}）`
      }
    } finally {
      if (round === activeRound) {
        submitting.value = false
      }
    }
  }

  /** 在身份栏里选定候选代码，把该基金名下所有行都改成这个代码 */
  function pickIdentityCode(item: PendingIdentity, code: string): void {
    if (!code) {
      return
    }
    const candidate = item.candidates.find((entry) => entry.fundCode === code)
    item.fundCode = code
    item.varietyName = candidate?.fundName ?? item.varietyName
    // 同步到每一行，否则确认时按旧代码去注册，等于白选
    const affected: API.AlipayImportRow[] = []
    for (const row of orders.value) {
      if (!row.needsIdentity || row.status === '已导入') {
        continue
      }
      // 按账单名同步，选了代码后 fundCode 已经变了，不能再用它匹配
      if (row.fundName !== item.billName) {
        continue
      }
      row.fundCode = code
      row.varietyName = candidate?.fundName ?? row.varietyName
      row.varietyKey = candidate?.varietyKey ?? row.varietyKey
      row.identityConfirmed = candidate?.registered === true
      row.status = candidate?.registered ? '可导入' : '待注册'
      row.selectable = false
      row.reason = candidate?.registered
        ? `已选定代码 ${code}，点「确认身份」后可导入`
        : `已选定代码 ${code}，点「确认身份」注册后即可导入`
      affected.push(row)
    }
    resetManualInfo(affected)
  }

  /** 确认整只基金的身份，一次把该基金下所有待确认的行都放开 */
  async function confirmPendingIdentity(item: PendingIdentity): Promise<void> {
    await confirmOne(item, item.fundCode)
  }

  /** 手填代码后只做查询，把查到的名称与代码回填出来让人核对 */
  async function resolvePendingIdentity(item: PendingIdentity): Promise<void> {
    const round = activeRound
    const code = codeEntry.value.trim()
    if (!/^\d{6}$/.test(code)) {
      codeHint.value = '代码必须是 6 位数字'
      return
    }
    resolving.value = new Set([...resolving.value, item.key])
    codeHint.value = ''
    try {
      const result = await resolveFundCode({ fundCode: code, fundName: item.billName })
      if (round !== activeRound) {
        return
      }
      const vo = result.data
      if (!vo?.found) {
        // 查不到就先跳过这一个，不猜；把查询结果清空，避免误确认旧值
        item.fundCode = undefined
        item.varietyName = undefined
        item.resolvedHint = undefined
        codeHint.value = vo?.note ?? `基金全集里没有 ${code}`
        return
      }
      // 只回填，不注册、不放开任何行，等使用者点「确认身份」
      item.fundCode = vo.fundCode ?? code
      item.varietyName = vo.fundName ?? item.varietyName
      item.varietyType = vo.fundType ?? item.varietyType
      item.resolvedHint = vo.note ?? ''
      // 收起输入框，切成「已查到，请确认」那一屏，让人看清结果再决定
      codeEntrySeq.value = null
      ElMessage.success(`已查到 ${vo.fundName ?? code}，请核对后确认`)
    } catch (error) {
      if (round === activeRound) {
        codeHint.value = `查询失败：${messageOf(error)}`
      }
    } finally {
      if (round === activeRound) {
        const next = new Set(resolving.value)
        next.delete(item.key)
        resolving.value = next
      }
    }
  }

  /** 注册某只基金并把该基金下所有待确认的行一次性转为可导入 */
  async function confirmOne(item: PendingIdentity, code?: string): Promise<void> {
    const round = activeRound
    if (!code) {
      codeHint.value = '这只基金还没有代码，请先手填代码'
      return
    }
    registering.value = new Set([...registering.value, item.key])
    codeHint.value = ''
    try {
      const result = await confirmCandidate({ code })
      if (round !== activeRound) {
        return
      }
      const variety = result.data
      const varietyKey = variety?.varietyKey
      let opened = 0
      const affected: API.AlipayImportRow[] = []
      for (const row of orders.value) {
        if (!row.needsIdentity || row.status === '已导入') {
          continue
        }
        // 选了代码之后 fundCode 会变，按账单名匹配才不会漏
        if (row.fundName !== item.billName) {
          continue
        }
        row.varietyKey = varietyKey
        row.fundCode = variety?.varietyCode ?? code
        // 名称仍以账单为准，库内名称只放「识别为」
        row.varietyName = variety?.varietyName ?? row.varietyName
        row.varietyType = variety?.varietyType ?? row.varietyType
        row.identityConfirmed = true
        row.needsIdentity = false
        row.status = '可导入'
        row.reason = `已确认 ${variety?.varietyName ?? code}，可以导入`
        row.selectable = true
        affected.push(row)
        opened++
      }
      resetManualInfo(affected)
      ElMessage.success(`已确认 ${variety?.varietyName ?? code}，放开 ${opened} 笔`)
      // 已确认完毕，清掉「已查到」那一屏，该基金已从身份栏消失
      item.resolvedHint = undefined
    } catch (error) {
      if (round === activeRound) {
        codeHint.value = `确认身份失败：${messageOf(error)}`
      }
    } finally {
      if (round === activeRound) {
        const next = new Set(registering.value)
        next.delete(item.key)
        registering.value = next
      }
    }
  }

  /** 打开某条待确认身份的手填代码输入 */
  function startCodeEntryForPending(item: PendingIdentity): void {
    codeEntrySeq.value = item.key
    codeEntry.value = item.fundCode ?? ''
    codeHint.value = ''
    // 重新查时先清掉上一次的结果，否则会一直停在「已查到」那一屏
    item.resolvedHint = undefined
  }

  /** 打开某一行的手填代码输入，用于完全没匹配上的行 */
  function startCodeEntry(row: API.AlipayImportRow): void {
    codeEntrySeq.value = rowKeyOf(row)
    codeEntry.value = row.fundCode ?? ''
    codeHint.value = ''
  }

  /** 收起手填代码输入 */
  function cancelCodeEntry(): void {
    codeEntrySeq.value = null
    codeEntry.value = ''
    codeHint.value = ''
  }

  /** 对完全没匹配上的行按手填代码反查，只回填名称供核对，不放开 */
  async function resolveCode(row: API.AlipayImportRow): Promise<void> {
    const round = activeRound
    const code = codeEntry.value.trim()
    if (!/^\d{6}$/.test(code)) {
      codeHint.value = '代码必须是 6 位数字'
      return
    }
    const key = rowKeyOf(row)
    resolving.value = new Set([...resolving.value, key])
    codeHint.value = ''
    try {
      const result = await resolveFundCode({ fundCode: code, fundName: row.fundName })
      if (round !== activeRound) {
        return
      }
      const vo = result.data
      if (!vo?.found) {
        // 查不到就先跳过这一笔，留给人工审核，不瞎猜
        row.fundCode = undefined
        row.varietyName = row.fundName
        codeHint.value = vo?.note ?? `基金全集里没有 ${code}`
        return
      }
      // 只回填，不放开，等使用者在本行点「确认身份」
      row.fundCode = vo.fundCode ?? code
      row.varietyName = vo.fundName ?? row.varietyName
      row.varietyType = vo.fundType ?? row.varietyType
      row.varietyKey = vo.varietyKey
      row.identityConfirmed = vo.registered === true
      row.status = '待确认'
      row.selectable = false
      row.reason = `已查到 ${vo.fundName ?? code}，确认无误请点「确认身份」`
      resetManualInfo([row])
      codeHint.value = ''
      cancelCodeEntry()
      ElMessage.success(`已查到 ${vo.fundName ?? code}，请核对后确认`)
    } catch (error) {
      if (round === activeRound) {
        codeHint.value = `查询失败：${messageOf(error)}`
      }
    } finally {
      if (round === activeRound) {
        const next = new Set(resolving.value)
        next.delete(key)
        resolving.value = next
      }
    }
  }

  return {
    billName,
    importing,
    submitting,
    importError,
    submitNote,
    orders,
    selectedSeqs,
    registering,
    resolving,
    pullingNav,
    replaceManual,
    codeEntrySeq,
    codeEntry,
    codeHint,
    filterFund,
    filterAction,
    onlyImportable,
    onlyAutoConfirmed,
    onlyNeedsIdentity,
    hideImported,
    importedCount,
    autoConfirmedCount,
    needsIdentityCount,
    pendingIdentities,
    fundNames,
    actionOptions,
    filteredOrders,
    selectableInView,
    selectedInView,
    hiddenSelectedCount,
    manualReplaceOptions,
    replaceChangeMatches,
    toggleManualMatch,
    isManualMatchSelected,
    manualOptionRole,
    manualRoleOf,
    allSelected,
    partlySelected,
    onPickBill,
    clearFilter,
    revealSelected,
    toggleRow,
    toggleAll,
    clearSelection,
    pullSelectedNetWorth,
    pullNetWorth,
    pickCandidate,
    onSubmit,
    pickIdentityCode,
    confirmPendingIdentity,
    resolvePendingIdentity,
    startCodeEntryForPending,
    startCodeEntry,
    cancelCodeEntry,
    resolveCode,
  }
}

/** 账单导入组合式函数的公开状态与操作 */
export type BillImportState = ReturnType<typeof useBillImport>
