<template>
  <router-view v-if="isLoginPage" />
  <div v-else class="app-shell">
    <aside class="rp-sidebar">
      <div class="rp-brand" role="button" tabindex="0" @click="goHome" @keydown.enter="goHome" @keydown.space.prevent="goHome">RepoPilot</div>
      <div class="rp-brand-sub">研发故障闭环平台</div>
      <nav class="rp-nav" aria-label="主导航">
        <div class="rp-nav-group">
          <div class="rp-nav-group-title">仓库</div>
          <router-link to="/" class="rp-nav-link" exact-active-class="is-active">仓库</router-link>
          <router-link to="/repositories/13/modules" class="rp-nav-link" active-class="is-active">业务模块</router-link>
        </div>
        <div class="rp-nav-group">
          <div class="rp-nav-group-title">工单</div>
          <router-link to="/tickets" class="rp-nav-link" active-class="is-active">缺陷工单</router-link>
        </div>
        <div class="rp-nav-group">
          <div class="rp-nav-group-title">事件</div>
          <router-link to="/events" class="rp-nav-link" active-class="is-active">事件接入</router-link>
        </div>
        <div class="rp-nav-group">
          <div class="rp-nav-group-title">知识库</div>
          <router-link to="/knowledge" class="rp-nav-link" active-class="is-active">知识库</router-link>
        </div>
      </nav>
      <div class="rp-sidebar-foot">单实例部署 · 已启用登录与 RBAC</div>
    </aside>

    <div class="rp-frame">
      <header class="rp-topbar">
        <div class="rp-topbar-crumb">RepoPilot <span class="rp-crumb-sep">/</span> <span>{{ $route.path === '/' ? '仓库' : ($route.path.startsWith('/tickets') ? '缺陷工单' : ($route.path.startsWith('/events') ? '事件接入' : ($route.path.startsWith('/knowledge') ? '知识库' : ($route.path.startsWith('/repositories') ? '仓库详情' : $route.path)))) }}</span></div>
        <input
          class="rp-global-search"
          type="text"
          aria-label="全局快捷跳转"
          placeholder="快捷跳转：工单号 / 事件 ID / 仓库，Enter 跳转"
          @keyup.enter="quickJump"
        />
        <div class="rp-user" v-if="authState.user">
          <span class="rp-env-dot" aria-hidden="true"></span>
          <span class="rp-mono">{{ authState.user.username }}</span>
          <span class="rp-env-sep">·</span>
          <span>{{ roleLabel(authState.user.role) }}</span>
        </div>
        <el-button size="small" :loading="loggingOut" @click="handleLogout">退出登录</el-button>
      </header>
      <main class="rp-main">
        <router-view />
      </main>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { logout } from './api/auth'
import { authState, clearCurrentUser, roleLabel } from './stores/auth'

const route = useRoute()
const router = useRouter()
const loggingOut = ref(false)
const isLoginPage = computed(() => route.name === 'login')

function goHome() {
  router.push('/')
}
function quickJump(event: Event) {
  const value = ((event.target as HTMLInputElement).value || '').trim()
  const upper = value.toUpperCase()
  const path = upper.indexOf('BUG-') >= 0 || value.charAt(0) === '#'
    ? '/tickets'
    : (value.indexOf('N-') >= 0 || value.indexOf('mall-pay') >= 0 ? '/events' : '/')
  void router.push({ path, query: { keyword: value } })
}
async function handleLogout() {
  if (loggingOut.value) return
  loggingOut.value = true
  try {
    await logout()
  } catch {
    // Session may already be expired; clearing local state still returns to login.
  } finally {
    clearCurrentUser()
    loggingOut.value = false
    await router.replace('/login')
  }
}
</script>

<style>
.app-shell {
  display: flex;
  min-height: 100vh;
  background: var(--rp-bg);
}

