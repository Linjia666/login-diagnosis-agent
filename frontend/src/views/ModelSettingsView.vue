<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  activateModelConfig,
  cloneModelConfig,
  createModelConfig,
  deleteModelConfig,
  getModelSwitchHistory,
  listModelConfigs,
  modelApiErrorText,
  rollbackModelConfig,
  testModelConfig,
  updateModelConfig,
} from '../api/model'
import type {
  ModelConfig,
  ModelConfigPayload,
  ModelSwitchHistory,
  ModelTestResult,
} from '../types'
import { hasRole } from '../auth/consoleSession'
import { formatBackendTime } from '../utils/format'
import { MODEL_PRESETS, findPreset, providerLabel } from '../utils/modelPresets'

// 模型设置页：新增/编辑/克隆/删除配置、测试连接、设为当前（二次确认）、切换历史与回滚
// 权限口径（四期 4a 起）：读取（列表/切换历史）OBSERVER+；写操作（新增/编辑/克隆/删除/测试连接/设为当前/回滚）仅 ADMIN；
// 操作人/created_by 由后端记录为当前登录用户名（历史 local-admin 数据保留不改）；前端禁用仅体验，服务端 403 为准
// 切换范围：只切对话模型（含记忆提炼），Embedding 不随切换
const canAdmin = computed(() => hasRole('ADMIN'))

const configs = ref<ModelConfig[]>([])
const history = ref<ModelSwitchHistory[]>([])
const listLoading = ref(true)
const loadError = ref<string | null>(null)
const actionError = ref<string | null>(null)
const switchNotice = ref<string | null>(null)
const testResults = ref<Record<number, ModelTestResult>>({})
// 当前正在执行的操作标识（test-1 / activate-1 / clone-1 / delete-1 / rollback），同一时刻只允许一个操作
const busyKey = ref<string | null>(null)
const anyBusy = computed(() => busyKey.value !== null)

const activeConfig = computed(() => configs.value.find((c) => c.active) ?? null)
const latestHistory = computed(() => history.value[0] ?? null)
const canRollback = computed(
  () => !!latestHistory.value && latestHistory.value.from_config_id !== null && !anyBusy.value,
)

interface FormState {
  id: number | null
  version: number | null
  mask: string
  name: string
  provider: string
  base_url: string
  model_name: string
  api_key: string
}

const formDialog = ref(false)
const saving = ref(false)
const form = reactive<FormState>({
  id: null,
  version: null,
  mask: '',
  name: '',
  provider: '',
  base_url: '',
  model_name: '',
  api_key: '',
})
const editing = computed(() => form.id !== null)

// 供应商下拉：预设 + 自定义（编辑遗留的自定义 provider 也保留在选项里）
const providerOptions = computed(() => {
  const list = MODEL_PRESETS.map((p) => ({ value: p.provider, label: `${p.label}（${p.provider}）` }))
  if (form.provider && !MODEL_PRESETS.some((p) => p.provider === form.provider)) {
    list.push({ value: form.provider, label: form.provider })
  }
  return list
})

// 模型名下拉：所选预设的常用模型 + 当前已有值（允许直接输入自定义模型名）
const modelOptions = computed(() => {
  const preset = findPreset(form.provider)
  const base = preset ? preset.models : []
  return form.model_name && !base.includes(form.model_name) ? [...base, form.model_name] : base
})

const keyHint = computed(
  () => findPreset(form.provider)?.keyHint ?? '按所选供应商填写 API Key（兼容 OpenAI 协议）',
)

function historyFromName(item: ModelSwitchHistory): string {
  if (item.from_config_name) return item.from_config_name
  return item.from_config_id !== null ? `配置#${item.from_config_id}` : '无（首次切换）'
}

function historyToName(item: ModelSwitchHistory): string {
  return item.to_config_name || `配置#${item.to_config_id}`
}

function configRowClass({ row }: { row: ModelConfig }): string {
  return row.active ? 'row-active' : ''
}

async function loadAll(showLoading = false): Promise<void> {
  if (showLoading) listLoading.value = true
  try {
    const [list, hist] = await Promise.all([listModelConfigs(), getModelSwitchHistory()])
    configs.value = list
    history.value = hist
    loadError.value = null
  } catch (e) {
    loadError.value =
      configs.value.length > 0
        ? `刷新模型配置失败（保留上次数据）：${modelApiErrorText(e)}`
        : `加载模型配置失败：${modelApiErrorText(e)}`
  } finally {
    listLoading.value = false
  }
}

