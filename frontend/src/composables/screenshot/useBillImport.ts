/** 账单导入：预览识别、筛选勾选、身份确认、净值补拉与批量入库 */
import { computed, ref } from 'vue'
import { preview as previewBill } from '@/api/alipayImportController'
import {
  confirm as confirmCandidate,
  refreshNetWorth,
  resolve as resolveFundCode,
} from '@/api/fundController'
import { importBatch } from '@/api/holdingController'
import { ElMessage } from '@/ui/message'
import { importFailHint, rowKeyOf, toImportRow } from './billRules'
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

/** 管理账单导入的全部状态与操作 */
export function useBillImport() {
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

  /** 选中账单文件后上传识别，结果只进内存不写库 */
  async function onPickBill(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement
    const file = input.files?.[0]
    // 清空 value，同一个文件再选一次也能触发 change
    input.value = ''
    if (!file) {
      return
    }
    billName.value = file.name
    importError.value = ''
    submitNote.value = ''
    importing.value = true
    try {
      const result = await previewBill({}, file, { silent: true })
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
      orders.value = []
      selectedSeqs.value = []
      importError.value = `识别失败：${messageOf(error)}`
    } finally {
      importing.value = false
    }
  }

  /** 清除筛选，回到全部记录 */
  function clearFilter(): void {
    filterFund.value = ''
    filterAction.value = ''
    onlyImportable.value = false
    hideImported.value = true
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
      codeHint.value = `补拉净值失败：${messageOf(error)}`
    } finally {
      const next = new Set(resolving.value)
      next.delete(key)
      resolving.value = next
    }
  }

  /** 多候选行选定一只基金，选定后该行才可勾选 */
  function pickCandidate(row: API.AlipayImportRow, fundCode: string): void {
    const candidate = (row.candidates ?? []).find((item) => item.fundCode === fundCode)
    row.fundCode = candidate?.fundCode
    row.varietyKey = candidate?.varietyKey
    // 选到已注册的那只才能提交，未注册的仍要先回去确认身份
    row.selectable = Boolean(candidate?.registered)
    if (!row.selectable && row.seq != null) {
      selectedSeqs.value = selectedSeqs.value.filter((seq) => seq !== row.seq)
    }
  }

  /** 提交勾选的行，一次请求，服务端按基金分组各走一个事务，某只基金不合只跳过它自己 */
  async function onSubmit(): Promise<void> {
    const picked = orders.value.filter(
      (row) => row.seq != null && selectedSeqs.value.includes(row.seq),
    )
    if (!picked.length) {
      return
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
      const result = await importBatch({
        rows: picked.map(toImportRow),
        replaceManual: replaceManual.value,
      })
      const vo = result.data
      // 只有写入成功的行才从待确认里移走；被跳过的基金原样留着等处理
      const failedSeqs = new Set(
        (vo?.rows ?? []).filter((item) => item.success === false).map((item) => item.seq ?? -1),
      )
      const resolvedSeqs = new Set(
        picked.map((row) => row.seq ?? -1).filter((seq) => !failedSeqs.has(seq)),
      )
      if (!resolvedSeqs.size) {
        const firstBad = (vo?.rows ?? []).find((item) => item.success === false)
        submitNote.value = vo?.note
          ? `${vo.note}${firstBad?.message ? `；首个原因：${firstBad.message}` : ''}`
          : importFailHint('全部行都未写入')
        return
      }
      orders.value = orders.value.filter((row) => row.seq == null || !resolvedSeqs.has(row.seq))
      selectedSeqs.value = selectedSeqs.value.filter((seq) => !resolvedSeqs.has(seq))
      ElMessage.success(`已导入 ${vo?.importedCount ?? resolvedSeqs.size} 条`)
      if (failedSeqs.size) {
        const skipped = [
          ...new Set(
            (vo?.rows ?? [])
              .filter((item) => item.success === false)
              .map((item) => item.varietyName ?? '某只基金'),
          ),
        ]
        submitNote.value = `以下基金因数据不合被跳过，其余已写入：${skipped.join('、')}`
      }
    } catch (error) {
      submitNote.value = importFailHint(messageOf(error))
    } finally {
      submitting.value = false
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
    }
  }

  /** 确认整只基金的身份，一次把该基金下所有待确认的行都放开 */
  async function confirmPendingIdentity(item: PendingIdentity): Promise<void> {
    await confirmOne(item, item.fundCode)
  }

  /** 手填代码后只做查询，把查到的名称与代码回填出来让人核对 */
  async function resolvePendingIdentity(item: PendingIdentity): Promise<void> {
    const code = codeEntry.value.trim()
    if (!/^\d{6}$/.test(code)) {
      codeHint.value = '代码必须是 6 位数字'
      return
    }
    resolving.value = new Set([...resolving.value, item.key])
    codeHint.value = ''
    try {
      const result = await resolveFundCode({ fundCode: code, fundName: item.billName })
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
      codeHint.value = `查询失败：${messageOf(error)}`
    } finally {
      const next = new Set(resolving.value)
      next.delete(item.key)
      resolving.value = next
    }
  }

  /** 注册某只基金并把该基金下所有待确认的行一次性转为可导入 */
  async function confirmOne(item: PendingIdentity, code?: string): Promise<void> {
    if (!code) {
      codeHint.value = '这只基金还没有代码，请先手填代码'
      return
    }
    registering.value = new Set([...registering.value, item.key])
    codeHint.value = ''
    try {
      const result = await confirmCandidate({ code })
      const variety = result.data
      const varietyKey = variety?.varietyKey
      let opened = 0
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
        opened++
      }
      ElMessage.success(`已确认 ${variety?.varietyName ?? code}，放开 ${opened} 笔`)
      // 已确认完毕，清掉「已查到」那一屏，该基金已从身份栏消失
      item.resolvedHint = undefined
    } catch (error) {
      codeHint.value = `确认身份失败：${messageOf(error)}`
    } finally {
      const next = new Set(registering.value)
      next.delete(item.key)
      registering.value = next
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
      codeHint.value = ''
      cancelCodeEntry()
      ElMessage.success(`已查到 ${vo.fundName ?? code}，请核对后确认`)
    } catch (error) {
      codeHint.value = `查询失败：${messageOf(error)}`
    } finally {
      const next = new Set(resolving.value)
      next.delete(key)
      resolving.value = next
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
    allSelected,
    partlySelected,
    onPickBill,
    clearFilter,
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
