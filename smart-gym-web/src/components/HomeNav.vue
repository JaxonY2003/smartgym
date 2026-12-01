<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const links = [
  { path: '/', label: '首页' },
  { path: '/agent', label: 'AI 助理' },
  { path: '/workout-plan', label: '训练计划' },
  { path: '/workout-session', label: '训练记录' },
  { path: '/nutrition', label: '饮食' },
  { path: '/exercises', label: '动作库' },
  { path: '/profile', label: '档案' },
]

const navOpen = ref(false)
const userOpen = ref(false)
const userArea = ref<HTMLElement | null>(null)
const initial = computed(() => auth.user?.displayName?.trim().slice(0, 1) || '会')
// 首页只在自己的路径上高亮，否则会匹配所有路由
const isActive = (path: string) => (path === '/' ? route.path === '/' : route.path.startsWith(path))

function closeMenus() {
  navOpen.value = false
  userOpen.value = false
}

function onDocumentPointerDown(event: PointerEvent) {
  const target = event.target as Node
  if (userOpen.value && userArea.value && !userArea.value.contains(target)) {
    userOpen.value = false
  }
  if (navOpen.value && !(target instanceof Element && target.closest('.sg-nav'))) {
    navOpen.value = false
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') closeMenus()
}

async function handleLogout() {
  try {
    await auth.logout()
  } finally {
    closeMenus()
    router.push('/login')
  }
}

watch(() => route.path, closeMenus)
onMounted(() => {
  document.addEventListener('pointerdown', onDocumentPointerDown)
  document.addEventListener('keydown', onKeydown)
})
onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <header class="sg-nav">
    <div class="sg-nav__inner">
      <router-link to="/" class="sg-brand" aria-label="SmartGym Copilot 首页">
        <svg class="sg-brand__mark" viewBox="0 0 28 28" aria-hidden="true">
          <circle cx="14" cy="14" r="10.5" fill="none" stroke="currentColor" stroke-width="2.4" />
          <circle cx="14" cy="14" r="3.4" fill="currentColor" />
          <path d="M14 3.5v3M14 21.5v3" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" />
        </svg>
        <span class="sg-brand__name">SmartGym</span>
        <span class="sg-brand__sub">Copilot</span>
      </router-link>

      <nav class="sg-nav__links" aria-label="主导航">
        <router-link
          v-for="link in links"
          :key="link.path"
          :to="link.path"
          class="sg-nav__link"
          :class="{ 'is-active': isActive(link.path) }"
          :aria-current="isActive(link.path) ? 'page' : undefined"
        >
          {{ link.label }}
        </router-link>
      </nav>

      <div class="sg-nav__right">
        <div ref="userArea" class="sg-user">
          <button
            type="button"
            class="sg-user__button"
            :aria-expanded="userOpen"
            aria-haspopup="menu"
            @click="userOpen = !userOpen"
          >
            <span class="sg-user__avatar" aria-hidden="true">{{ initial }}</span>
            <span class="sg-user__name">{{ auth.user?.displayName ?? '会员' }}</span>
            <svg class="sg-user__chev" viewBox="0 0 10 6" aria-hidden="true">
              <path d="M1 1l4 4 4-4" fill="none" stroke="currentColor" stroke-width="1.4" />
            </svg>
          </button>
          <div v-if="userOpen" class="sg-user__menu" role="menu">
            <router-link to="/profile" class="sg-user__item" role="menuitem">健康档案</router-link>
            <router-link v-if="auth.isAdmin" to="/admin" class="sg-user__item" role="menuitem">
              管理后台
            </router-link>
            <button type="button" class="sg-user__item" role="menuitem" @click="handleLogout">
              退出登录
            </button>
          </div>
        </div>

        <button
          type="button"
          class="sg-nav__toggle"
          :aria-expanded="navOpen"
          aria-controls="sg-mobile-nav"
          @click="navOpen = !navOpen"
        >
          <span class="sg-sr-only">{{ navOpen ? '关闭导航' : '打开导航' }}</span>
          <span class="sg-nav__bar" :class="{ 'is-open': navOpen }" aria-hidden="true"></span>
        </button>
      </div>
    </div>

    <nav v-if="navOpen" id="sg-mobile-nav" class="sg-mobile" aria-label="移动导航">
      <router-link
        v-for="link in links"
        :key="link.path"
        :to="link.path"
        class="sg-mobile__link"
        :class="{ 'is-active': isActive(link.path) }"
      >
        {{ link.label }}
      </router-link>
      <router-link v-if="auth.isAdmin" to="/admin" class="sg-mobile__link">管理后台</router-link>
      <button type="button" class="sg-mobile__link sg-mobile__logout" @click="handleLogout">
        退出登录
      </button>
    </nav>
  </header>
</template>

<style scoped>
.sg-nav {
  position: sticky;
  top: 0;
  z-index: 20;
  background: var(--sg-paper);
  border-bottom: 1px solid var(--sg-rule);
}

.sg-nav__inner {
  max-width: var(--sg-container);
  margin: 0 auto;
  padding: 0 var(--sg-gutter);
  height: 72px;
  display: flex;
  align-items: center;
  gap: 40px;
}

.sg-brand {
  display: flex;
  align-items: baseline;
  gap: 5px;
  color: var(--sg-ink);
  text-decoration: none;
  flex: none;
}

.sg-brand__mark {
  width: 24px;
  height: 24px;
  align-self: center;
  margin-right: 3px;
  color: var(--sg-signal);
}

.sg-brand__name {
  font-family: var(--sg-font-display);
  font-size: 24px;
  font-weight: 600;
  letter-spacing: 0.015em;
  line-height: 1;
}

.sg-brand__sub {
  font-size: 13px;
  font-weight: 400;
  color: var(--sg-ink-2);
  letter-spacing: 0.06em;
}

.sg-nav__links {
  display: flex;
  align-items: stretch;
  gap: 26px;
  height: 100%;
  margin-left: 12px;
}

.sg-nav__link {
  position: relative;
  display: inline-flex;
  align-items: center;
  font-size: 14px;
  color: var(--sg-ink-2);
  text-decoration: none;
  transition: color 120ms ease;
}

.sg-nav__link:hover {
  color: var(--sg-ink);
}

.sg-nav__link.is-active {
  color: var(--sg-ink);
  font-weight: 500;
}

.sg-nav__link.is-active::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 20px;
  height: 2px;
  background: var(--sg-signal);
}

