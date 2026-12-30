import { createApp } from 'vue'

// ── Element Plus 按需引入 ────────────────────────────────────────────────
// 组件与 v-loading / v-infinite-scroll 指令由 vite/plugins/components.js 在模板编译期
// 自动注入，样式也随之按需带入，因此这里不再 app.use(ElementPlus)，
// 也不再引 element-plus/dist/index.css（全量 CSS）。
//
// 但函数式调用的四个组件不经过模板解析，样式必须在此显式引入，
// 否则会出现"弹窗/提示能出现但没有样式"的隐性回归：
//   ElMessage      → plugins/modal.js、utils/request.js、utils/staffApi.js、permission.js…
//   ElMessageBox   → plugins/modal.js、utils/request.js、views/petnest/SystemAdmin.vue
//   ElNotification → plugins/modal.js、utils/request.js
//   ElLoading      → plugins/download.js、utils/request.js、layout/components/Settings
import 'element-plus/es/components/message/style/css'
import 'element-plus/es/components/message-box/style/css'
import 'element-plus/es/components/notification/style/css'
import 'element-plus/es/components/loading/style/css'

import '@/assets/styles/index.scss' // global css

import '@/assets/styles/petnest-theme.scss' // PetNest design tokens & component overrides

import App from './App'
import store from './store'
import router from './router'
import directive from './directive' // directive

// 注册指令
import plugins from './plugins' // plugins
import { download } from '@/utils/request'

// svg图标
import 'virtual:svg-icons-register'
import SvgIcon from '@/components/SvgIcon'

import './permission' // permission control

import { useDict } from '@/utils/dict'
import { parseTime, resetForm, addDateRange, handleTree, selectDictLabel, selectDictLabels } from '@/utils/ruoyi'

const app = createApp(App)

// 全局方法挂载
app.config.globalProperties.useDict = useDict
app.config.globalProperties.download = download
app.config.globalProperties.parseTime = parseTime
app.config.globalProperties.resetForm = resetForm
app.config.globalProperties.handleTree = handleTree
app.config.globalProperties.addDateRange = addDateRange
app.config.globalProperties.selectDictLabel = selectDictLabel
app.config.globalProperties.selectDictLabels = selectDictLabels

// 全局组件挂载（PetNest 自有组件见 components/petnest，由各业务页按需引入）
// Element Plus 的语言与组件尺寸改由 App.vue 的 el-config-provider 承接。
app.use(router)
app.use(store)
app.use(plugins)
app.component('svg-icon', SvgIcon)

directive(app)

app.mount('#app')
