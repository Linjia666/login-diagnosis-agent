<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  changeConsoleUserRole,
  consoleErrorText,
  createConsoleUser,
  disableConsoleUser,
  enableConsoleUser,
  listConsoleUsers,
  resetConsoleUserPassword,
} from '../api/console'
import { consoleState, ROLE_LABELS } from '../auth/consoleSession'
import type { ConsoleRole, ConsoleUser } from '../types'
import { formatBackendTime } from '../utils/format'

// 用户管理页（仅 ADMIN）：列表 / 新建 / 改角色 / 禁用与启用 / 重置密码
// 前端按钮隐藏与禁用仅作体验优化，最终以服务端 403/409 为准（如不能禁用自己、不能降级最后一个 ADMIN）
const ROLE_OPTIONS: ConsoleRole[] = ['OBSERVER', 'OPERATOR', 'ADMIN']

const users = ref<ConsoleUser[]>([])
const loading = ref(true)
const error = ref<string | null>(null)
const busy = ref(false)

const selfId = computed(() => consoleState.user?.id ?? null)

// 新建用户弹窗
const createDialog = ref(false)
const createForm = reactive<{ username: string; password: string; role: ConsoleRole }>({
  username: '',
  password: '',
  role: 'OBSERVER',
})

// 改角色弹窗
const roleDialog = ref(false)
const roleTarget = ref<ConsoleUser | null>(null)
const roleValue = ref<ConsoleRole>('OBSERVER')

// 重置密码弹窗
const resetDialog = ref(false)
const resetTarget = ref<ConsoleUser | null>(null)
const resetPassword = ref('')

const enabledCount = computed(() => users.value.filter((u) => u.enabled).length)
const adminCount = computed(() => users.value.filter((u) => u.role === 'ADMIN').length)

async function loadUsers(showLoading = false): Promise<void> {
  if (showLoading) loading.value = true
  try {
    users.value = await listConsoleUsers()
    error.value = null
  } catch (e) {
    error.value = consoleErrorText(e)
  } finally {
    loading.value = false
  }
}

function openCreate(): void {
  createForm.username = ''
  createForm.password = ''
  createForm.role = 'OBSERVER'
  createDialog.value = true
}

