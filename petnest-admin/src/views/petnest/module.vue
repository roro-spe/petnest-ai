<script setup>
import { defineAsyncComponent } from 'vue'
import useUserStore from '@/store/modules/user'

// 按 section 懒加载：进入任一业务页只加载对应 section 代码，不再一次性静态导入全部 11 个页面。
// 新增 section 时：在下方注册异步组件，并在模板中按 section 条件渲染；路由与 meta.petnestSection 见 docs/foundation-api.md。
const Dashboard = defineAsyncComponent(() => import('./Dashboard.vue'))
const Bookings = defineAsyncComponent(() => import('./Bookings.vue'))
const OwnerDirectory = defineAsyncComponent(() => import('./OwnerDirectory.vue'))
const Health = defineAsyncComponent(() => import('./Health.vue'))
const Inventory = defineAsyncComponent(() => import('./Inventory.vue'))
const Care = defineAsyncComponent(() => import('./Care.vue'))
const Incidents = defineAsyncComponent(() => import('./Incidents.vue'))
const Ai = defineAsyncComponent(() => import('./Ai.vue'))
const Device = defineAsyncComponent(() => import('./Device.vue'))
const Notifications = defineAsyncComponent(() => import('./Notifications.vue'))
const SystemAdmin = defineAsyncComponent(() => import('./SystemAdmin.vue'))
const StoreConfig = defineAsyncComponent(() => import('./StoreConfig.vue'))

const route = useRoute()
const router = useRouter()
const user = useUserStore()
const section = computed(() => route.meta.petnestSection)
const can = permission => user.permissions.includes(permission)
const paths = {
  booking: 'bookings',
  owners: 'owners',
  care: 'care',
  devices: 'devices',
  incidents: 'incidents',
  notifications: 'notifications',
  health: 'health'
}
function navigate(target, query) {
  const path = paths[target]
  if (!path) return
  router.push(query ? { path: '/petnest/' + path, query } : '/petnest/' + path)
}
const queryText = key => (typeof route.query[key] === 'string' ? route.query[key] : '')
</script>

<template>
  <div class="petnest-module">
    <Dashboard v-if="section === 'workspace'" :token="user.token" active
      :can-orders="can('staff:order:manage')"
      :can-alerts="can('staff:iot:manage')" :can-care="can('staff:care:manage')"
      :can-owners="can('staff:owner:lookup')" @navigate="navigate" />
    <Bookings v-else-if="section === 'booking'" :token="user.token" :can-read-orders="can('staff:order:manage')" />
    <OwnerDirectory v-else-if="section === 'owners'" :token="user.token" :can-manage-pets="can('staff:pet:manage')" />
    <Health v-else-if="section === 'health' && can('staff:pet:manage')" :token="user.token" active />
    <Inventory v-else-if="section === 'inventory'" :token="user.token" />
    <Care v-else-if="section === 'care'" :token="user.token" active :can-publish="can('staff:report:publish')" :initial-order-id="queryText('orderId')" :initial-date="queryText('date')" />
    <Incidents v-else-if="section === 'incidents' && can('staff:care:manage')" :token="user.token" active :initial-order-id="queryText('orderId')" :initial-incident-id="queryText('incidentId')" />
    <Ai v-else-if="section === 'ai'" :token="user.token" :can-assess="can('staff:ai:assess')" :can-knowledge="can('staff:knowledge:manage')" />
    <Device v-else-if="section === 'devices'" :token="user.token" />
    <Notifications v-else-if="section === 'notifications'" :token="user.token" active />
    <SystemAdmin v-else-if="['users','roles','menus'].includes(section) && can('staff:system:manage')" :key="section" :section="section" :token="user.token" />
    <StoreConfig v-else-if="section === 'storeConfig'" :token="user.token" />
  </div>
</template>
