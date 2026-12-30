import { createWebHistory, createRouter } from 'vue-router'
const layout = () => import('@/layout/index.vue')

export const constantRoutes = [
  {
    path: '/redirect', component: layout, hidden: true,
    children: [{ path: '/redirect/:path(.*)', component: () => import('@/views/redirect/index.vue') }]
  },
  { path: '/login', component: () => import('@/views/login.vue'), hidden: true },
  { path: '/401', component: () => import('@/views/error/401.vue'), hidden: true },
  {
    path: '/petnest', component: layout, hidden: true,
    children: [{
      path: 'notifications', name: 'PetNestNotifications',
      component: () => import('@/views/petnest/module.vue'),
      meta: { title: '消息通知', petnestSection: 'notifications', noCache: true }
    }, {
      // 门店基础信息、房型价格与服务费配置入口
      path: 'store-config', name: 'PetNestStoreConfig',
      component: () => import('@/views/petnest/module.vue'),
      meta: { title: '门店配置', petnestSection: 'storeConfig', noCache: true }
    }]
  },
  { path: '/:pathMatch(.*)*', component: () => import('@/views/error/404.vue'), hidden: true },
  { path: '/', redirect: '/petnest/dashboard', hidden: true },
  { path: '/index', redirect: '/petnest/dashboard', hidden: true },
  {
    path: '/user', component: layout, hidden: true,
    children: [{ path: 'profile', name: 'PetNestProfile', component: () => import('@/views/petnest/profile.vue'), meta: { title: '当前账号', noCache: true } }]
  }
]

export const dynamicRoutes = []
const router = createRouter({
  history: createWebHistory(),
  routes: constantRoutes,
  scrollBehavior: () => ({ top: 0 })
})

export default router

