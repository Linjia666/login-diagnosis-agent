import { createRouter, createWebHistory } from 'vue-router'
import LoginLabView from '../views/LoginLabView.vue'
import TaskBoardView from '../views/TaskBoardView.vue'
import ModelSettingsView from '../views/ModelSettingsView.vue'

// 三个页面：登录测试台、Agent 任务看板、模型设置；任务详情在看板页内展开，不另开页面
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/login-lab' },
    { path: '/login-lab', name: 'login-lab', component: LoginLabView },
    { path: '/tasks', name: 'tasks', component: TaskBoardView },
    { path: '/model-settings', name: 'model-settings', component: ModelSettingsView },
  ],
})

export default router