.rp-sidebar {
  width: var(--rp-sidebar-w);
  flex: 0 0 var(--rp-sidebar-w);
  background: var(--rp-surface);
  border-right: 1px solid var(--rp-border);
  display: flex;
  flex-direction: column;
  padding: 12px 0;
  position: sticky;
  top: 0;
  height: 100vh;
}
.rp-brand {
  padding: 0 14px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--rp-text);
  cursor: pointer;
}
.rp-brand-sub {
  padding: 2px 14px 12px;
  font-size: 11px;
  color: var(--rp-text-muted);
  border-bottom: 1px solid var(--rp-border);
}
.rp-nav { padding: 8px 0; flex: 1; }
.rp-nav-group { margin-top: 10px; }
.rp-nav-group-title {
  padding: 4px 14px;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--rp-text-muted);
}
.rp-nav-link {
  display: block;
  padding: 6px 14px 6px 12px;
  margin: 1px 0;
  border-left: 2px solid transparent;
  color: var(--rp-text-2);
  font-size: 13px;
  text-decoration: none;
  transition: background-color 160ms ease, color 160ms ease, border-color 160ms ease;
  cursor: pointer;
}
.rp-nav-link:hover { background: var(--rp-surface-hover); color: var(--rp-text); text-decoration: none; }
.rp-nav-link.is-active {
  border-left-color: var(--rp-accent);
  background: var(--rp-accent-soft);
  color: var(--rp-accent);
  font-weight: 600;
}
.rp-sidebar-foot {
  padding: 10px 14px 0;
  border-top: 1px solid var(--rp-border);
  font-size: 11px;
  color: var(--rp-text-muted);
}

.rp-frame { flex: 1; min-width: 0; display: flex; flex-direction: column; }
.rp-topbar {
  height: var(--rp-topbar-h);
  flex: 0 0 var(--rp-topbar-h);
  display: flex;
  align-items: center;
  gap: var(--rp-space-4);
  padding: 0 20px;
  background: var(--rp-surface);
  border-bottom: 1px solid var(--rp-border);
  position: sticky;
  top: 0;
  z-index: 10;
}
.rp-topbar-crumb {
  font-size: 12px;
  color: var(--rp-text-2);
  font-family: var(--rp-font-mono);
  white-space: nowrap;
}
.rp-crumb-sep { color: var(--rp-text-muted); margin: 0 6px; }
.rp-global-search {
  flex: 1;
  max-width: 420px;
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
  color: var(--rp-text);
  background: var(--rp-surface-2);
  border: 1px solid var(--rp-border);
  border-radius: var(--rp-radius-sm);
  outline: none;
}
.rp-global-search::placeholder { color: var(--rp-text-muted); }
.rp-global-search:focus { background: var(--rp-surface); border-color: var(--rp-accent); }
.rp-env {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--rp-text-2);
  white-space: nowrap;
}
.rp-env-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--rp-success);
  flex: 0 0 auto;
}
.rp-env-sep { color: var(--rp-text-muted); }
.rp-user {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--rp-text-2);
  white-space: nowrap;
}

.rp-main {
  padding: 16px 20px 32px;
  max-width: 1600px;
  width: 100%;
  margin: 0 auto;
}

@media (max-width: 1023px) {
  .rp-sidebar { width: 56px; flex-basis: 56px; }
  .rp-brand { padding: 0 8px; font-size: 12px; }
  .rp-brand-sub, .rp-nav-group-title, .rp-sidebar-foot { display: none; }
  .rp-nav-link { padding: 12px 4px; text-align: center; font-size: 11px; }
  .rp-topbar-crumb { display: none; }
}
@media (max-width: 640px) {
  .rp-sidebar { width: 48px; flex-basis: 48px; }
  .rp-topbar { padding: 0 10px; gap: 8px; }
  .rp-global-search { max-width: none; min-width: 0; }
  .rp-env { display: none; }
  .rp-main { padding: 12px 10px 24px; }
}
</style>
