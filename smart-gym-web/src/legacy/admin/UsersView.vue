<script setup lang="ts">
// 归档：改版前的后台「用户管理」页（Element Plus 表格 + 角色弹窗）。
// 现行页面见 views/admin/users/index.vue，本文件不注册路由、不参与构建。
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, roles, type AdminUser, type Role, type UserStatus } from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { askReason, formatTime, textOf, useAdminList } from './adminList'

const auth = useAuthStore()
const keyword = ref('')
const role = ref<Role>()
const status = ref<UserStatus>()
const { page, pageSize, rows, total, loading, error, load } = useAdminList((page, pageSize, signal) =>
  adminApi.users({ keyword: keyword.value.trim() || undefined, role: role.value, status: status.value, page, pageSize }, signal))
const mutationError = ref('')
const busy = ref(false)
const editor = ref<AdminUser>()
const selectedRoles = ref<Role[]>([])

onMounted(() => load())

async function toggle(row: AdminUser) {
  if (busy.value) return
  busy.value = true
  mutationError.value = ''
  try {
    const next = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE'
    const reason = await askReason(`${next === 'ACTIVE' ? '启用' : '禁用'} ${row.account}`)
    if (!reason) return
    await adminApi.userStatus(row.id, next, reason)
    ElMessage.success('账号状态已更新')
    await load()
  } catch (failure) {
    mutationError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}

function edit(row: AdminUser) {
  editor.value = row
  selectedRoles.value = [...row.roles]
  mutationError.value = ''
}

async function saveRoles() {
  if (!editor.value || !selectedRoles.value.length || busy.value) return
  busy.value = true
  mutationError.value = ''
  try {
    await adminApi.userRoles(editor.value.id, selectedRoles.value)
    editor.value = undefined
    ElMessage.success('角色已更新')
    await load()
  } catch (failure) {
    mutationError.value = textOf(failure)
  } finally {
    busy.value = false
  }
}
function beforeCloseRoles(done: () => void) {
  if (!busy.value) done()
}

function onRolesVisibilityChange(open: boolean) {
  if (!open) editor.value = undefined
}
</script>

<template>
  <section class="admin-page" aria-label="用户管理">
    <h1>用户管理</h1>
    <el-form inline class="admin-filters" @submit.prevent="load(1)">
      <el-form-item label="账号或昵称"><el-input v-model="keyword" clearable maxlength="128" /></el-form-item>
      <el-form-item label="角色">
        <el-select v-model="role" clearable placeholder="全部角色">
          <el-option v-for="item in roles" :key="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="status" clearable placeholder="全部状态">
          <el-option label="正常" value="ACTIVE" /><el-option label="已禁用" value="DISABLED" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button></el-form-item>
    </el-form>
    <el-alert v-if="error || (mutationError && !editor)" :title="error || mutationError" type="error" :closable="false" />
    <el-table v-loading="loading" :data="rows" row-key="id" empty-text="没有匹配的用户">
      <el-table-column prop="id" label="ID" width="90" />
      <el-table-column prop="account" label="账号" min-width="150" />
      <el-table-column prop="displayName" label="昵称" min-width="120" />
      <el-table-column label="角色" min-width="180"><template #default="{ row }">{{ row.roles.join(' / ') || '—' }}</template></el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'">{{ row.status === 'ACTIVE' ? '正常' : '已禁用' }}</el-tag></template>
      </el-table-column>
      <el-table-column label="上次登录" min-width="175"><template #default="{ row }">{{ formatTime(row.lastLoginAt) }}</template></el-table-column>
      <el-table-column label="操作" width="170">
        <template #default="{ row }">
          <el-button link type="primary" :disabled="busy" @click="edit(row)">编辑角色</el-button>
          <el-button link :type="row.status === 'ACTIVE' ? 'danger' : 'primary'" :disabled="busy || row.id === auth.user?.id" @click="toggle(row)">
            {{ row.status === 'ACTIVE' ? '禁用' : '启用' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination v-if="total > pageSize" :current-page="page" :page-size="pageSize" :total="total" layout="prev, pager, next, total" @current-change="load" />
    <el-dialog :model-value="!!editor" :title="`编辑角色 · ${editor?.account ?? ''}`" width="min(440px, 94vw)" :before-close="beforeCloseRoles" @update:model-value="onRolesVisibilityChange">
      <el-alert v-if="mutationError" :title="mutationError" type="error" :closable="false" />
      <el-checkbox-group v-model="selectedRoles" :disabled="busy" aria-label="新角色">
        <el-checkbox v-for="item in roles" :key="item" :value="item" :disabled="item === 'ADMIN' && editor?.id === auth.user?.id">{{ item }}</el-checkbox>
      </el-checkbox-group>
      <template #footer><el-button :disabled="busy" @click="editor = undefined">取消</el-button><el-button type="primary" :loading="busy" :disabled="selectedRoles.length === 0" @click="saveRoles">保存角色</el-button></template>
    </el-dialog>
  </section>
</template>
