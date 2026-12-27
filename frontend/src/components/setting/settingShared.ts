/**
 * 参数设置页子组件共用的类型、图标与输入值转换
 */

/** 设置分组图标，用内联 SVG 以免引入图标库 */
export const GROUP_ICONS: Record<string, string> = {
  DIVIDEND:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3v18M5 8l7-5 7 5M5 16l7 5 7-5"/></svg>',
  GRID: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M3 6h18M3 12h18M3 18h18M8 3v18M16 3v18"/></svg>',
  BOND: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M3 17c3-3 6 3 9 0s6-3 9 0"/><path d="M3 11h18"/><circle cx="7" cy="6" r="1.4"/><circle cx="17" cy="6" r="1.4"/></svg>',
  INDICATOR:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M3 17l5-6 4 3 4-7 5 4"/></svg>',
  ALERT:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4.5 4 9v6l8 4.5 8-4.5V9z"/><path d="M12 4.5V20"/></svg>',
  MAIL: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="5" width="18" height="14" rx="2.5"/><path d="m4 7.5 8 5.5 8-5.5"/></svg>',
  WATCH:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 12s3.6-6.5 9.5-6.5S21.5 12 21.5 12s-3.6 6.5-9.5 6.5S2.5 12 2.5 12z"/><circle cx="12" cy="12" r="2.6"/></svg>',
}

/** 右栏改动对照的一行 */
export interface SettingChange {
  label: string
  from: string
  to: string
  invalid: boolean
}

/** 右栏校验清单的一项 */
export interface SettingCheck {
  label: string
  pass: boolean
}

/**
 * 把接口数值转成输入框文本
 *
 * @param value 数值
 * @returns 文本，缺值返回空串
 */
export function toText(value?: number | null): string {
  return value === undefined || value === null ? '' : String(value)
}

/** 通用参数表单暴露给父页面的状态与操作 */
export interface GlobalFormExpose {
  readonly saving: boolean
  readonly dirtyCount: number
  readonly errorCount: number
  readonly firstError: string
  readonly topError: string
  readonly changes: SettingChange[]
  readonly effectiveNote: string
  loadOverview: () => Promise<void>
  reloadGroup: (group: string) => Promise<void>
  loadBondWatch: () => Promise<void>
  save: () => Promise<boolean>
  discard: () => void
}

/** 邮件设置表单暴露给父页面的状态与操作 */
export interface MailFormExpose {
  readonly saving: boolean
  readonly dirtyCount: number
  readonly errorCount: number
  readonly firstError: string
  readonly topError: string
  readonly mail: API.MailSettingVO
  readonly checks: SettingCheck[]
  loadSetting: () => Promise<void>
  save: () => Promise<boolean>
  discard: () => void
}

/** 红利设置面板暴露给父页面的汇总状态 */
export interface DividendPanelExpose {
  readonly watchCount: number
  readonly usableCount: number
  readonly checks: SettingCheck[]
}

/** 网格设置面板暴露给父页面的汇总状态 */
export interface GridPanelExpose {
  readonly watchCount: number
  readonly checks: SettingCheck[]
}
