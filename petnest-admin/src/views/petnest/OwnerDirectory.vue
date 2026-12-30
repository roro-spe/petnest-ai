<script setup>
import { ref } from 'vue'
import StaffPets from './StaffPets.vue'
import staffApi from '@/utils/staffApi'

const props = defineProps({ token: { type: String, required: true }, canManagePets: Boolean })
const selected = ref(null)
const keyword = ref('')
const searched = ref('')
const results = ref(null)
const loading = ref(false)
const error = ref('')

async function search(page = 1, term = keyword.value.trim()) {
  if (loading.value) return
  if (term.length < 2 || term.length > 64) {
    error.value = '请输入 2 至 64 个字符'
    return
  }
  loading.value = true
  error.value = ''
  try {
    results.value = await staffApi.get('/staff/owners', {
      params: { keyword: term, page, size: 20 }
    })
    selected.value = null
    searched.value = term
  } catch (cause) {
    results.value = null
    error.value = cause.message || '无法查询主人，请重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <section aria-labelledby="owner-directory-heading" class="directory pn-card">
    <header class="pn-page-head directory-head">
      <div>
        <h3 id="owner-directory-heading" class="pn-page-title">客户档案</h3>
        <p class="pn-page-desc">查询主人信息，查看名下宠物与健康记录。</p>
      </div>
    </header>
    <form class="directory-search" @submit.prevent="search()">
      <div class="search-row">
        <div class="pn-field search-field">
          <label for="owner-keyword">主人姓名或完整账号</label>
          <el-input id="owner-keyword" placeholder="请输入至少两个字符" v-model="keyword" :maxlength="64" />
        </div>
        <el-button native-type="submit" type="primary" :loading="loading">搜索主人</el-button>
      </div>
    </form>
    <p v-if="error" role="alert" class="pn-alert search-alert" data-tone="danger">{{ error }}</p>
    <template v-if="results">
      <p v-if="!results.items.length" class="directory-empty pn-empty">未找到匹配的主人</p>
      <ul v-else class="owner-list">
        <li v-for="item in results.items" :key="item.id" class="owner-row">
          <div class="owner-main">
            <span class="pn-initial">{{ item.displayName?.slice(0, 1) }}</span>
            <strong class="owner-name">{{ item.displayName }}</strong>
            <span class="owner-id">编号 {{ item.id }}</span>
          </div>
          <el-button v-if="canManagePets" link class="owner-action" @click="selected = item">宠物档案</el-button>
        </li>
      </ul>
      <div v-if="results.total > results.size" class="directory-pages">
        <el-button :disabled="loading || results.page <= 1" @click="search(results.page - 1, searched)">上一页</el-button>
        <span class="page-info">第 {{ results.page }} 页</span>
        <el-button :disabled="loading || results.page * results.size >= results.total" @click="search(results.page + 1, searched)">下一页</el-button>
      </div>
    </template>
    <StaffPets v-if="selected && canManagePets" :key="selected.id" :owner="selected" :token="token" />
  </section>
</template>

<style scoped>
.directory { margin: 0; min-width: 0; }
.directory-head { margin-bottom: 18px; }
@media (min-width: 860px) {
  .directory .directory-head { padding-block: 26px; background: #fff5e9 url('/nest/family.jpg') no-repeat right 24px center / auto 100%; background-blend-mode: multiply; }
}
.directory-head .pn-page-title { margin: 0; color: var(--pn-ink-900); font-size: 24px; line-height: 32px; font-weight: 700; letter-spacing: -0.015em; }
.directory .pn-page-desc { margin-top: 6px; }
.directory-search { margin: 0; }
.search-row { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 10px 12px; }
.search-field { flex: 0 1 280px; width: 280px; max-width: 100%; margin: 0; }
.search-field > label { margin: 0; color: var(--pn-ink-600); font-size: 14px; line-height: 20px; font-weight: 600; }
.search-field .el-input { width: 100%; }
.search-row .el-button { min-height: 44px; margin-left: 0; }
.search-alert { margin-top: 14px; }
.directory-empty { margin-top: 16px; font-size: 14px; }
.owner-list { list-style: none; margin: 16px 0 0; padding: 0; display: grid; gap: 8px; }
.owner-row { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 16px; min-height: 52px; margin: 0; padding: 10px 16px; border: 1px solid var(--pn-line-soft); border-radius: var(--pn-radius-card); background: #ffffff; transition: background-color 0.16s, border-color 0.16s; }
.owner-row:hover { background: var(--pn-brand-50); border-color: var(--pn-brand-100); }
.owner-main { display: flex; align-items: center; flex-wrap: wrap; gap: 4px 10px; min-width: 0; }
.owner-name { color: var(--pn-ink-900); font-size: 14px; font-weight: 600; }
.owner-id { color: var(--pn-ink-600); font-size: 14px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.owner-row .el-button { min-height: 32px; margin-left: 0; }
.directory-pages { display: flex; align-items: center; justify-content: center; gap: 12px; margin-top: 20px; padding-top: 16px; border-top: 1px solid var(--pn-line-faint); }
.directory-pages .el-button + .el-button { margin-left: 0; }
.page-info { color: var(--pn-ink-600); font-size: 14px; font-variant-numeric: tabular-nums; }

@media (max-width: 640px) {
  .directory { padding: 16px; }
  .search-field { flex: 1 1 100%; width: 100%; }
  .search-row .el-button { width: 100%; }
  .owner-row { padding: 10px 12px; }
}
</style>

