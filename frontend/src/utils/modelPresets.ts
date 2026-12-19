// 供应商预设：选中后带出 base_url 与常用模型名（表单里可继续手动改）
// 只做表单填充提示，不决定后端行为；provider 字段仅作标识与展示
export interface ModelPreset {
  provider: string
  label: string
  base_url: string
  models: string[]
  // 是否需要 API Key（Ollama 本地服务可留空，但后端 api_key 必填，这里仅提示）
  keyHint: string
}

export const MODEL_PRESETS: ModelPreset[] = [
  {
    provider: 'zhipu',
    label: '智谱',
    base_url: 'https://open.bigmodel.cn/api/paas/v4',
    models: ['glm-4-flash', 'glm-4-flash-250414', 'glm-4-plus'],
    keyHint: '智谱开放平台的 API Key',
  },
  {
    provider: 'deepseek',
    label: 'DeepSeek',
    base_url: 'https://api.deepseek.com/v1',
    models: ['deepseek-chat', 'deepseek-reasoner'],
    keyHint: 'DeepSeek 开放平台的 API Key',
  },
  {
    provider: 'qwen',
    label: '通义千问',
    base_url: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    models: ['qwen-plus', 'qwen-turbo', 'qwen-max'],
    keyHint: '阿里云百炼（DashScope）API Key',
  },
  {
    provider: 'openai',
    label: 'OpenAI',
    base_url: 'https://api.openai.com/v1',
    models: ['gpt-4o-mini', 'gpt-4o'],
    keyHint: 'OpenAI API Key',
  },
  {
    provider: 'ollama',
    label: 'Ollama',
    base_url: 'http://localhost:11434/v1',
    models: ['qwen2.5:7b', 'llama3.1:8b'],
    keyHint: '本地 Ollama 可填任意非空占位字符串（后端要求 key 非空）',
  },
]

export function findPreset(provider: string | null | undefined): ModelPreset | undefined {
  return MODEL_PRESETS.find((p) => p.provider === provider)
}

export function providerLabel(provider: string | null | undefined): string {
  const preset = findPreset(provider)
  return preset ? `${preset.label}（${preset.provider}）` : provider || '—'
}
