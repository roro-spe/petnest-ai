<template>
  <div class="wscn-http404-container pn-error-page">
    <div class="wscn-http404 pn-error-card pn-card">
      <div class="pn-error-code" aria-hidden="true">404</div>
      <div class="bullshit__oops pn-error-title">
        {{ message }}
      </div>
      <div class="bullshit__headline pn-error-heading">
        页面走丢了
      </div>
      <div class="bullshit__info pn-error-desc">
        对不起，您正在寻找的页面不存在。请检查地址是否正确，或返回工作台继续处理业务。
      </div>
      <router-link to="/petnest/dashboard" class="bullshit__return-home pn-error-action">
        返回工作台
      </router-link>
    </div>
  </div>
</template>

<script setup>
let message = computed(() => {
  return '找不到网页！'
})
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
  padding: 44px 36px 40px;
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
  margin-top: 18px;
  color: var(--pn-ink-900);
  font-size: 24px;
  line-height: 32px;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.pn-error-heading {
  margin-top: 6px;
  color: var(--pn-ink-600);
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
}

.pn-error-desc {
  margin: 12px auto 0;
  max-width: 380px;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 22px;
}

.pn-error-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 44px;
  margin-top: 26px;
  padding: 10px 28px;
  border-radius: var(--pn-radius-control);
  background: var(--pn-brand-600);
  color: #ffffff;
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
  text-decoration: none;
  box-shadow: var(--pn-shadow-card);
  transition: background-color 0.18s, box-shadow 0.18s;
}

.pn-error-action:hover {
  background: var(--pn-brand-700);
  color: #ffffff;
}

.pn-error-action:focus-visible {
  outline: 3px solid var(--pn-brand-600);
  outline-offset: 2px;
  box-shadow: var(--pn-ring);
}

@media (max-width: 560px) {
  .pn-error-card {
    padding: 32px 22px 30px;
  }

  .pn-error-code {
    font-size: 76px;
  }
}
</style>