.sg-nav__right {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
}

.sg-user {
  position: relative;
}

.sg-user__button {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 5px 6px 5px 5px;
  border: 1px solid transparent;
  border-radius: 2px;
  background: transparent;
  cursor: pointer;
  color: var(--sg-ink);
}

.sg-user__button:hover {
  border-color: var(--sg-rule);
}

.sg-user__avatar {
  width: 30px;
  height: 30px;
  border-radius: 999px;
  display: grid;
  place-items: center;
  background: var(--sg-ink);
  color: var(--sg-surface);
  font-size: 13px;
  line-height: 1;
}

.sg-user__name {
  font-size: 14px;
  max-width: 110px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sg-user__chev {
  width: 10px;
  height: 6px;
  color: var(--sg-ink-3);
}

.sg-user__menu {
  position: absolute;
  right: 0;
  top: calc(100% + 8px);
  width: 168px;
  padding: 6px;
  background: var(--sg-surface);
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  display: flex;
  flex-direction: column;
}

.sg-user__item {
  display: block;
  width: 100%;
  padding: 9px 12px;
  border: 0;
  background: transparent;
  text-align: left;
  font-family: inherit;
  font-size: 14px;
  color: var(--sg-ink-2);
  text-decoration: none;
  cursor: pointer;
  border-radius: 2px;
}

.sg-user__item:hover {
  background: var(--sg-paper);
  color: var(--sg-ink);
}

.sg-nav__toggle {
  display: none;
  width: 38px;
  height: 38px;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--sg-rule);
  border-radius: 2px;
  background: transparent;
  cursor: pointer;
}

.sg-nav__bar,
.sg-nav__bar::before,
.sg-nav__bar::after {
  display: block;
  width: 16px;
  height: 1.5px;
  background: var(--sg-ink);
  transition: transform 160ms ease, opacity 120ms ease;
}

.sg-nav__bar {
  position: relative;
}

.sg-nav__bar::before,
.sg-nav__bar::after {
  content: '';
  position: absolute;
  left: 0;
}

.sg-nav__bar::before {
  top: -5px;
}

.sg-nav__bar::after {
  top: 5px;
}

.sg-nav__bar.is-open {
  background: transparent;
}

.sg-nav__bar.is-open::before {
  transform: translateY(5px) rotate(45deg);
}

.sg-nav__bar.is-open::after {
  transform: translateY(-5px) rotate(-45deg);
}

.sg-mobile {
  display: none;
  padding: 8px var(--sg-gutter) 20px;
  border-top: 1px solid var(--sg-rule);
  background: var(--sg-paper);
}

.sg-mobile__link {
  display: block;
  padding: 13px 2px;
  border-bottom: 1px solid var(--sg-rule);
  color: var(--sg-ink-2);
  font-size: 15px;
  text-align: left;
  text-decoration: none;
  background: transparent;
  border-left: 0;
  border-right: 0;
  border-top: 0;
  width: 100%;
  font-family: inherit;
}

.sg-mobile__link.is-active {
  color: var(--sg-signal);
}

.sg-mobile__logout {
  color: var(--sg-signal);
  cursor: pointer;
}

@media (max-width: 1080px) {
  .sg-nav__inner {
    gap: 24px;
  }

  .sg-nav__links {
    gap: 18px;
    margin-left: 0;
  }

  .sg-nav__link {
    font-size: 13px;
  }
}

@media (max-width: 900px) {
  .sg-nav__inner {
    height: 62px;
  }

  .sg-nav__links {
    display: none;
  }

  .sg-nav__toggle {
    display: inline-flex;
  }

  .sg-mobile {
    display: block;
  }

  .sg-user__name,
  .sg-user__chev {
    display: none;
  }

  .sg-brand__name {
    font-size: 22px;
  }
}
</style>
