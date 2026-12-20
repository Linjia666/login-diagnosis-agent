// 问答诊断接口封装：诊断 POST /api/diagnose（字段按后端 DiagnoseRequest：sessionId + question）
// 用户名与问题描述由页面拼进 question，不改后端契约；手册问答走 GET /api/handbook/qa（返回回答 + 引用片段）
import { ApiError, describeError, requestJson } from './http'
import type { DiagnosisResult, HandbookQaResponse } from '../types'

// 诊断要调模型与工具，耗时可能 30s+，与后端 SSE 同档放宽到 120s，超时给出可重试提示
export const DIAGNOSE_TIMEOUT_MS = 120000
// 手册问答：两路检索（含一次向量请求）+ 一次模型生成
export const HANDBOOK_TIMEOUT_MS = 90000

export function diagnoseQuestion(sessionId: string, question: string): Promise<DiagnosisResult> {
  return requestJson<DiagnosisResult>(
    '/agent-api/api/diagnose',
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ sessionId, question }),
    },
    DIAGNOSE_TIMEOUT_MS,
  )
}

export function askHandbookQa(question: string): Promise<HandbookQaResponse> {
  return requestJson<HandbookQaResponse>(
    `/agent-api/api/handbook/qa?question=${encodeURIComponent(question)}`,
    { method: 'GET' },
    HANDBOOK_TIMEOUT_MS,
  )
}

// 超时与普通错误分开提示，方便页面给出“可重试”的引导
export function qaErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.kind === 'timeout') return `请求超时：${e.message}（可点击重试）`
    if (e.kind === 'network') return `服务不可用：${e.message}`
    return e.message
  }
  return describeError(e)
}

export function isTimeoutError(e: unknown): boolean {
  return e instanceof ApiError && e.kind === 'timeout'
}
