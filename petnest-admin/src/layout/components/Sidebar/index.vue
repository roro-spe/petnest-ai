<template>
  <div class="sidebar-shell" :class="{ 'has-logo': showLogo }">
    <logo v-if="showLogo" :collapse="isCollapse" />
    <el-scrollbar wrap-class="scrollbar-wrapper">
      <nav aria-label="员工菜单">
        <el-menu :default-active="active.item?.id" :default-openeds="active.group ? [active.group.key] : []"
          :key="`${isCollapse}:${active.group?.key || ''}`" :collapse="isCollapse" unique-opened
          :collapse-transition="false" background-color="var(--pn-nav-background)"
          text-color="var(--pn-nav-foreground)" active-text-color="var(--pn-ink-900)" @select="selectEntry">
          <el-sub-menu v-for="group in groups" :key="group.key" :index="group.key" popper-class="pn-nav-popup">
            <template #title>
              <svg-icon :icon-class="group.items[0].icon" />
              <span>{{ group.label }}</span>
            </template>
            <el-menu-item v-for="item in group.items" :key="item.id" :index="item.id" class="pn-nav-entry">
              <svg-icon :icon-class="item.icon" />
              <span>{{ item.label }}</span>
              <span v-if="badge(item)" class="pn-menu-badge" aria-hidden="true">{{ Math.min(badge(item), 99) }}{{ badge(item) > 99 ? '+' : '' }}</span>
            </el-menu-item>
          </el-sub-menu>
        </el-menu>
      </nav>
      <div v-if="!isCollapse" class="nest-family" aria-hidden="true">让每一只毛孩子<br>都被温柔以待</div>
    </el-scrollbar>
  </div>
</template>

<script setup>
import Logo from './Logo.vue'
import useAppStore from '@/store/modules/app'
import useSettingsStore from '@/store/modules/settings'
import usePermissionStore from '@/store/modules/permission'
import useUserStore from '@/store/modules/user'
import { activeNavigation, entryTarget, projectNavigation } from '@/router/petnestNavigation'
import { navBadges, refreshNavBadges } from './useNavBadges'

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const settings = useSettingsStore()
const permission = usePermissionStore()
const user = useUserStore()
const groups = computed(() => projectNavigation(permission.sidebarRouters, user.permissions))
const active = computed(() => activeNavigation(groups.value, route.path, route.query.tab))
const showLogo = computed(() => settings.sidebarLogo)
const isCollapse = computed(() => !appStore.sidebar.opened)

function selectEntry(id) {
  const item = groups.value.flatMap(group => group.items).find(entry => entry.id === id)
  if (item) router.push(entryTarget(item))
}
function badge(item) {
  if (item.section === 'booking' && item.tab === 'orders') return navBadges.booking
  if (item.section === 'devices' && item.tab === 'alerts') return navBadges.devices
  return 0
}
onMounted(() => refreshNavBadges({ force: true }))
watch(() => route.fullPath, () => refreshNavBadges())
watch(() => user.permissions, () => refreshNavBadges({ force: true }))
</script>

<style scoped>
nav { width: 100%; }
.pn-nav-entry { gap: 8px; }
</style>
