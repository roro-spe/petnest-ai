<script setup>
import useUserStore from '@/store/modules/user'
const user = useUserStore()
const labels = {
  'staff:dashboard:view': '查看门店工作台', 'staff:order:manage': '管理预订订单', 'staff:owner:lookup': '查询客户',
  'staff:pet:manage': '查看与维护宠物档案', 'staff:inventory:manage': '管理房位与价格', 'staff:care:manage': '查看照护任务',
  'staff:report:publish': '复核与发布日报', 'staff:iot:manage': '查看设备与告警', 'staff:ai:assess': '寄养评估',
  'staff:knowledge:manage': '维护知识库', 'staff:system:manage': '管理员工与权限'
}
const capabilities = computed(() => user.permissions.map(key => labels[key]).filter(Boolean))
</script>
<template>
  <div class="profile-page">
    <div class="pn-page-head">
      <img v-if="user.avatar" :src="user.avatar" class="account-avatar" alt="" />
      <div>
        <h1 class="pn-page-title">当前账号</h1>
        <p class="pn-page-desc">当前登录员工的身份信息，权限由岗位决定。</p>
      </div>
    </div>
    <section class="pn-card">
      <dl class="profile-list">
        <div><dt>员工姓名</dt><dd>{{ user.name }}</dd></div>
        <div><dt>登录账号</dt><dd>{{ user.username }}</dd></div>
        <div><dt>账号编号</dt><dd class="pn-num">{{ user.id }}</dd></div>
        <div><dt>当前岗位</dt><dd>门店员工</dd></div>
        <div><dt>账号授权摘要</dt><dd>{{ capabilities.join('、') || '暂无可展示的权限' }}</dd></div>
      </dl>
    </section>
  </div>
</template>
<style scoped>
.profile-page { max-width: 760px; }
.profile-page .pn-page-head { align-items: center; justify-content: flex-start; }
.account-avatar { width: 68px; height: 68px; border: 3px solid white; border-radius: 50%; object-fit: cover; }
.profile-list { display: grid; gap: 0; margin: 0; }
.profile-list > div { display: grid; grid-template-columns: min(30%, 120px) minmax(0, 1fr); gap: 16px; padding: 14px 0; border-bottom: 1px solid var(--pn-line-faint); }
.profile-list > div:last-child { border-bottom: 0; }
.profile-list dt { color: var(--pn-ink-600); font-size: 14px; font-weight: 600; }
.profile-list dd { margin: 0; color: var(--pn-ink-900); font-size: 16px; overflow-wrap: anywhere; }
</style>
