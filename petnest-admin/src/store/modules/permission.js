import router, { constantRoutes } from '@/router'
import { getRouters } from '@/api/menu'

const views = {
  Layout: () => import('@/layout/index.vue'),
  'petnest/module': () => import('@/views/petnest/module.vue')
}

function resolveRoutes(routes) {
  return routes.map(route => {
    const component = views[route.component]
    if (!component) throw new Error('无法加载菜单页面')
    return {
      ...route,
      component,
      children: route.children ? resolveRoutes(route.children) : undefined
    }
  })
}

const usePermissionStore = defineStore('permission', {
  state: () => ({ routes: [], addRoutes: [], defaultRoutes: [], topbarRouters: [], sidebarRouters: [] }),
  actions: {
    async generateRoutes() {
      const routes = resolveRoutes(await getRouters())
      this.routes = constantRoutes.concat(routes)
      this.addRoutes = routes
      this.defaultRoutes = this.routes
      this.topbarRouters = routes
      this.sidebarRouters = routes
      return routes
    },
    setSidebarRouters(routes) {
      this.sidebarRouters = routes
    },
    resetRoutes() {
      for (const route of this.addRoutes) router.removeRoute(route.name)
      this.$reset()
    }
  }
})

export default usePermissionStore
