import { defineConfig } from 'vite'
import uniModule from '@dcloudio/vite-plugin-uni'

const uni = typeof uniModule === 'function' ? uniModule : uniModule.default

/**
 * 字体说明：站酷庆科黄油体等 H5 专用字体位于 src/h5-assets/fonts/，由 App.vue 内
 * H5 条件编译块的 @import 引入，Vite 管线自动把字体分片处理为 assets/ 下的哈希副本；
 * 微信小程序构建时该 @import 块被编译期剔除，字体不进小程序包。
 * 无需额外静态拷贝插件：整目录拷贝会产生无引用冗余负载。
 */
export default defineConfig({
  plugins: [uni()],
  server: {
    proxy: {
      '/api': { target: 'http://127.0.0.1:8080', changeOrigin: true }
    }
  }
})
