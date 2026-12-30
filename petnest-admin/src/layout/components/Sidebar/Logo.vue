<template>
  <div class="sidebar-logo-container">
    <router-link class="sidebar-logo-link" to="/petnest/dashboard">
      <svg class="sidebar-brand-mark" aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round">
        <g fill="currentColor" stroke="none">
          <ellipse cx="3.6" cy="10" rx="2.4" ry="3.2" transform="rotate(-23 3.6 10)"/>
          <ellipse cx="9" cy="5.4" rx="2.5" ry="3.3"/><ellipse cx="15.6" cy="5.4" rx="2.5" ry="3.3"/>
          <ellipse cx="21" cy="10" rx="2.4" ry="3.2" transform="rotate(23 21 10)"/>
          <path d="M5 16Q12 4 19 16C23 25 14 21 12 21S1 25 5 16"/>
        </g>
      </svg>
      <span v-if="!collapse" class="sidebar-brand-text">
        <span class="sidebar-brand-name">PetNest</span>
        <span class="sidebar-brand-sub">宠栖智联 · 门店</span>
      </span>
    </router-link>
  </div>
</template>
<script setup>
defineProps({ collapse: { type: Boolean, required: true } })
</script>
<style scoped>
.sidebar-logo-container {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 64px;
  padding: 0 16px;
  background: var(--pn-brand-600);
}

.sidebar-logo-link {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  color: var(--pn-ink-invert);
  text-decoration: none;
}

.sidebar-brand-mark {
  flex: none;
  width: 32px;
  height: 32px;
  color: var(--pn-ink-invert);
}

.sidebar-brand-text {
  display: grid;
  min-width: 0;
  line-height: 1.2;
}

.sidebar-brand-name {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--pn-ink-invert);
}

.sidebar-brand-sub {
  margin-top: 3px;
  font-size: 11px;
  font-weight: 500;
  letter-spacing: 0.08em;
  color: rgba(248, 246, 239, 0.72);
}
</style>
