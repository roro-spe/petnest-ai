<script setup>
import { petAvatar } from '@/utils/petAvatar'
import { ref, watch } from 'vue'
import PetHealthPanel from './PetHealthPanel.vue'
import staffApi, { idempotencyKey } from '@/utils/staffApi'
const props = defineProps({ owner: Object, token: String })
const pets = ref([]), error = ref(''), busy = ref(false), editing = ref(null), form = ref({}), loaded = ref(false), latest = ref(null), detail = ref(null), page = ref(1), total = ref(0), duplicate = ref(false)
const healthPetId = ref(null)
let createKey = null
function openHealth(pet) {
  detail.value = pet
  healthPetId.value = pet.id
}
function reset() { editing.value = null; latest.value = null; error.value = ''; form.value = { name: '', species: '', breed: '', weightKg: null, habits: '', restrictions: '', notes: '', birthday: '' }; createKey = idempotencyKey() }
async function load() {
  try {
    const data = await staffApi.get('/staff/pets', { params: { ownerId: props.owner.id, page: page.value, size: 20 } })
    pets.value = data.items; total.value = data.total; loaded.value = true
  } catch (e) { loaded.value = false; error.value = e.message || '无法加载宠物档案' }
}
function edit(p) { editing.value = p.id; latest.value = null; form.value = { ...p } }
async function save() {
  if (busy.value) return
  busy.value = true; error.value = ''
  try {
    const payload = { ...form.value, weightKg: form.value.weightKg || null, birthday: form.value.birthday || null, ...(editing.value ? {} : { ownerId: props.owner.id }) }
    if (editing.value) await staffApi.patch('/staff/pets/' + editing.value, payload)
    else await staffApi.post('/staff/pets', payload, { idempotencyKey: createKey })
    reset(); await load()
  } catch (e) {
    if (e.status === 409) {
      if (editing.value) {
        latest.value = (e.raw && e.raw.current) || null
        error.value = '档案已变化，请核对最新记录后重新选择编辑；当前输入已保留。'
      } else {
        error.value = '创建请求与之前提交的内容不同，请点击新建重新开始。'
      }
      return
    }
    error.value = e.status === 422 ? '请检查填写的档案信息' : (e.message || '保存失败，请重试')
  } finally { busy.value = false }
}
let nameCheck = 0
watch(() => editing.value ? '' : (form.value.name || '').trim(), async name => {
  const current = ++nameCheck; duplicate.value = false
  if (!name || name.length > 64) return
  try {
    const data = await staffApi.get('/staff/pets', { params: { ownerId: props.owner.id, size: 1, name } })
    if (current === nameCheck) duplicate.value = data.total > 0
  } catch (e) { if (current === nameCheck) error.value = e.message || '同名检查暂不可用，请稍后重试' }
})
reset(); load()
</script>
<template>
  <section class="staff-pets">
    <div class="pets-toolbar pn-card-head">
      <h3 class="pn-card-title pets-title">{{ owner.displayName }}的宠物</h3>
      <el-button class="pets-refresh" @click="load">刷新档案</el-button>
    </div>

    <p v-if="error" role="alert" class="pn-alert pets-alert" data-tone="danger">{{ error }}</p>

    <div class="pn-card pets-list-card">
      <p v-if="loaded && !pets.length" class="pn-empty"><span>暂无宠物档案</span></p>
      <div v-if="!loaded" class="pets-reload">
        <el-button @click="load">重新加载</el-button>
      </div>
      <ul class="pets-list">
        <li v-for="pet in pets" :key="pet.id" class="pet-row">
          <div class="pet-row-main">
            <img v-if="petAvatar(pet)" class="pn-pet-thumb" :src="petAvatar(pet)" alt="" />
            <strong class="pet-row-name">{{ pet.name }}</strong>
            <span class="pill pill-info">{{ pet.breed || ({ DOG: '狗狗', CAT: '猫咪' })[pet.species] || pet.species }}</span>
            <span v-if="pet.weightKg">{{ pet.weightKg }} kg</span>
            <span class="pet-row-id pn-num">编号 {{ pet.id }}</span>
          </div>
          <div class="pet-row-actions">
            <el-button link @click="detail = pet">查看详情</el-button>
            <el-button link @click="openHealth(pet)">健康档案</el-button>
            <el-button link @click="edit(pet)">编辑</el-button>
          </div>
        </li>
      </ul>
    </div>

    <div v-if="detail" class="pn-card pet-detail-card">
      <div class="pn-card-head pet-detail-head">
        <h4 class="pn-card-title">宠物详情 · 编号 {{ detail.id }}</h4>
      </div>
      <div class="pet-detail-body">
        <p class="pet-detail-line">{{ detail.name }} · {{ ({ DOG: '狗狗', CAT: '猫咪' })[detail.species] || detail.species }} · {{ detail.breed || '未填写品种' }} · {{ detail.weightKg ?? '未填写体重' }} kg</p>
        <p class="pet-detail-line">生日：{{ detail.birthday || '未填写' }}</p>
        <p class="pet-detail-line">习惯：{{ detail.habits || '未填写' }}；禁忌：{{ detail.restrictions || '未填写' }}；备注：{{ detail.notes || '未填写' }}</p>
      </div>
      <div class="pet-card-actions">
        <el-button @click="edit(detail); detail = null">编辑</el-button>
        <el-button @click="detail = null">关闭</el-button>
      </div>
    </div>

    <PetHealthPanel v-if="healthPetId" :key="healthPetId" :token="token" :pet-id="healthPetId" class="pet-health-card" data-testid="staff-health-card" />

    <div class="pets-pager">
      <el-button v-if="page > 1" @click="page--; load()">上一页</el-button>
      <el-button v-if="page * 20 < total" @click="page++; load()">下一页</el-button>
    </div>

    <div class="pn-card pet-form-card">
      <div class="pn-card-head pet-form-head">
        <h4 class="pn-card-title">{{ editing ? '编辑档案' : '代建档案' }}</h4>
      </div>
      <p v-if="!editing && form.name && duplicate" class="pn-alert pets-alert" data-tone="warning">已有同名宠物，请核对是否重复；确认后仍可创建。</p>
      <div v-if="latest" class="pn-alert pet-latest" data-tone="warning">
        <p>最新记录（版本 {{ latest.version }}）：</p>
        <p>{{ latest.name }} · {{ latest.species }} · {{ latest.breed }} · {{ latest.weightKg }} kg</p>
        <p>生日：{{ latest.birthday || '未填写' }}</p>
        <p>习惯：{{ latest.habits }}；禁忌：{{ latest.restrictions }}；备注：{{ latest.notes }}</p>
        <el-button @click="edit(latest)">使用最新记录编辑</el-button>
      </div>
      <form class="pet-form pn-form-grid" @submit.prevent="save">
        <div class="pn-field">
          <label for="staff-pet-name">名字</label>
          <el-input id="staff-pet-name" v-model="form.name" maxlength="64" required />
        </div>
        <div class="pn-field">
          <label for="staff-pet-species">物种</label>
          <el-input id="staff-pet-species" v-model="form.species" maxlength="32" required placeholder="例如 DOG 或 CAT" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-breed">品种</label>
          <el-input id="staff-pet-breed" v-model="form.breed" maxlength="64" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-weight">体重（kg）</label>
          <el-input id="staff-pet-weight" v-model="form.weightKg" type="number" min="0.01" max="9999.99" step="0.01" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-birthday">生日</label>
          <el-input id="staff-pet-birthday" v-model="form.birthday" type="date" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-habits">习惯</label>
          <el-input id="staff-pet-habits" v-model="form.habits" maxlength="500" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-restrictions">禁忌</label>
          <el-input id="staff-pet-restrictions" v-model="form.restrictions" maxlength="500" />
        </div>
        <div class="pn-field">
          <label for="staff-pet-notes">备注</label>
          <el-input id="staff-pet-notes" v-model="form.notes" maxlength="500" />
        </div>
        <div class="pet-form-actions">
          <el-button type="primary" native-type="submit" :loading="busy">保存</el-button>
          <el-button @click="reset">新建</el-button>
        </div>
      </form>
    </div>
  </section>
