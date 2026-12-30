<script>
import { session } from './services/session.js'
import { store, persistLocal, clearLocal, readLocal } from './services/store.js'

let unreadTimer = null

async function refreshUnread() {
  if (!store.owner) return
  try {
    const r = await session.authenticatedRequest('/owner/notifications/unread-count')
    if (r.statusCode === 200 && store.owner) {
      const count = Number(r.data && r.data.unread)
      store.unread = Number.isFinite(count) && count > 0 ? count : 0
    }
  } catch {
    /* 轮询失败静默忽略 */
  }
}

async function bootstrap() {
  const local = readLocal()
  if (local.token) {
    try {
      const r = await session.authenticatedRequest('/auth/me', { skipAuthRedirect: true })
      if (r.statusCode === 200) persistLocal(local.token, r.data)
      else clearLocal()
    } catch {
      clearLocal()
    }
  }
  store.authReady = true
  if (store.owner) {
    refreshUnread()
    unreadTimer = setInterval(refreshUnread, 30000)
  }
}

export default {
  onLaunch() {
    bootstrap()
  },
  onShow() {
    if (store.owner && !unreadTimer) {
      refreshUnread()
      unreadTimer = setInterval(refreshUnread, 30000)
    }
  },
  onHide() {
    if (unreadTimer) { clearInterval(unreadTimer); unreadTimer = null }
  }
}
</script>

<style>
/* #ifdef H5 */
@import url('./h5-assets/fonts/pn/fonts.css');
/* #endif */

/* PetNest AI · 主人端全局设计令牌（票根与台账 v1，与门店工作台同一品牌体系，rpx 适配 390px） */
page {
  /* ---- 纸面 Paper ---- */
  --pn-paper: #f8eee3;
  --pn-surface: #ffffff;
  --pn-surface-soft: #fffaf4;
  --pn-surface-muted: #e7e3d6;
  --pn-bg-page: #faf6ef;

  /* ---- 墨 Ink ---- */
  --pn-ink-900: #30271f;
  --pn-ink-600: #605449;
  --pn-ink-500: #68594b;
  --pn-ink-400: #756355;
  --pn-ink-invert: #fffaf4;

  /* ---- 线 Line ---- */
  --pn-line-soft: #e5dacf;
  --pn-line-faint: #e4e1d5;
  --pn-line-control: #9c8977;

  /* ---- 品牌 Brand · 陶土 ---- */
  --pn-brand-900: #552812;
  --pn-brand-700: #793116;
  --pn-brand-600: #94401e;
  --pn-brand-500: #ad5027;
  --pn-brand-100: #fbdcc4;
  --pn-brand-50: #fff0e3;

  /* ---- 点缀 Accent · 号牌黄 ---- */
  --pn-accent: #f4a93c;
  --pn-accent-soft: #fce7bf;
  --pn-warm-accent: #f4a93c;
  --pn-warm: #f4a93c;

  /* ---- 功能色 Functional ---- */
  --pn-success: #1c7a4e;
  --pn-success-deep: #16603d;
  --pn-success-bg: #dff2e6;
  --pn-warning: #8a4b0b;
  --pn-warning-icon: #b26a12;
  --pn-warning-bg: #fce7bf;
  --pn-danger: #b8341f;
  --pn-danger-fill: #c93b2a;
  --pn-danger-deep: #8f2417;
  --pn-danger-bg: #fbe5df;
  --pn-info: #44508f;
  --pn-info-bg: #e8eaf7;

  /* ---- 形状与层次 ---- */
  --pn-radius-ticket: 10px;
  --pn-radius-card: 18px;
  --pn-radius-control: 12px;
  --pn-shadow-card: 0 3px 10px rgba(103, 58, 24, .08);
  --pn-shadow-pop: 0 18px 48px rgba(21, 26, 45, 0.16);
  --pn-ring: 0 0 0 3px rgba(148, 64, 30, 0.22);
  --pn-ring-accent: 0 0 0 3px rgba(244, 169, 60, 0.6);

  /* ---- 字体 Typography ---- */
  --pn-font-display: 'ZCOOL QingKe HuangYou', 'PingFang SC', 'HarmonyOS Sans SC', 'Microsoft YaHei', sans-serif;
  --pn-font-text: 'Noto Sans SC', 'MiSans', 'HarmonyOS Sans SC', 'PingFang SC', 'Microsoft YaHei', sans-serif;
  --pn-font-mono: 'JetBrains Mono', 'IBM Plex Mono', Consolas, 'Courier New', monospace;

  background: var(--pn-paper);
  color: var(--pn-ink-900);
  font-family: var(--pn-font-text);
  font-size: 16px;
  line-height: 1.55;
}

/* ================= 签名构件（两端通用） ================= */
/* 票根裁切线：一条打孔虚线 + 两端半圆缺口 */
.pn-perf {
  position: relative;
  border: 0;
  border-top: 1px dashed var(--pn-line-soft);
  margin: 0;
}
.pn-perf::before,
.pn-perf::after {
  content: '';
  position: absolute;
  top: -8px;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--pn-paper);
}
.pn-perf::before { left: -8px; }
.pn-perf::after { right: -8px; }

/* 橡皮章：双线圆章 + 等宽英文小字 */
.pn-stamp {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4rpx 18rpx;
  border: 1.5px solid currentColor;
  border-radius: 999rpx;
  box-shadow: inset 0 0 0 1.5px #fff, inset 0 0 0 2.5px currentColor;
  font: 600 22rpx/1.2 var(--pn-font-mono);
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
}
.pn-stamp--indigo { color: var(--pn-brand-600); }
.pn-stamp--stamp { color: var(--pn-danger-fill); }
.pn-stamp--sun { color: var(--pn-warning); }

