import router from './router'
import { ElMessage } from 'element-plus'
import NProgress from 'nprogress'
import 'nprogress/nprogress.css'
import { getToken } from '@/utils/auth'
import useUserStore from '@/store/modules/user'
import useSettingsStore from '@/store/modules/settings'
import usePermissionStore from '@/store/modules/permission'
import { activeNavigation, projectNavigation } from '@/router/petnestNavigation'

NProgress.configure({ showSpinner: false })

router.beforeEach(async to => {
  NProgress.start()
  if (!getToken()) {
    if (to.path === '/login') return true
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  const user = useUserStore()
  const permission = usePermissionStore()
  try {
    if (!permission.addRoutes.length) {
      await user.getInfo()
      const routes = await permission.generateRoutes()
      routes.forEach(route => router.addRoute(route))
      return { path: to.path, query: to.query, hash: to.hash, replace: true }
    }
    if (to.path === '/login') {
      const groups = projectNavigation(permission.sidebarRouters, user.permissions)
      return groups[0]?.items[0]?.path || '/401'
    }
    const section = to.meta.petnestSection
    if (section === 'storeConfig' && !user.permissions.includes('staff:inventory:manage')) return '/401'
    const groups = projectNavigation(permission.sidebarRouters, user.permissions)
    const { item } = activeNavigation(groups, to.path, to.query.tab)
    if (item?.label || to.meta.title) useSettingsStore().setTitle(item?.label || to.meta.title)
    return true
  } catch (error) {
    user.clearSession()
    permission.resetRoutes()
    ElMessage.error(error.message || '员工资料或菜单加载失败，请重新登录')
    return { path: '/login', query: { redirect: to.fullPath } }
  }
})

router.afterEach(() => NProgress.done())
router.onError(() => NProgress.done())