function openCreate(): void {
  if (!canAdmin.value) {
    ElMessage.warning('模型配置写操作仅管理员（ADMIN）可用')
    return
  }
  const preset = MODEL_PRESETS[0]
  form.id = null
  form.version = null
  form.mask = ''
  form.name = ''
  form.provider = preset.provider
  form.base_url = preset.base_url
  form.model_name = preset.models[0] ?? ''
  form.api_key = ''
  formDialog.value = true
}

function openEdit(row: ModelConfig): void {
  form.id = row.id
  form.version = row.version
  form.mask = row.api_key_mask
  form.name = row.name
  form.provider = row.provider
  form.base_url = row.base_url
  form.model_name = row.model_name
  form.api_key = ''
  formDialog.value = true
}

// 选预设：带出 Base URL 与常用模型名（仍可手动修改）；自定义供应商不清空用户已填内容
function onPresetChange(provider: string): void {
  const preset = findPreset(provider)
  if (!preset) return
  form.base_url = preset.base_url
  form.model_name = preset.models[0] ?? ''
}

async function submitForm(): Promise<void> {
  const isCreate = form.id === null
  const name = form.name.trim()
  const provider = form.provider.trim()
  const baseUrl = form.base_url.trim()
  const modelName = form.model_name.trim()
  const apiKey = form.api_key.trim()
  if (!name) {
    ElMessage.error('请填写配置名称')
    return
  }
  if (!provider) {
    ElMessage.error('请选择或填写供应商')
    return
  }
  if (!/^https?:\/\//i.test(baseUrl)) {
    ElMessage.error('Base URL 需以 http:// 或 https:// 开头')
    return
  }
  if (!modelName) {
    ElMessage.error('请选择或填写模型名')
    return
  }
  if (isCreate && !apiKey) {
    ElMessage.error('新增配置时 API Key 不能为空')
    return
  }
  const payload: ModelConfigPayload = {
    name,
    provider,
    base_url: baseUrl,
    model_name: modelName,
  }
  if (apiKey) payload.api_key = apiKey
  saving.value = true
  actionError.value = null
  try {
    const saved = isCreate
      ? await createModelConfig(payload)
      : await updateModelConfig(form.id as number, payload)
    formDialog.value = false
    form.api_key = ''
    ElMessage.success(isCreate ? `已新增配置「${saved.name}」` : `已保存配置「${saved.name}」（v${saved.version}）`)
    await loadAll()
  } catch (e) {
    ElMessage.error(`保存失败：${modelApiErrorText(e)}`)
  } finally {
    saving.value = false
  }
}

async function onTest(row: ModelConfig): Promise<void> {
  busyKey.value = `test-${row.id}`
  actionError.value = null
  try {
    const res = await testModelConfig(row.id)
    testResults.value = { ...testResults.value, [row.id]: res }
    if (res.success) {
      ElMessage.success(`「${row.name}」测试连接成功（${res.latency_ms}ms）`)
    } else {
      ElMessage.error(`「${row.name}」测试连接失败：${res.message}`)
    }
  } catch (e) {
    const msg = `测试连接请求失败：${modelApiErrorText(e)}`
    actionError.value = msg
    ElMessage.error(msg)
  } finally {
    if (busyKey.value === `test-${row.id}`) busyKey.value = null
  }
}

// 二次确认弹窗（可填原因，取消/关闭返回 undefined；原因允许留空）
async function askWithOptionalReason(
  title: string,
  message: string,
  confirmText: string,
  placeholder: string,
  defaultValue = '',
): Promise<string | undefined> {
  try {
    const result = await ElMessageBox.prompt(message, title, {
      confirmButtonText: confirmText,
      cancelButtonText: '取消',
      inputPlaceholder: placeholder,
      inputValue: defaultValue,
      inputValidator: () => true,
    })
    const value =
      typeof result === 'object' && result !== null && 'value' in result
        ? String((result as { value?: string }).value ?? '')
        : ''
    return value.trim()
  } catch {
    // 用户取消/关闭弹窗：不做任何操作
    return undefined
  }
}

async function onActivate(row: ModelConfig): Promise<void> {
  const reason = await askWithOptionalReason(
    '设为当前确认',
    `确认将「${row.name}」设为当前对话模型？\n系统会先测试连接，通过后立即热切换（无需重启）并写入切换历史；测试不通过不会切换。`,
    '先测试连接并切换',
    '切换原因（选填，写入切换历史）',
  )
  if (reason === undefined) return
  busyKey.value = `activate-${row.id}`
  actionError.value = null
  switchNotice.value = null
  try {
    const res = await activateModelConfig(row.id, reason || undefined)
    switchNotice.value = `已切换到「${res.config.name}」（v${res.config.version}），测试连接 ${res.latency_ms}ms，切换历史 #${res.history_id}；下一次模型调用即生效，无需重启。`
    ElMessage.success(`已切换到「${res.config.name}」`)
    await loadAll()
  } catch (e) {
    const msg = `设为当前失败：${modelApiErrorText(e)}`
    actionError.value = msg
    ElMessage.error(msg)
  } finally {
    if (busyKey.value === `activate-${row.id}`) busyKey.value = null
  }
}

