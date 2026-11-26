<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const menus = [
  { path: '/admin', title: '用户管理' },
  { path: '/admin/catalog', title: '公共目录' },
  { path: '/admin/agent-logs', title: 'Agent 日志' },
  { path: '/admin/knowledge', title: '知识库' },
]

async function handleLogout() {
  try {
    await auth.logout()
  } finally {
    await router.push('/login')
  }
}
</script>

<template>
  <el-container class="layout">
    <el-aside width="200px" class="aside">
      <div class="brand">管理后台</div>
      <el-menu :default-active="route.path" router>
        <el-menu-item v-for="m in menus" :key="m.path" :index="m.path">
          <span>{{ m.title }}</span>
        </el-menu-item>
      </el-menu>
      <div class="back">
        <router-link to="/dashboard">返回会员端</router-link>
        <el-button link @click="handleLogout">退出登录</el-button>
      </div>
    </el-aside>
    <el-main class="main">
      <router-view />
    </el-main>
  </el-container>
</template>

<style scoped>
.layout { height: 100vh; }
.aside {
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--el-border-color-light);
}
.brand { height: 60px; display: flex; align-items: center; justify-content: center; font-weight: 600; }
.back {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 13px;
}
.main { background: var(--el-fill-color-lighter); }
.main :deep(.admin-page) { min-width: 0; max-width: 1500px; margin: 0 auto; padding: 20px; background: var(--el-bg-color); border-radius: 8px; }
.main :deep(h1) { margin: 0 0 18px; font-size: 22px; }
.main :deep(.admin-filters .el-select) { min-width: 134px; }
.main :deep(.el-pagination) { margin-top: 16px; flex-wrap: wrap; }
@media (max-width: 720px) {
  .layout { flex-direction: column; }
  .aside { width: 100% !important; flex-shrink: 0; border-right: 0; border-bottom: 1px solid var(--el-border-color-light); }
  .brand { height: 36px; }
  .aside :deep(.el-menu) { display: flex; flex-wrap: wrap; border-right: 0; }
  .aside :deep(.el-menu-item) { height: 36px; padding-inline: 10px; }
  .back { flex-direction: row; align-items: center; }
  .main { padding: 8px; }
  .main :deep(.admin-page) { padding: 12px; }
}
</style>
