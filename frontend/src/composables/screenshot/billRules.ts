/** 账单待确认行的取值、手续费换算与导入映射规则 */

/** 取某行的操作键，确认中/查询中/手填输入框都用它对齐 */
export function rowKeyOf(row: API.AlipayImportRow): string {
  return String(row.seq ?? row.tradeNo ?? row.fundName ?? '')
}

/** 取转换行退回余额宝的找零 */
export function refundOf(row: API.AlipayImportRow): number {
  return Number(row.refundAmount ?? 0)
}

/** 取转换行的转出所得，缺字段时退回账单金额 */
export function transferOutOf(row: API.AlipayImportRow): number {
  return Number(row.transferOutAmount ?? row.amount ?? 0)
}

/** 取转换行的手续费，账单没有这一列，只有人工补填后才有值 */
export function feeOf(row: API.AlipayImportRow): number {
  return Number(row.feeAmount ?? 0)
}

/** 取后端给的账目风险提示，无风险时为空串 */
export function ledgerWarningOf(row: API.AlipayImportRow): string {
  return row.ledgerWarning ?? ''
}

/** 取预览行上的手工对应歧义说明，旧后端缺字段时为空串 */
export function manualMatchReasonOf(row: API.AlipayImportRow): string {
  const detail = row as API.AlipayImportRow & { manualMatchReason?: string }
  return typeof detail.manualMatchReason === 'string' ? detail.manualMatchReason : ''
}

/** 就地改转换行的手续费，并同步重算转出所得，避免份额反推偏小 */
export function onFeeChange(row: API.AlipayImportRow, value: string | number): void {
  const fee = Number(value)
  if (!Number.isFinite(fee) || fee < 0) {
    return
  }
  row.feeAmount = fee
  row.transferOutAmount = Number(row.amount ?? 0) + Number(row.refundAmount ?? 0) + fee
}

/** 把导入失败原因翻成下一步该做什么，缺净值这类有明确解法 */
export function importFailHint(raw: string): string {
  if (raw.includes('净值')) {
    return `${raw}。解决办法：打开一次「持仓」总览页让它拉净值，或到持仓页手动补录这一笔`
  }
  return `导入失败：${raw}`
}

/** 把待确认行转成批量导入的一行 */
export function toImportRow(row: API.AlipayImportRow): API.HoldingImportRow {
  const isConvertOut = row.action === 'CONVERT'
  // 转入侧取自己的净值日，与转出侧不是同一天
  const isConvertIn = row.action === 'CONVERT_IN'
  const tradeDate = isConvertIn
    ? (row.transferInDate ?? row.confirmDate ?? undefined)
    : (row.transferOutDate ?? row.confirmDate ?? undefined)
  return {
    seq: row.seq,
    varietyKey: row.varietyKey,
    action: row.action,
    // 转换转出侧按「转出所得」记账，转入侧与买卖按账单金额
    amount: row.amount ?? undefined,
    transferOutAmount: isConvertOut ? transferOutOf(row) : undefined,
    feeAmount: isConvertOut ? feeOf(row) : undefined,
    tradeDate,
    tradeNo: row.tradeNo ?? undefined,
    note: isConvertOut ? `转换转出至「${row.targetFundName ?? '转入基金'}」` : undefined,
  }
}

/** 一次导入回执按本次提交序号核对后的结果 */
export interface ImportReconcileResult {
  /** 能唯一确认成功的行序号 */
  confirmedSeqs: number[]
  /** 明确失败的行序号与原因 */
  failed: { seq: number; message: string }[]
  /** 缺失、重复、冲突或结果不明的行 */
  unknown: { seq: number; message: string }[]
  /** 回执明细异常提示 */
  anomalies: string[]
}

/**
 * 按提交序号核对回执，仅把唯一且 success=true 的行视为确认成功
 *
 * @param submitted 本次提交的行
 * @param vo 后端逐行回执
 * @returns 确认成功、明确失败、未知结果与异常提示
 */
export function reconcileImportResult(
  submitted: API.AlipayImportRow[],
  vo?: API.HoldingImportResultVO,
): ImportReconcileResult {
  const submittedSeqs = submitted.map((row) => row.seq).filter((seq): seq is number => seq != null)
  const submittedSet = new Set(submittedSeqs)
  const bySeq = new Map<number, API.Row[]>()
  const rows = vo?.rows ?? []
  rows.forEach((item) => {
    if (item.seq == null) {
      return
    }
    const list = bySeq.get(item.seq) ?? []
    list.push(item)
    bySeq.set(item.seq, list)
  })
  const confirmedSeqs: number[] = []
  const failed: { seq: number; message: string }[] = []
  const unknown: { seq: number; message: string }[] = []
  submittedSeqs.forEach((seq) => {
    const matches = bySeq.get(seq) ?? []
    if (matches.length === 0) {
      unknown.push({ seq, message: '结果未知：回执缺少该行，请先核对流水或重新预览' })
      return
    }
    if (matches.length > 1) {
      unknown.push({ seq, message: '回执中该行出现多次，结果冲突，请先核对流水或重新预览' })
      return
    }
    const row = matches[0]
    if (!row) {
      unknown.push({ seq, message: '结果未知：回执缺少该行，请先核对流水或重新预览' })
      return
    }
    if (row.success === true) {
      confirmedSeqs.push(seq)
      return
    }
    if (row.success === false) {
      failed.push({ seq, message: row.message ?? '后端未给出失败原因' })
      return
    }
    unknown.push({ seq, message: '回执未明确是否成功，请先核对流水或重新预览' })
  })
  const anomalies: string[] = []
  const extraSeqs = rows
    .map((item) => item.seq)
    .filter((seq): seq is number => seq != null && !submittedSet.has(seq))
  if (extraSeqs.length) {
    anomalies.push(`回执包含本次未提交的序号：${[...new Set(extraSeqs)].join('、')}`)
  }
  if (rows.some((item) => item.seq == null)) {
    anomalies.push('回执存在缺少序号的行')
  }
  if (vo?.importedCount != null && vo.importedCount !== confirmedSeqs.length) {
    anomalies.push(
      `服务端报告写入 ${vo.importedCount} 条，但可唯一确认成功的明细为 ${confirmedSeqs.length} 条，请核对`,
    )
  }
  return { confirmedSeqs, failed, unknown, anomalies }
}
