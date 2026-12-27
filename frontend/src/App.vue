<template>
  <div class="app-shell">
    <header class="app-header">
      <div class="brand" @click="goHome">RepoPilot</div>
      <nav class="app-nav">
        <router-link to="/" class="nav-link" exact-active-class="nav-link-active">仓库</router-link>
        <router-link to="/tickets" class="nav-link" active-class="nav-link-active">缺陷工单</router-link>
        <router-link to="/knowledge" class="nav-link" active-class="nav-link-active">知识库</router-link>
        <router-link to="/events" class="nav-link" active-class="nav-link-active">事件接入</router-link>
      </nav>
      <span class="subtitle">AI 代码缺陷诊断 Agent · 仓库接入、代码索引与自主调查</span>
    </header>
    <main class="app-main">
      <router-view />
    </main>
  </div>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'

const router = useRouter()
function goHome() {
  router.push('/')
}
</script>

<style>
html,
body,
#app {
  margin: 0;
  min-height: 100%;
  background: #f5f7fa;
  color: #303133;
  font-family: 'Segoe UI', 'Microsoft YaHei', system-ui, sans-serif;
}

.app-header {
  display: flex;
  align-items: baseline;
  gap: 14px;
  padding: 14px 28px;
  background: #1f2d3d;
  color: #fff;
}

.brand {
  font-size: 20px;
  font-weight: 700;
  cursor: pointer;
  letter-spacing: 0.5px;
}

.subtitle {
  font-size: 13px;
  color: #a9b7c6;
}

.app-nav {
  display: flex;
  gap: 14px;
  margin-left: 8px;
}

.nav-link {
  color: #c9d4e0;
  text-decoration: none;
  font-size: 14px;
}

.nav-link:hover,
.nav-link-active {
  color: #fff;
  font-weight: 600;
}

.app-main {
  padding: 20px 28px 40px;
  max-width: 1280px;
  margin: 0 auto;
}

.page-title {
  margin: 0 0 16px;
  font-size: 18px;
  font-weight: 600;
}

.toolbar {
  display: flex;
  gap: 10px;
  margin-bottom: 16px;
  flex-wrap: wrap;
  align-items: center;
}

.mono {
  font-family: Consolas, 'Courier New', monospace;
}
</style>
