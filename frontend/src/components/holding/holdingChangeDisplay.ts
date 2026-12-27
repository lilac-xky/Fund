/** 持仓变动的统一展示规则，历史弹窗与最近变动共用 */

/** 是否可执行更正或删除 */
export function canEditChange(row: API.HoldingChangeVO): boolean {
  return row.recordType === 'TRADE' && row.effective === true && !row.needsReview
}

/** 是否已被撤销的原交易 */
export function isRevokedOriginal(row: API.HoldingChangeVO): boolean {
  return row.recordType === 'TRADE' && row.effective === false
}

/** 取历史行的来源交易号，生成类型补齐前用局部扩展读取，保持字符串 */
export function tradeNoOf(row: API.HoldingChangeVO): string {
  const detail = row as API.HoldingChangeVO & { tradeNo?: string }
  return typeof detail.tradeNo === 'string' ? detail.tradeNo : ''
}

/** 用途标签 */
export function recordTypeLabel(row: API.HoldingChangeVO): string {
  if (isRevokedOriginal(row)) {
    return '已撤销原交易'
  }
  if (row.recordType === 'CORRECTION') {
    return '审计更正'
  }
  if (row.recordType === 'REVOCATION') {
    return '撤销说明'
  }
  if (row.recordType === 'UNKNOWN' || row.needsReview) {
    return '待复核'
  }
  return row.recordType === 'TRADE' && row.effective === true
    ? row.changeType === 'BUY'
      ? '买入'
      : '卖出'
    : '待确认'
}

/** 用途样式：只有有效交易使用买卖色 */
export function recordTypeClass(row: API.HoldingChangeVO): string {
  if (!canEditChange(row)) {
    return 'app-change__type--audit'
  }
  return row.changeType === 'BUY' ? 'app-change__type--buy' : 'app-change__type--sell'
}

/** 日期标签 */
export function recordDateLabel(row: API.HoldingChangeVO): string {
  if (isRevokedOriginal(row)) {
    return '原交易日期'
  }
  if (canEditChange(row)) {
    return row.changeType === 'BUY' ? '买入日期' : '卖出日期'
  }
  return '业务日期'
}
