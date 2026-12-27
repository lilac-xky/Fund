/** 截图与账单导入共用的异常文案和文件大小格式化 */

/** 从异常里取可读文案 */
export function messageOf(error: unknown): string {
  return error instanceof Error && error.message ? error.message : '未知错误'
}

/** 文件大小展示 */
export function sizeText(size?: number | string): string {
  if (size === undefined || size === null || size === '') {
    return '—'
  }
  const bytes = typeof size === 'string' ? Number(size) : size
  if (!Number.isFinite(bytes)) {
    return '—'
  }
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`
  }
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}
