<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import ConsolePager from '../ConsolePager.vue'
import { ElMessage } from 'element-plus'
import { adminApi, roles, type AdminUser, type Role, type UserStatus } from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { askReason, formatDateTime, textOf, useAdminList } from '../adminList'

const auth = useAuthStore()

const keyword = ref('')
const role = ref<Role | ''>('')
const status = ref<UserStatus | ''>('')
const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.users({
    keyword: keyword.value.trim() || undefined,
    role: role.value || undefined,
    status: status.value || undefined,
    page,
    pageSize,
  }, signal))

const mutationError = ref('')
const busy = ref(false)
const editor = ref<AdminUser>()
const selectedRoles = ref<Role[]>([])
const roleError = ref('')

const statusLabels: Record<UserStatus, string> = { ACTIVE: '正常', DISABLED: '已禁用' }
const filtered = computed(() => !!keyword.value.trim() || !!role.value || !!status.value)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)))
const disabledOnPage = computed(() => rows.value.filter((row) => row.status === 'DISABLED').length)
/** 管理员不能禁用或降级自己，避免把自己锁在后台外面 */
const isSelf = (row: AdminUser) => row.id === auth.user?.id

onMounted(() => load())

function statusClass(value: UserStatus) {
  return value === 'ACTIVE' ? 'stamp--ok' : 'stamp--off'
}

function indexNo(id: number) {
  return String(id).padStart(3, '0')
}

function clearFilters() {
  keyword.value = ''
  role.value = ''
  status.value = ''
  return load(1)
}