async function onRollback(): Promise<void> {
  const latest = latestHistory.value
  if (!latest || latest.from_config_id === null) return
  const targetName = historyFromName(latest)
  const reason = await askWithOptionalReason(
    '回滚确认',
    `确认回滚到上一配置「${targetName}」？\n回滚本质是再次切换：会先测试连接，通过后设为当前并写入新的切换历史。`,
    '确认回滚',
    '回滚原因（选填）',
  )
  if (reason === undefined) return
  busyKey.value = 'rollback'
  actionError.value = null
  switchNotice.value = null
  try {
    const res = await rollbackModelConfig(reason || undefined)
    switchNotice.value = `已回滚到「${res.config.name}」（v${res.config.version}），测试连接 ${res.latency_ms}ms，切换历史 #${res.history_id}；下一次模型调用即生效。`
    ElMessage.success(`已回滚到「${res.config.name}」`)
    await loadAll()
  } catch (e) {
    const msg = `回滚失败：${modelApiErrorText(e)}`
    actionError.value = msg
    ElMessage.error(msg)
  } finally {
    if (busyKey.value === 'rollback') busyKey.value = null
  }
}

async function onClone(row: ModelConfig): Promise<void> {
  const name = await askWithOptionalReason(
    '克隆配置',
    `克隆「${row.name}」：后端原样复制加密后的 key（前端不接触明文），新配置默认未启用、version=1。可修改新配置名称：`,
    '克隆',
    '新配置名称（留空默认原名称-副本）',
    `${row.name}-副本`,
  )
  if (name === undefined) return
  busyKey.value = `clone-${row.id}`
  actionError.value = null
  try {
    const cloned = await cloneModelConfig(row.id, name || undefined)
    ElMessage.success(`已克隆为「${cloned.name}」（#${cloned.id}，未启用）`)
    await loadAll()
  } catch (e) {
    const msg = `克隆失败：${modelApiErrorText(e)}`
    actionError.value = msg
    ElMessage.error(msg)
  } finally {
    if (busyKey.value === `clone-${row.id}`) busyKey.value = null
  }
}

async function onDelete(row: ModelConfig): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确认删除配置「${row.name}」？删除后不可恢复（切换历史保留）；当前生效配置不可删除。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busyKey.value = `delete-${row.id}`
  actionError.value = null
  try {
    await deleteModelConfig(row.id)
    const next = { ...testResults.value }
    delete next[row.id]
    testResults.value = next
    ElMessage.success(`已删除配置「${row.name}」`)
    await loadAll()
  } catch (e) {
    const msg = `删除失败：${modelApiErrorText(e)}`
    actionError.value = msg
    ElMessage.error(msg)
  } finally {
    if (busyKey.value === `delete-${row.id}`) busyKey.value = null
  }
}

onMounted(() => {
  void loadAll(true)
})
</script>

