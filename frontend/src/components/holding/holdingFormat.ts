/** 持仓页共用的数字、时间与涨跌格式化 */
import {
  money,
  plain,
  shortTime as formatShortTime,
  signedPercent,
  toneClass as baseToneClass,
} from '@/utils/format'

export { signedPercent }

/** 最多四位小数 */
export function fmt(value?: number | null): string {
  return plain(value, 4)
}

/** 两位小数金额 */
export function fmtMoney(value?: number | null): string {
  return money(value)
}

/** 带正负号的金额 */
export function signedMoney(value?: number | null): string {
  if (value === undefined || value === null) {
    return '—'
  }
  return `${value > 0 ? '+' : ''}${money(value)}`
}

/** 根据盈亏方向返回涨跌颜色 */
export function toneClass(value?: number | null): string {
  return `app-${baseToneClass(value)}`
}

/** 时间截短到时分 */
export function shortTime(value?: string | null): string {
  return value ? formatShortTime(value) : ''
}

/** 今天的本地日期 yyyy-MM-dd，供日期输入框默认值 */
export function today(): string {
  const now = new Date()
  const pad = (input: number) => String(input).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
}
