<template>
  <!-- 语言与组件尺寸（large/default/small）的唯一入口；ElConfigProvider 不产生额外 DOM -->
  <el-config-provider :locale="locale" :size="size">
    <router-view />
  </el-config-provider>
</template>

<script setup>
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { storeToRefs } from 'pinia'
import useAppStore from '@/store/modules/app'
import useSettingsStore from '@/store/modules/settings'
import { handleThemeStyle } from '@/utils/theme'

// 按需引入后不再挂载 ElementPlus 插件，locale / size 由 el-config-provider 接管。
// size 取自 app store（Cookie 持久化），响应式绑定后改尺寸立即生效，无需刷新页面。
const { size } = storeToRefs(useAppStore())
const locale = zhCn

onMounted(() => {
  nextTick(() => {
    // 初始化主题样式
    handleThemeStyle(useSettingsStore().theme)
  })
})
</script>
