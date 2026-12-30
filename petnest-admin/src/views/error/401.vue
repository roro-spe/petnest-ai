<template>
  <div class="errPage-container pn-error-page">
    <div class="pn-error-card pn-card">
      <div class="pn-error-code" aria-hidden="true">401</div>
      <h1 class="pn-error-title">当前账号没有此页面的访问权限</h1>
      <p class="pn-error-desc">您可以返回工作台，或联系店长核对账号权限。</p>
      <div class="pn-error-actions">
        <router-link to="/login" class="pn-error-action">重新登录</router-link>
        <button type="button" class="pn-error-secondary pan-back-btn" @click="back">返回</button>
      </div>
      <router-link to="/" class="pn-error-home">回首页</router-link>
    </div>
  </div>
</template>

<script setup>
import errImage from "@/assets/401_images/401.gif";

let { proxy } = getCurrentInstance();

const errGif = ref(errImage + "?" + +new Date());

function back() {
  if (proxy.$route.query.noGoBack) {
    proxy.$router.push({ path: "/" });
  } else {
    proxy.$router.go(-1);
  }
}
</script>

<style lang="scss" scoped>
.pn-error-page {
  display: grid;
  place-items: center;
  min-height: 100vh;
  box-sizing: border-box;
  padding: 32px 20px;
  background: var(--pn-paper);
  color: var(--pn-ink-900);
}

.pn-error-card {
  width: min(520px, 100%);
  padding: 44px 36px 36px;
  text-align: center;
  box-sizing: border-box;
}

.pn-error-code {
  color: var(--pn-brand-600);
  font-size: 96px;
  line-height: 1;
  font-weight: 800;
  letter-spacing: -0.04em;
  font-variant-numeric: tabular-nums;
}

.pn-error-title {
  margin: 18px 0 0;
  color: var(--pn-ink-900);
  font-size: 24px;
  line-height: 32px;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.pn-error-desc {
  margin: 12px auto 0;
  max-width: 380px;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 22px;
}

.pn-error-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 26px;
}

.pn-error-action,
.pn-error-secondary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  margin: 0;
  padding: 10px 28px;
  border-radius: var(--pn-radius-control);
  font-family: inherit;
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
  text-decoration: none;
  cursor: pointer;
  transition: background-color 0.18s, border-color 0.18s, color 0.18s, box-shadow 0.18s;
}

.pn-error-action {
  background: var(--pn-brand-600);
  color: #ffffff;
  box-shadow: var(--pn-shadow-card);
}

.pn-error-action:hover {
  background: var(--pn-brand-700);
  color: #ffffff;
}

.pn-error-secondary {
  border: 1px solid var(--pn-line-control);
  background: #ffffff;
  color: var(--pn-brand-600);
}

.pn-error-secondary:hover {
  border-color: var(--pn-brand-600);
  background: var(--pn-brand-50);
  color: var(--pn-brand-700);
}

.pn-error-action:focus-visible,
.pn-error-secondary:focus-visible,
.pn-error-home:focus-visible {
  outline: 3px solid var(--pn-brand-600);
  outline-offset: 2px;
  box-shadow: var(--pn-ring);
}

.pn-error-home {
  display: inline-block;
  margin-top: 18px;
  padding: 4px 8px;
  border-radius: 6px;
  color: var(--pn-brand-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
  text-decoration: none;
}

.pn-error-home:hover {
  color: var(--pn-brand-700);
  text-decoration: underline;
}

@media (max-width: 560px) {
  .pn-error-card {
    padding: 32px 22px 28px;
  }

  .pn-error-code {
    font-size: 76px;
  }
}
</style>
