# PetNest 主人端（petnest-mini）

基于 uni-app（Vue 3.4 + Vite 5）构建的宠物主人端，支持一套源码编译为 **H5** 与 **微信小程序**。

## 页面与核心能力

共注册 8 个页面（见 [pages.json](src/pages.json)）：

- **首页 / 预订**：宠物建档与切换、实时房位查询与逐夜报价、自助预约、账单明细、模拟收退款、续住申请及离店星级评价。
- **每日照护**：按订单与日期查看员工打卡照片、已发布日报（附当日房位环境摘要 `environmentSummary`）以及严格按实际在住与设备绑定区间交集隔离的房间温湿度趋势。
- **寄养客服**：接入自建 RAG + Spring AI 只读工具流式 SSE 客服，支持库存/本人订单/照护记录与带版本引用的店规问答。
- **消息通知 / 宠物档案 / 我的**：站内通知（含环境告警开启与恢复安心通知）、只读健康与疫苗有效期视图、账号会话与微信小程序订阅配置入口。

## 本地开发与构建

需要 Node.js 22+ 与已启动的后端服务（默认开发代理指向 `http://127.0.0.1:8080`）：

```powershell
npm ci
npm run dev:h5           # 启动 H5 开发服务（默认 http://127.0.0.1:5174）
npm run build:h5         # 构建 H5 产物至 dist/build/h5
npm run build:mp-weixin  # 构建微信小程序产物至 dist/build/mp-weixin
```

微信小程序配置参考 [.env.example](.env.example)，服务封装与平台适配说明见 [foundation-api.md](docs/foundation-api.md)，整体架构见 [项目首页](../README.md)。
