import { createRouter, createWebHistory } from 'vue-router'
import LoginLabView from '../views/LoginLabView.vue'
import TaskBoardView from '../views/TaskBoardView.vue'
import ModelSettingsView from '../views/ModelSettingsView.vue'
import QaDiagnoseView from '../views/QaDiagnoseView.vue'
import EventStreamView from '../views/EventStreamView.vue'

// 页面：登录测试台、Agent 任务看板、问答诊断、事件流、模型设置；任务详情在看板页内展开，事件详情在事件流页抽屉展开
const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/login-lab' },
    { path: '/login-lab', name: 'login-lab', component: LoginLabView },
    { path: '/tasks', name: 'tasks', component: TaskBoardView },
    { path: '/qa', name: 'qa', component: QaDiagnoseView },
    { path: '/events', name: 'events', component: EventStreamView },
    { path: '/model-settings', name: 'model-settings', component: ModelSettingsView },
  ],
})

export default router