<template>
  <div class="settings-page">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="page-alert"
      title="控制台已启用登录与 RBAC：模型配置写操作（新增/编辑/克隆/删除/测试连接/设为当前/回滚）仅 ADMIN 可用，只读/运维角色按钮已禁用；操作人记录为当前登录用户名（历史 local-admin 数据保留不改）。前端禁用仅体验，服务端 403 为准。"
    />
    <el-alert
      type="warning"
      :closable="false"
      show-icon
      class="page-alert"
      title="只切换对话模型（问答/规划/判定/验证/记忆提炼）：Embedding 模型 embedding-3 不随切换（向量索引原因，切向量模型会导致索引失配）；在途任务仍用建单时绑定的模型配置。"
    />

    <el-card shadow="never" class="section-card active-card">
      <template #header>
        <div class="card-head">
          <strong>当前生效对话模型</strong>
          <el-button size="small" :loading="listLoading" @click="loadAll(true)">刷新</el-button>
        </div>
      </template>
      <div v-if="activeConfig" class="active-info">
        <div class="active-line">
          <el-tag type="success">active</el-tag>
          <span class="active-name">{{ activeConfig.name }}</span>
          <el-tag type="info">{{ providerLabel(activeConfig.provider) }}</el-tag>
          <span class="mono">{{ activeConfig.model_name }}</span>
          <span class="muted">
            v{{ activeConfig.version }} · key 掩码 <span class="mono">{{ activeConfig.api_key_mask }}</span> ·
            更新于 {{ formatBackendTime(activeConfig.updated_at) }} · 操作人 {{ activeConfig.created_by }}
          </span>
        </div>
        <div class="active-note muted">
          热切换即时生效、无需重启；新任务按建单时绑定的配置执行，在途/等待人工任务继续用建单时绑定的配置。
        </div>
      </div>
      <div v-else class="muted">暂无生效配置（请检查后端启动日志：主密钥与种子配置加载）</div>
    </el-card>

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>模型配置列表（{{ configs.length }} 条）</strong>
          <el-button
            type="primary"
            size="small"
            :disabled="anyBusy || !canAdmin"
            :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
            @click="openCreate"
          >
            新增配置
          </el-button>
        </div>
      </template>

      <el-alert
        v-if="loadError"
        :type="configs.length > 0 ? 'warning' : 'error'"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="loadError"
      />
      <el-alert
        v-if="actionError"
        type="error"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="actionError"
      />
      <el-alert
        v-if="switchNotice"
        type="success"
        :closable="false"
        show-icon
        class="inline-alert"
        :title="switchNotice"
      />

      <div
        v-if="listLoading && configs.length === 0"
        v-loading="true"
        element-loading-text="加载模型配置中…"
        class="loading-box"
      ></div>
      <template v-else>
        <el-empty v-if="configs.length === 0" description="暂无模型配置" :image-size="70" />
        <el-table
          v-else
          :data="configs"
          row-key="id"
          :row-class-name="configRowClass"
          class="config-table"
          style="width: 100%"
        >
          <el-table-column label="名称" min-width="160">
            <template #default="{ row }">
              <div class="cfg-name">{{ row.name }}</div>
              <div class="muted small">#{{ row.id }} · {{ row.created_by }}</div>
            </template>
          </el-table-column>
          <el-table-column label="供应商" width="140">
            <template #default="{ row }">{{ providerLabel(row.provider) }}</template>
          </el-table-column>
          <el-table-column label="模型 / Base URL" min-width="220">
            <template #default="{ row }">
              <div class="mono">{{ row.model_name }}</div>
              <div class="muted small mono url-text">{{ row.base_url }}</div>
            </template>
          </el-table-column>
          <el-table-column label="Key 掩码" width="140">
            <template #default="{ row }">
              <span class="mono">{{ row.api_key_mask }}</span>
            </template>
          </el-table-column>
          <el-table-column label="版本 / 状态" width="120">
            <template #default="{ row }">
              <div class="mono">v{{ row.version }}</div>
              <el-tag v-if="row.active" type="success" size="small">当前生效</el-tag>
              <el-tag v-else type="info" size="small">未启用</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="更新时间" min-width="170">
            <template #default="{ row }">
              <span class="mono small">{{ formatBackendTime(row.updated_at) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="测试结果" min-width="200">
            <template #default="{ row }">
              <template v-if="testResults[row.id]">
                <span v-if="testResults[row.id].success" class="test-ok">
                  ✓ {{ testResults[row.id].latency_ms }}ms {{ testResults[row.id].message }}
                </span>
                <span v-else class="test-fail">
                  ✕ {{ testResults[row.id].latency_ms }}ms {{ testResults[row.id].message }}
                </span>
              </template>
              <span v-else class="muted small">未测试</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="300" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  link
                  type="primary"
                  size="small"
                  :loading="busyKey === `test-${row.id}`"
                  :disabled="!canAdmin || (anyBusy && busyKey !== `test-${row.id}`)"
                  :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
                  @click="onTest(row)"
                >
                  测试连接
                </el-button>
                <el-button
                  link
                  type="success"
                  size="small"
                  :loading="busyKey === `activate-${row.id}`"
                  :disabled="!canAdmin || row.active || anyBusy"
                  :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
                  @click="onActivate(row)"
                >
                  设为当前
                </el-button>
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="!canAdmin || anyBusy"
                  :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
                  @click="openEdit(row)"
                >
                  编辑
                </el-button>
                <el-button
                  link
                  type="warning"
                  size="small"
                  :loading="busyKey === `clone-${row.id}`"
                  :disabled="!canAdmin || anyBusy"
                  :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
                  @click="onClone(row)"
                >
                  克隆
                </el-button>
                <el-button
                  link
                  type="danger"
                  size="small"
                  :loading="busyKey === `delete-${row.id}`"
                  :disabled="!canAdmin || row.active || anyBusy"
                  :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
                  @click="onDelete(row)"
                >
                  删除
                </el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </template>
    </el-card>

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>切换历史（{{ history.length }} 条）</strong>
          <el-button
            size="small"
            type="warning"
            plain
            :disabled="!canRollback || !canAdmin"
            :title="canAdmin ? '' : '模型配置写操作仅管理员（ADMIN）可用'"
            :loading="busyKey === 'rollback'"
            @click="onRollback"
          >
            回滚到上一配置
          </el-button>
        </div>
      </template>
      <div class="muted table-foot">
        每次“设为当前”或“回滚”写一条历史；回滚取最近一条历史的 from_config_id，再走一次测试连接 + 切换 + 写历史。操作人记录为当前登录用户名（历史 local-admin 数据保留不改）。
      </div>
      <el-table v-if="history.length > 0" :data="history" row-key="id" style="width: 100%">
        <el-table-column label="ID" width="70">
          <template #default="{ row }"><span class="mono">#{{ row.id }}</span></template>
        </el-table-column>
        <el-table-column label="切换前" min-width="170">
          <template #default="{ row }">{{ historyFromName(row) }}</template>
        </el-table-column>
        <el-table-column label="切换后" min-width="170">
          <template #default="{ row }">{{ historyToName(row) }}</template>
        </el-table-column>
        <el-table-column prop="operator" label="operator" width="120" />
        <el-table-column label="reason" min-width="140">
          <template #default="{ row }">{{ row.reason || '—' }}</template>
        </el-table-column>
        <el-table-column label="created_at" min-width="200">
          <template #default="{ row }">
            <span class="mono small">{{ formatBackendTime(row.created_at) }}</span>
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-else description="暂无切换历史（初始种子配置不写历史）" :image-size="60" />
    </el-card>

    <el-dialog
      v-model="formDialog"
      :title="editing ? `编辑模型配置 #${form.id} · v${form.version}` : '新增模型配置'"
      width="560px"
      :close-on-click-modal="!saving"
      :close-on-press-escape="!saving"
      :show-close="!saving"
    >
      <el-form label-width="118px" @submit.prevent>
        <el-form-item label="供应商预设" required>
          <el-select
            v-model="form.provider"
            filterable
            allow-create
            default-first-option
            style="width: 100%"
            @change="onPresetChange"
          >
            <el-option v-for="opt in providerOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <div class="muted form-hint">选择预设会带出 Base URL 与常用模型名，均可手动修改。</div>
        </el-form-item>
        <el-form-item label="配置名称" required>
          <el-input v-model="form.name" maxlength="100" show-word-limit placeholder="例如：智谱-备用" />
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="form.base_url" placeholder="https://.../v1（OpenAI 兼容接口）" />
        </el-form-item>
        <el-form-item label="模型名" required>
          <el-select
            v-model="form.model_name"
            filterable
            allow-create
            default-first-option
            style="width: 100%"
            placeholder="选择常用模型或直接输入"
          >
            <el-option v-for="m in modelOptions" :key="m" :label="m" :value="m" />
          </el-select>
        </el-form-item>
        <el-form-item :label="editing ? 'API Key（留空保持）' : 'API Key'" :required="!editing">
          <el-input
            v-model="form.api_key"
            type="password"
            show-password
            autocomplete="new-password"
            :placeholder="
              editing
                ? `留空保持原 key（当前掩码 ${form.mask || '****'}）`
                : '请输入 API Key（仅加密入库，不回显）'
            "
          />
          <div class="muted form-hint">
            {{ keyHint }}；提交后接口只回掩码，明文不落日志、不进 git。
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="saving" @click="formDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-alert {
  margin-bottom: 12px;
}

.card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.inline-alert {
  margin-bottom: 10px;
}

.loading-box {
  min-height: 160px;
}

.active-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.active-name {
  font-weight: 600;
  font-size: 15px;
}

.active-note {
  margin-top: 8px;
  font-size: 12px;
}

.cfg-name {
  font-weight: 600;
}

.small {
  font-size: 12px;
}

.url-text {
  word-break: break-all;
}

.config-table :deep(.row-active) {
  background: #f0fdf4;
}

.config-table :deep(.row-active td) {
  background: #f0fdf4 !important;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 2px 4px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.test-ok {
  color: #15803d;
  font-size: 12px;
  line-height: 1.45;
  word-break: break-word;
}

.test-fail {
  color: #b91c1c;
  font-size: 12px;
  line-height: 1.45;
  word-break: break-word;
}

.table-foot {
  font-size: 12px;
  margin-bottom: 8px;
}

.form-hint {
  font-size: 12px;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
