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
    <el-aside width="208px" class="aside">
      <div class="brand">
        <p class="brand__kicker">SmartGym Copilot</p>
        <span class="brand__name">管理后台</span>
      </div>
      <el-menu :default-active="route.path" class="nav" router>
        <el-menu-item v-for="m in menus" :key="m.path" :index="m.path">
          <span>{{ m.title }}</span>
        </el-menu-item>
      </el-menu>
      <div class="back">
        <router-link to="/">返回会员端</router-link>
        <button type="button" class="back__link" @click="handleLogout">退出登录</button>
      </div>
    </el-aside>
    <el-main class="main">
      <router-view />
    </el-main>
  </el-container>
</template>

<style scoped>
.layout {
  height: 100vh;
  background: var(--sg-paper);
  color: var(--sg-ink);
  font-family: var(--sg-font-body);
}

.aside {
  display: flex;
  flex-direction: column;
  background: var(--sg-paper);
  border-right: 1px solid var(--sg-rule);
}

.brand {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 22px 22px 18px;
  border-bottom: 2px solid var(--sg-ink);
}

.brand__kicker {
  margin: 0;
  color: var(--sg-ink-3);
  font-size: 9px;
  letter-spacing: 0.16em;
  text-transform: uppercase;
}

.brand__name {
  color: var(--sg-ink);
  font-size: 16px;
  font-weight: 600;
  letter-spacing: -0.02em;
}

.nav {
  flex: 1;
  padding-top: 10px;
  border-right: 0;
  background: transparent;
}

.nav :deep(.el-menu-item) {
  height: 40px;
  margin: 0 12px 2px;
  padding: 0 10px !important;
  border-radius: 0;
  color: var(--sg-ink-3);
  font-size: 12px;
  line-height: 40px;
}

.nav :deep(.el-menu-item:hover) {
  background: var(--sg-surface);
  color: var(--sg-ink);
}

.nav :deep(.el-menu-item.is-active) {
  background: var(--sg-surface);
  color: var(--sg-ink);
  font-weight: 600;
  box-shadow: inset 2px 0 0 var(--sg-signal);
}

.back {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px 22px 18px;
  border-top: 1px solid var(--sg-rule);
  font-size: 11px;
}

.back a,
.back__link {
  width: fit-content;
  border: 0;
  padding: 0;
  background: none;
  color: var(--sg-ink-2);
  font: inherit;
  text-decoration: underline;
  text-decoration-color: var(--sg-rule-strong);
  text-underline-offset: 3px;
  cursor: pointer;
}

.back a:hover,
.back__link:hover {
  color: var(--sg-signal);
  text-decoration-color: var(--sg-signal);
}

.main {
  padding: 0;
  background: var(--sg-paper);
}

/* 旧版后台页面仍使用 .admin-page 卡片布局 */
.main :deep(.admin-page) {
  min-width: 0;
  max-width: 1500px;
  margin: 16px auto;
  padding: 20px;
  background: var(--el-bg-color);
  border-radius: 8px;
}

.main :deep(.admin-page h1) {
  margin: 0 0 18px;
  font-size: 22px;
}

.main :deep(.admin-filters .el-select) {
  min-width: 134px;
}

.main :deep(.el-pagination) {
  margin-top: 16px;
  flex-wrap: wrap;
}

@media (max-width: 720px) {
  .layout {
    flex-direction: column;
    height: auto;
    min-height: 100vh;
  }

  .aside {
    width: 100% !important;
    flex-shrink: 0;
    border-right: 0;
    border-bottom: 1px solid var(--sg-rule);
  }

  .brand {
    flex-direction: row;
    align-items: baseline;
    gap: 10px;
    padding: 12px 16px 8px;
    border-bottom-width: 1px;
  }

  .brand__kicker {
    display: none;
  }

  .brand__name {
    font-size: 14px;
  }

  .nav {
    display: flex;
    flex: none;
    flex-wrap: wrap;
    padding: 6px 12px 0;
  }

  .nav :deep(.el-menu-item) {
    height: 32px;
    margin: 0 2px 4px;
    padding: 0 8px !important;
    line-height: 32px;
  }

  .nav :deep(.el-menu-item.is-active) {
    background: transparent;
    box-shadow: inset 0 -2px 0 var(--sg-signal);
  }

  .back {
    flex-direction: row;
    align-items: center;
    gap: 16px;
    padding: 8px 16px 10px;
  }

  .main :deep(.admin-page) {
    margin: 10px;
    padding: 14px;
  }
}
</style>
