// 模型配置接口封装：一律走 /agent-api 代理前缀；接口响应不含明文/密文 key，只有 api_key_mask
import { ApiError, describeError, requestJson } from './http'
import type {
  ModelActivateResult,
  ModelConfig,
  ModelConfigPayload,
  ModelSwitchHistory,
  ModelTestResult,
} from '../types'

// 测试连接与切换（先测连接再切换）最坏要等一次 20s 超时的模型请求，单独放宽超时
export const MODEL_OP_TIMEOUT_MS = 40000

const BASE = '/agent-api/api/model-configs'

function jsonInit(method: string, body?: unknown): RequestInit {
  return {
    method,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body ?? {}),
  }
}

export function listModelConfigs(): Promise<ModelConfig[]> {
  return requestJson<ModelConfig[]>(BASE)
}

export function createModelConfig(payload: ModelConfigPayload): Promise<ModelConfig> {
  return requestJson<ModelConfig>(BASE, jsonInit('POST', payload))
}

export function updateModelConfig(id: number, payload: ModelConfigPayload): Promise<ModelConfig> {
  return requestJson<ModelConfig>(`${BASE}/${id}`, jsonInit('PUT', payload))
}

export function deleteModelConfig(id: number): Promise<{ success: boolean; id: number }> {
  return requestJson<{ success: boolean; id: number }>(`${BASE}/${id}`, { method: 'DELETE' })
}

export function cloneModelConfig(id: number, name?: string): Promise<ModelConfig> {
  return requestJson<ModelConfig>(`${BASE}/${id}/clone`, jsonInit('POST', { name }))
}

export function testModelConfig(id: number): Promise<ModelTestResult> {
  return requestJson<ModelTestResult>(`${BASE}/${id}/test`, { method: 'POST' }, MODEL_OP_TIMEOUT_MS)
}

export function activateModelConfig(id: number, reason?: string): Promise<ModelActivateResult> {
  return requestJson<ModelActivateResult>(
    `${BASE}/${id}/activate`,
    jsonInit('POST', { reason }),
    MODEL_OP_TIMEOUT_MS,
  )
}

export function getModelSwitchHistory(): Promise<ModelSwitchHistory[]> {
  return requestJson<ModelSwitchHistory[]>(`${BASE}/switch-history`)
}

export function rollbackModelConfig(reason?: string): Promise<ModelActivateResult> {
  return requestJson<ModelActivateResult>(
    `${BASE}/rollback`,
    jsonInit('POST', { reason }),
    MODEL_OP_TIMEOUT_MS,
  )
}

// 后端业务失败统一回 {success:false,message}：优先取 message 给用户看，取不到再退回通用错误文案
export function modelApiErrorText(e: unknown): string {
  if (e instanceof ApiError) {
    if (e.body) {
      try {
        const parsed = JSON.parse(e.body) as { message?: unknown }
        if (parsed && typeof parsed.message === 'string' && parsed.message.trim() !== '') {
          return parsed.message
        }
      } catch {
        // 非 JSON 正文：退回通用错误
      }
    }
    return e.message
  }
  return describeError(e)
}
