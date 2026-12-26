/** 持仓页本地展示类型：补齐生成接口的缺省字段与字符串批次主键 */

/** 持仓总览行的展示类型 */
export type HoldingVarietyDisplay = API.HoldingVarietyVO

/** 接口新增分类字段的本地扩展，等待 Apifox 重新生成后删除 */
export type HoldingChangeDisplay = API.HoldingChangeVO & {
  recordType?: 'TRADE' | 'CORRECTION' | 'REVOCATION' | 'UNKNOWN'
  needsReview?: boolean
}

/** 一条持仓批次，主键按后端实际下发的字符串雪花 ID 声明 */
export interface HoldingBatchVO {
  id?: string
  shares?: number
  costPrice?: number
  costAmount?: number
  openDate?: string
  createTime?: string
}

/** 持仓总览的本地扩展，补上含分红的合计字段 */
export type HoldingOverviewDisplay = Omit<API.HoldingOverviewVO, 'items'> & {
  items?: HoldingVarietyDisplay[]
  totalProfitLoss?: number
  totalProfitRate?: number
  totalCostAmount?: number
}

/** 批次更正弹层里的品种，批次主键按字符串声明 */
export type HoldingBatchOf = Omit<HoldingVarietyDisplay, 'batches'> & {
  batches?: HoldingBatchVO[]
}

/** 录入确认后带出的品种标识 */
export interface HoldingPicked {
  varietyKey: string
  varietyName: string
  code: string
}
