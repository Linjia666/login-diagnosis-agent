<script setup lang="ts">
import GlobalStatusBar from './components/GlobalStatusBar.vue'
</script>

<template>
  <div class="app-shell">
    <header class="app-header">
      <div class="brand">登录故障诊断 Agent · 前端控制台</div>
      <nav class="nav">
        <router-link to="/login-lab" class="nav-link">登录测试台</router-link>
        <router-link to="/tasks" class="nav-link">Agent 任务看板</router-link>
        <router-link to="/qa" class="nav-link">问答诊断</router-link>
        <router-link to="/events" class="nav-link">事件流</router-link>
        <router-link to="/model-settings" class="nav-link">模型设置</router-link>
      </nav>
    </header>
    <GlobalStatusBar />
    <main class="app-main">
      <router-view />
    </main>
  </div>
</template>
