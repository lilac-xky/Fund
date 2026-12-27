// @ts-ignore
/* eslint-disable */
import request from '@/request'

/** 旧无参数清理入口，安全闸门未通过时由业务异常统一返回拒绝原因 POST /api/maintenance/duplicate/clean */
export async function clean(options?: { [key: string]: any }) {
  return request<API.ResultString>('/api/maintenance/duplicate/clean', {
    method: 'POST',
    ...(options || {}),
  })
}

/** 按预览标识与明确勾选执行重复清理 POST /api/maintenance/duplicate/clean-confirm */
export async function confirm(
  body: API.DuplicateCleanConfirmRequest,
  options?: { [key: string]: any },
) {
  return request<API.ResultDuplicateCleanResultVO>('/api/maintenance/duplicate/clean-confirm', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
    },
    data: body,
    ...(options || {}),
  })
}

/** 预览重复批次，不写库 GET /api/maintenance/duplicate/preview */
export async function preview(options?: { [key: string]: any }) {
  return request<API.ResultListDuplicateCleanVO>('/api/maintenance/duplicate/preview', {
    method: 'GET',
    ...(options || {}),
  })
}

/** 生成确认式清理预览与短期标识，不写业务表 GET /api/maintenance/duplicate/review */
export async function review(options?: { [key: string]: any }) {
  return request<API.ResultDuplicateCleanReviewVO>('/api/maintenance/duplicate/review', {
    method: 'GET',
    ...(options || {}),
  })
}