async function submitCreate(): Promise<void> {
  const username = createForm.username.trim()
  if (!username) {
    ElMessage.error('请填写用户名')
    return
  }
  if (!createForm.password) {
    ElMessage.error('请填写初始密码')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认新建控制台用户「${username}」，初始角色「${ROLE_LABELS[createForm.role]}」？创建后可用该用户名与初始密码登录控制台。`,
      '新建用户确认',
      { type: 'warning', confirmButtonText: '确认创建', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busy.value = true
  try {
    const created = await createConsoleUser({ username, password: createForm.password, role: createForm.role })
    createDialog.value = false
    createForm.password = ''
    ElMessage.success(`已创建用户「${created.username}」（${ROLE_LABELS[created.role]}）`)
    await loadUsers()
  } catch (e) {
    ElMessage.error(`创建失败：${consoleErrorText(e)}`)
  } finally {
    busy.value = false
  }
}

function openRole(row: ConsoleUser): void {
  roleTarget.value = row
  roleValue.value = row.role
  roleDialog.value = true
}

async function submitRole(): Promise<void> {
  const target = roleTarget.value
  if (!target) return
  if (roleValue.value === target.role) {
    roleDialog.value = false
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认将用户「${target.username}」的角色从「${ROLE_LABELS[target.role]}」改为「${ROLE_LABELS[roleValue.value]}」？修改后其权限在下一次请求立即生效。`,
      '改角色确认',
      { type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busy.value = true
  try {
    const updated = await changeConsoleUserRole(target.id, roleValue.value)
    roleDialog.value = false
    ElMessage.success(`已将「${updated.username}」的角色改为「${ROLE_LABELS[updated.role]}」`)
    await loadUsers()
  } catch (e) {
    ElMessage.error(`改角色失败：${consoleErrorText(e)}`)
  } finally {
    busy.value = false
  }
}

async function onToggleEnabled(row: ConsoleUser, nextEnabled: boolean): Promise<void> {
  const actionText = nextEnabled ? '启用' : '禁用'
  try {
    await ElMessageBox.confirm(
      nextEnabled
        ? `确认启用用户「${row.username}」？启用后其可重新登录控制台。`
        : `确认禁用用户「${row.username}」？禁用后其现有会话立即失效（下次请求返回 401），且无法再登录。`,
      `${actionText}确认`,
      { type: 'warning', confirmButtonText: `确认${actionText}`, cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busy.value = true
  try {
    const updated = nextEnabled ? await enableConsoleUser(row.id) : await disableConsoleUser(row.id)
    ElMessage.success(`已${actionText}用户「${updated.username}」`)
    await loadUsers()
  } catch (e) {
    ElMessage.error(`${actionText}失败：${consoleErrorText(e)}`)
  } finally {
    busy.value = false
  }
}

function openReset(row: ConsoleUser): void {
  resetTarget.value = row
  resetPassword.value = ''
  resetDialog.value = true
}

async function submitReset(): Promise<void> {
  const target = resetTarget.value
  if (!target) return
  if (!resetPassword.value) {
    ElMessage.error('请填写新密码')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认重置用户「${target.username}」的密码？重置后该用户现有会话全部失效，需用新密码重新登录。`,
      '重置密码确认',
      { type: 'warning', confirmButtonText: '确认重置', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  busy.value = true
  try {
    await resetConsoleUserPassword(target.id, resetPassword.value)
    resetDialog.value = false
    resetPassword.value = ''
    ElMessage.success(`已重置「${target.username}」的密码`)
    await loadUsers()
  } catch (e) {
    ElMessage.error(`重置密码失败：${consoleErrorText(e)}`)
  } finally {
    busy.value = false
  }
}

function roleTagType(role: ConsoleRole): 'danger' | 'warning' | 'info' {
  if (role === 'ADMIN') return 'danger'
  if (role === 'OPERATOR') return 'warning'
  return 'info'
}

onMounted(() => {
  void loadUsers(true)
})
</script>

<template>
  <div class="users-page">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="section-card"
      title="用户管理仅 ADMIN 可用：本页按钮的隐藏/禁用只是前端体验，服务端 403/409 才是最终依据（不能禁用/降级自己，不能降级或禁用最后一个启用中的 ADMIN）。"
    />

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-head">
          <strong>控制台用户（{{ users.length }} 人，启用 {{ enabledCount }} 人，管理员 {{ adminCount }} 人）</strong>
          <div class="toolbar">
            <el-button size="small" :loading="loading" @click="loadUsers(true)">刷新</el-button>
            <el-button type="primary" size="small" :disabled="busy" @click="openCreate">新建用户</el-button>
          </div>
        </div>
      </template>

      <el-alert v-if="error" type="error" :closable="false" show-icon class="inline-alert" :title="error" />
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        class="inline-alert"
        title="当前登录用户（你自己）所在行标注“当前”，禁用或降级自己会被后端拒绝；若系统仅剩最后一个启用中的 ADMIN，也会被拒绝。"
      />

      <div v-if="loading && users.length === 0" v-loading="true" element-loading-text="加载用户列表中…" class="loading-box"></div>
      <template v-else>
        <el-empty v-if="users.length === 0 && !error" description="暂无控制台用户" :image-size="70" />
        <el-table v-else :data="users" row-key="id" style="width: 100%">
          <el-table-column label="ID" width="80">
            <template #default="{ row }"><span class="mono">#{{ row.id }}</span></template>
          </el-table-column>
          <el-table-column label="用户名" min-width="160">
            <template #default="{ row }">
              <span class="mono">{{ row.username }}</span>
              <el-tag v-if="row.id === selfId" size="small" type="primary" class="self-tag">当前</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="角色" width="220">
            <template #default="{ row }">
              <el-tag size="small" :type="roleTagType(row.role)">
                {{ ROLE_LABELS[row.role as ConsoleRole] || row.role }}（{{ row.role }}）
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '已禁用' }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="180">
            <template #default="{ row }">
              <span class="mono small">{{ formatBackendTime(row.created_at) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="240" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="busy || row.id === selfId"
                  :title="row.id === selfId ? '不能修改自己的角色' : ''"
                  @click="openRole(row)"
                >
                  改角色
                </el-button>
                <el-button
                  v-if="row.enabled"
                  link
                  type="danger"
                  size="small"
                  :disabled="busy || row.id === selfId"
                  :title="row.id === selfId ? '不能禁用自己' : ''"
                  @click="onToggleEnabled(row, false)"
                >
                  禁用
                </el-button>
                <el-button
                  v-else
                  link
                  type="success"
                  size="small"
                  :disabled="busy"
                  @click="onToggleEnabled(row, true)"
                >
                  启用
                </el-button>
                <el-button link type="warning" size="small" :disabled="busy" @click="openReset(row)">重置密码</el-button>
              </div>
            </template>
          </el-table-column>
        </el-table>
        <div class="table-foot muted small">
          角色说明：OBSERVER 只读观察员（可查看与执行问答诊断）；OPERATOR 运维操作员（+ 解锁 / 建单 / resume / 重处理 / 登录测试台写操作）；ADMIN 管理员（+ 模型配置写操作 / 用户管理 / 全量审计）。
        </div>
      </template>
    </el-card>

    <!-- 新建用户 -->
    <el-dialog v-model="createDialog" title="新建控制台用户" width="480px" :close-on-click-modal="!busy">
      <el-form label-width="96px" @submit.prevent>
        <el-form-item label="用户名" required>
          <el-input v-model="createForm.username" maxlength="32" placeholder="3–32 位字母/数字/_.-" />
        </el-form-item>
        <el-form-item label="初始密码" required>
          <el-input v-model="createForm.password" type="password" show-password placeholder="8–72 字节" autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="角色" required>
          <el-select v-model="createForm.role" style="width: 100%">
            <el-option v-for="r in ROLE_OPTIONS" :key="r" :label="`${ROLE_LABELS[r]}（${r}）`" :value="r" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="busy" @click="createDialog = false">取消</el-button>
        <el-button type="primary" :loading="busy" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 改角色 -->
    <el-dialog v-model="roleDialog" title="修改用户角色" width="440px" :close-on-click-modal="!busy">
      <div v-if="roleTarget" class="dialog-body">
        <div>用户：<span class="mono">{{ roleTarget.username }}</span>（当前：{{ ROLE_LABELS[roleTarget.role] }}）</div>
        <el-select v-model="roleValue" style="width: 100%">
          <el-option v-for="r in ROLE_OPTIONS" :key="r" :label="`${ROLE_LABELS[r]}（${r}）`" :value="r" />
        </el-select>
        <div class="muted small">
          提交后再次确认；不能修改自己的角色（含降级自己），也不能降级最后一个启用中的 ADMIN（后端会拒绝并返回明确文案）。
        </div>
      </div>
      <template #footer>
        <el-button :disabled="busy" @click="roleDialog = false">取消</el-button>
        <el-button type="primary" :loading="busy" @click="submitRole">提交</el-button>
      </template>
    </el-dialog>

    <!-- 重置密码 -->
    <el-dialog v-model="resetDialog" title="重置密码" width="440px" :close-on-click-modal="!busy">
      <div v-if="resetTarget" class="dialog-body">
        <div>用户：<span class="mono">{{ resetTarget.username }}</span></div>
        <el-input v-model="resetPassword" type="password" show-password placeholder="新密码（8–72 字节）" autocomplete="new-password" />
        <div class="muted small">提交后再次确认；重置后该用户所有现有会话立即失效，需用新密码重新登录。</div>
      </div>
      <template #footer>
        <el-button :disabled="busy" @click="resetDialog = false">取消</el-button>
        <el-button type="danger" :loading="busy" @click="submitReset">重置</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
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

.self-tag {
  margin-left: 8px;
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 2px 4px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.table-foot {
  margin-top: 8px;
  line-height: 1.6;
}

.dialog-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.small {
  font-size: 12px;
}
</style>