/* 台账页：一张几乎不浮起的纸 */
.pn-sheet {
  background: var(--pn-surface);
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  box-shadow: var(--pn-shadow-card);
}

/* 等宽编号：房位、日期、温度、订单号 */
.pn-code {
  font-family: var(--pn-font-mono);
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.02em;
}

/* 标签眉：等宽小字全大写，用于分区眉题 */
.pn-eyebrow {
  font: 500 22rpx/1.4 var(--pn-font-mono);
  letter-spacing: 0.12em;
  text-transform: uppercase;
  color: var(--pn-ink-500);
}

/* ================= 全局业务类 ================= */
.app-panel {
  padding: 28rpx;
  box-sizing: border-box;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface);
  box-shadow: var(--pn-shadow-card);
}

.app-panel + .app-panel {
  margin-top: 20rpx;
}

/* 旧版 section 透明容器兼容修饰（新页面不再使用） */
.app-panel.owner-section {
  background: transparent;
  padding: 0;
  border: none;
  box-shadow: none;
}

.app-heading {
  margin: 0 0 20rpx;
  color: var(--pn-ink-900);
  font-size: 20px;
  font-weight: 700;
  line-height: 26px;
  letter-spacing: -0.01em;
}

.app-subheading {
  margin: 24rpx 0 12rpx;
  color: var(--pn-ink-900);
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
}

.field-label {
  display: block;
  margin-bottom: 6px;
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
}

.app-field {
  display: block;
  width: 100%;
  min-width: 0;
  min-height: 48px;
  box-sizing: border-box;
  padding: 11px 12px;
  border: 1px solid var(--pn-line-control);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface);
  color: var(--pn-ink-900);
  font: inherit;
  font-size: 16px;
  line-height: 1.45;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.app-field::placeholder {
  color: var(--pn-ink-500);
}

.app-field:focus,
.app-field:focus-within {
  border-color: var(--pn-brand-600);
  box-shadow: var(--pn-ring);
  outline: 2px solid var(--pn-brand-600);
  outline-offset: 2px;
}

.app-action {
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 0;
  min-height: 44px;
  margin: 0;
  padding: 16rpx 24rpx;
  box-sizing: border-box;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface);
  color: var(--pn-brand-600);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.35;
  text-align: center;
  white-space: normal;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.app-action::after {
  border: 0;
}

.app-action:active {
  background: var(--pn-brand-50);
}

.app-action.primary-action {
  border-color: var(--pn-brand-600);
  border-radius: var(--pn-radius-control);
  background: var(--pn-brand-600);
  color: var(--pn-ink-invert);
  box-shadow: var(--pn-shadow-card);
}

.app-action.primary-action:active {
  background: var(--pn-brand-700);
}

.app-action[disabled] {
  border-color: var(--pn-line-control);
  background: var(--pn-surface-muted);
  color: var(--pn-ink-600);
  box-shadow: none;
}

button[disabled].primary-action {
  color: #655d54;
  background: #ede8e0;
  border-color: #ded6cc;
}

.app-feedback {
  margin: 18rpx 0;
  padding: 18rpx 22rpx;
  border: 1px solid var(--pn-accent-soft);
  border-left: 4px solid var(--pn-warning-icon);
  border-radius: var(--pn-radius-control);
  background: var(--pn-warning-bg);
  color: var(--pn-warning);
  font-size: 14px;
  line-height: 21px;
  overflow-wrap: anywhere;
}

.app-empty {
  padding: 40rpx 24rpx;
  border: 1px dashed var(--pn-line-soft);
  border-radius: var(--pn-radius-ticket);
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  text-align: center;
  font-size: 14px;
  line-height: 21px;
}

.app-tag {
  display: inline-flex;
  align-items: center;
  gap: 8rpx;
  padding: 4rpx 16rpx;
  border-radius: 999rpx;
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
}

.app-tag::before {
  content: '';
  width: 10rpx;
  height: 10rpx;
  border-radius: 50%;
  background: currentColor;
}

.app-tag[data-tone='success'] {
  background: var(--pn-success-bg);
  color: var(--pn-success);
}

.app-tag[data-tone='warning'] {
  background: var(--pn-warning-bg);
  color: var(--pn-warning);
}

.app-tag[data-tone='danger'] {
  background: var(--pn-danger-bg);
  color: var(--pn-danger);
}

.app-tag[data-tone='info'] {
  background: var(--pn-info-bg);
  color: var(--pn-info);
}

.app-link {
  padding: 8rpx 4rpx;
  border: 0;
  background: transparent;
  color: var(--pn-brand-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
}

.app-link::after {
  border: 0;
}

.app-divider {
  height: 1px;
  margin: 24rpx 0;
  background: var(--pn-line-faint);
}

page,
view,
text,
button,
input,
textarea,
picker {
  box-sizing: border-box;
}

/* 克制的动效：入场上浮一次 / 印章落下一次；用户关闭动效时全部关闭 */
@keyframes pn-rise {
  from { transform: translateY(8rpx); opacity: 0; }
  to { transform: translateY(0); opacity: 1; }
}
@keyframes pn-stamp-in {
  from { transform: scale(1.15); opacity: 0; }
  to { transform: scale(1); opacity: 1; }
}

@media (prefers-reduced-motion: reduce) {
  .pn-rise,
  .pn-stamp-in {
    animation: none !important;
  }
}
.nest-heading {
  text-align:center; color:#853819; font:700 28px/1.4 KaiTi,STKaiti,serif; letter-spacing:2px;
}
.nest-heading::before,.nest-heading::after { content:'❧'; color:#c7946d; display:inline-block; margin:0 10rpx; font-size:20px; }
.nest-heading::after { transform:scaleX(-1); }
.nest-heading text { background:linear-gradient(transparent 82%, #edc49180 82%); }
</style>
