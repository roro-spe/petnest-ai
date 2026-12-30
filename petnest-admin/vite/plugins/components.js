import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

/**
 * Element Plus 按需引入。
 *
 * 模板里出现的 <el-xxx> 组件、v-loading / v-infinite-scroll 指令，构建时由本插件
 * 自动注入 import 与对应组件样式，因此不再需要 main.js 里的 app.use(ElementPlus)
 * 和 element-plus/dist/index.css（全量 CSS 324KB）。
 *
 * 注意（D-1 教训同类）：
 * 1. 函数式调用的 ElMessage / ElMessageBox / ElNotification / ElLoading 不经过模板解析，
 *    样式必须在 main.js 显式引入，见 main.js 顶部注释。
 * 2. dirs 置空：PetNest 自有组件（components/petnest）一律在业务页显式 import，
 *    不参与全局自动注册，避免与显式 import 重名打架。
 */
export default function createComponents() {
  return Components({
    // 不扫描 src/components 做全局注册，仅使用 resolver
    dirs: [],
    // 本项目无 TS，不生成 d.ts
    dts: false,
    resolvers: [
      // importStyle: 'css' —— 直接引 theme-chalk 的成品 css，不要求使用方安装 sass 变量体系
      ElementPlusResolver({ importStyle: 'css' })
    ]
  })
}
