/** 复盘日期区间计算：按 UTC 偏移，避免本地时区把日期挪一天 */
import { today } from '@/services/review'

/** 按偏移量推算 ISO 日期，基准日期不合法时回退到今天 */
export function shiftReviewDate(base: string, offsetDays: number): string {
  const parsed = /^(\d{4})-(\d{2})-(\d{2})$/.exec(base)
  if (!parsed) {
    return today()
  }
  const date = new Date(
    Date.UTC(Number(parsed[1]), Number(parsed[2]) - 1, Number(parsed[3]) + offsetDays),
  )
  return date.toISOString().slice(0, 10)
}