</template>

<style scoped>
.staff-pets {
  display: grid;
  gap: 14px;
  min-width: 0;
  margin-top: 22px;
  padding-top: 20px;
  border-top: 1px solid var(--pn-line-soft);
  color: var(--pn-ink-900);
}

.pets-toolbar {
  margin-bottom: 0;
}

.pets-title {
  margin: 0;
  color: var(--pn-ink-900);
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
}

.pets-refresh {
  flex: none;
  min-height: 36px;
}

.pets-alert {
  margin: 0;
}

.staff-pets .pn-card {
  min-width: 0;
  padding: 20px;
}

/* ---------- 宠物列表 ---------- */
.pets-list-card {
  display: grid;
  gap: 10px;
}

.pets-reload {
  display: flex;
  justify-content: flex-start;
}

.pets-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 10px;
}

.pet-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 14px;
  padding: 12px 14px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
  transition: border-color 0.18s ease, background-color 0.18s ease;
}

.pet-row:hover {
  border-color: var(--pn-brand-100);
  background: var(--pn-brand-50);
}

.pet-row-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  min-width: 0;
}

.pet-row-name {
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.pet-row-id {
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 20px;
}

.pet-row-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  flex: none;
}

.pet-row-actions .el-button + .el-button {
  margin-left: 0;
}

/* ---------- 宠物详情 ---------- */
.pet-detail-card {
  display: grid;
  gap: 12px;
}

.pet-detail-head {
  margin-bottom: 0;
}

.pet-detail-body {
  display: grid;
  gap: 6px;
}

.pet-detail-line {
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 22px;
  overflow-wrap: anywhere;
}

.pet-detail-body .pet-detail-line:first-child {
  color: var(--pn-ink-900);
  font-weight: 600;
}

.pet-card-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: flex-end;
}

.pet-card-actions .el-button + .el-button {
  margin-left: 0;
}

/* ---------- 分页 ---------- */
.pets-pager {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.pets-pager:empty {
  display: none;
}

.pets-pager .el-button + .el-button {
  margin-left: 0;
}

/* ---------- 代建 / 编辑档案 ---------- */
.pet-form-card {
  display: grid;
  gap: 14px;
}

.pet-form-head {
  margin-bottom: 0;
}

.pet-form .pn-field > label {
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 20px;
  font-weight: 600;
}

.pet-form .pn-field :deep(.el-input) {
  width: 100%;
}

.pet-form .pn-field :deep(.el-input__inner) {
  font-weight: 400;
}

.pet-latest {
  display: grid;
  gap: 6px;
  justify-items: start;
  margin: 0;
}

.pet-latest p {
  margin: 0;
  color: inherit;
  font-size: 14px;
  line-height: 20px;
  overflow-wrap: anywhere;
}

.pet-latest .el-button {
  margin-top: 4px;
}

.pet-form-actions {
  grid-column: 1 / -1;
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 4px;
}

.pet-form-actions .el-button + .el-button {
  margin-left: 0;
}

@media (max-width: 760px) {
  .staff-pets .pn-card {
    padding: 16px;
  }

  .pet-card-actions,
  .pet-form-actions {
    justify-content: flex-start;
  }
}
</style>