async function toggle(row: AdminUser) {
  if (busy.value || isSelf(row)) return
  const next: UserStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
  busy.value = true
  mutationError.value = ''
  try {
    const reason = await askReason(`${next === 'ACTIVE' ? '启用' : '禁用'} ${row.account}`)
    if (!reason) return
    await adminApi.userStatus(row.id, next, reason)
    ElMessage.success(next === 'ACTIVE' ? '账号已启用' : '账号已禁用')
    await load()
  } catch (failure) {
    mutationError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}

function openRoles(row: AdminUser) {
  if (busy.value) return
  editor.value = row
  selectedRoles.value = [...row.roles]
  roleError.value = ''
  mutationError.value = ''
}

function closeEditor() {
  if (busy.value) return
  editor.value = undefined
}

async function saveRoles() {
  if (!editor.value || busy.value) return
  if (!selectedRoles.value.length) {
    roleError.value = '至少保留一个角色。'
    return
  }
  busy.value = true
  roleError.value = ''
  mutationError.value = ''
  try {
    await adminApi.userRoles(editor.value.id, selectedRoles.value)
    editor.value = undefined
    ElMessage.success('角色已更新')
    await load()
  } catch (failure) {
    roleError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="sg-home sg-console console-page">
    <main class="console-main">
      <header class="console-head">
        <div class="console-head__copy">
          <p class="console-kicker">成员名录 · 管理员</p>
          <h1>用户管理</h1>
          <p class="console-lede">
            会员、教练与管理员的账号台账。禁用账号、调整角色都会写入审计日志；被禁用的账号无法登录会员端与后台。
          </p>
        </div>
        <dl class="console-figures" aria-label="账号概况">
          <div class="console-figure">
            <dt>收录</dt>
            <dd>{{ total }}</dd>
          </div>
          <div class="console-figure">
            <dt>本页</dt>
            <dd>{{ rows.length }}</dd>
          </div>
          <div class="console-figure">
            <dt>本页已禁用</dt>
            <dd>{{ disabledOnPage }}</dd>
          </div>
        </dl>
      </header>

      <section class="console-body" aria-label="账号台账">
        <header class="section-head">
          <div>
            <p class="section-kicker">成员 · 台账</p>
            <h2>账号维护</h2>
          </div>
          <span class="section-count">{{ filtered ? `筛选出 ${total} 个账号` : `共 ${total} 个账号` }}</span>
        </header>

        <div class="console-toolbar">
          <form class="console-filters" @submit.prevent="load(1)">
            <label class="field">
              <span class="field__label">账号或昵称</span>
              <el-input v-model="keyword" class="field__input" clearable maxlength="128"
                placeholder="按账号或昵称筛选" aria-label="账号或昵称" />
            </label>
            <label class="field">
              <span class="field__label">角色</span>
              <el-select v-model="role" class="field__select" clearable placeholder="全部角色" aria-label="角色">
                <el-option v-for="item in roles" :key="item" :label="item" :value="item" />
              </el-select>
            </label>
            <label class="field">
              <span class="field__label">状态</span>
              <el-select v-model="status" class="field__select" clearable placeholder="全部状态" aria-label="状态">
                <el-option label="正常" value="ACTIVE" />
                <el-option label="已禁用" value="DISABLED" />
              </el-select>
            </label>
            <button class="btn btn--ink" type="submit">查询</button>
          </form>
          <p class="console-toolbar__note">禁用后账号立即失效；启用与角色变更同样会记入审计日志。</p>
        </div>

        <p v-if="error || mutationError" class="console-error" role="alert">{{ error || mutationError }}</p>

        <el-dialog v-if="editor" class="sg-sheet" :model-value="true" :title="`编辑角色 · ${editor.account}`"
          width="min(460px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy"
          @close="closeEditor">
          <div class="role-sheet">
            <p class="sheet-kicker">角色</p>
            <p class="sheet-note">
              管理员可管理全部后台功能；教练可维护公共目录与知识库；会员只能使用会员端。当前登录账号不能取消自己的管理员角色。
            </p>
            <el-checkbox-group v-model="selectedRoles" class="role-options" :disabled="busy" aria-label="新角色">
              <el-checkbox v-for="item in roles" :key="item" :value="item"
                :disabled="item === 'ADMIN' && isSelf(editor)">
                {{ item }}
              </el-checkbox>
            </el-checkbox-group>
            <p class="sheet-note">保存后立即生效。若账号已被禁用，改角色不会自动恢复登录。</p>
            <p v-if="roleError" class="sheet-error" role="alert">{{ roleError }}</p>
          </div>
          <template #footer>
            <el-button :disabled="busy" @click="closeEditor">取消</el-button>
            <el-button type="primary" :loading="busy" :disabled="!selectedRoles.length" @click="saveRoles">
              保存角色
            </el-button>
          </template>
        </el-dialog>

        <div v-if="loading" class="console-skeleton" aria-busy="true" aria-label="正在加载账号">
          <span v-for="n in 6" :key="n" class="console-skeleton__row"></span>
        </div>

        <div v-else-if="!rows.length" class="sheet-state">
          <p class="section-kicker">{{ filtered ? '没有匹配' : '名录为空' }}</p>
          <h2>{{ filtered ? '没有符合条件的账号。' : '还没有账号记录。' }}</h2>
          <p v-if="filtered">换一个关键词、角色或状态再看看，也可以清除筛选回到全部账号。</p>
          <p v-else>会员注册后会出现在这份名录里。</p>
          <button v-if="filtered" type="button" class="btn btn--line" @click="clearFilters">清除筛选</button>
        </div>

        <div v-else class="ledger-scroll">
          <table class="ledger">
            <thead>
              <tr>
                <th class="col-no" scope="col">编号</th>
                <th class="col-account" scope="col">账号</th>
                <th class="col-name" scope="col">昵称</th>
                <th class="col-role" scope="col">角色</th>
                <th class="col-status" scope="col">状态</th>
                <th class="col-login" scope="col">上次登录</th>
                <th class="col-ops" scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.id">
                <td class="col-no"><span class="ledger-no">{{ indexNo(row.id) }}</span></td>
                <td class="col-account">
                  <div class="account-cell">
                    <span class="ledger-name">{{ row.account }}</span>
                    <span v-if="isSelf(row)" class="stamp stamp--self">当前账号</span>
                  </div>
                </td>
                <td class="col-name">{{ row.displayName || '—' }}</td>
                <td class="col-role"><span class="role-line">{{ row.roles.join(' / ') || '—' }}</span></td>
                <td class="col-status">
                  <span class="stamp" :class="statusClass(row.status)">{{ statusLabels[row.status] }}</span>
                </td>
                <td class="col-login">{{ formatDateTime(row.lastLoginAt) }}</td>
                <td class="col-ops">
                  <div class="ops">
                    <button type="button" class="text-link" :disabled="busy" @click="openRoles(row)">编辑角色</button>
                    <button type="button" class="text-link"
                      :class="row.status === 'ACTIVE' ? 'text-link--danger' : 'text-link--ok'"
                      :disabled="busy || isSelf(row)"
                      :title="isSelf(row) ? '不能禁用当前登录的账号' : undefined"
                      @click="toggle(row)">
                      {{ row.status === 'ACTIVE' ? '禁用' : '启用' }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <ConsolePager v-if="!loading && rows.length" :page="page" :page-count="pageCount" @change="load" />
      </section>
    </main>
  </div>
</template>

<style scoped>
/* 通用纸面样式见 styles/console.css，这里只放本页的列宽与账号排版 */

.console-toolbar__note {
  max-width: 320px;
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 10px;
  line-height: 1.6;
}

.col-no {
  width: 64px;
}

.col-account {
  width: 22%;
}

.col-name {
  width: 16%;
}

.col-role {
  width: 16%;
}

.col-status {
  width: 92px;
}

.col-login {
  width: 158px;
  color: var(--sg-ink-2);
  font-family: var(--sg-font-display);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}

.col-ops {
  width: 170px;
}

.account-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.account-cell .ledger-name {
  min-width: 0;
}

.col-account .stamp--self {
  flex: none;
  border-color: var(--sg-signal);
  color: var(--sg-signal);
}

.role-line {
  color: var(--sg-ink-2);
  font-size: 10.5px;
  letter-spacing: 0.06em;
  white-space: nowrap;
}

.role-sheet {
  display: grid;
  gap: 10px;
}

.role-options {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 22px;
}

@media (max-width: 900px) {
  .col-name,
  .col-login {
    display: none;
  }

  .ledger {
    min-width: 480px;
  }

  .col-account {
    width: 40%;
  }

  .col-role {
    width: auto;
  }

  .col-ops {
    width: auto;
  }

  .console-toolbar__note {
    max-width: none;
  }
}

@media (max-width: 640px) {
  /* 窄屏优先露出操作列：角色可在「编辑角色」里看 */
  .col-role {
    display: none;
  }

  .ledger {
    min-width: 0;
  }

  .col-no {
    width: 52px;
  }

  .col-account {
    width: auto;
  }

  .col-ops {
    width: 128px;
  }
}
</style>
