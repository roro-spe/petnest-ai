<script setup>
import { ref, watch } from 'vue'
import staffApi from '@/utils/staffApi'
const props = defineProps({ token: String })
const types = [{id:'room-types',label:'房型'}, {id:'rooms',label:'房间'}, {id:'slots',label:'房位'}, {id:'services',label:'服务项目'}]
// 旧响应没有 salesEnabled 时回退房位自身开关；空值合并，不用逻辑或覆盖 false。
const slotOn = item => item.salesEnabled ?? item.enabled
const type = ref('room-types'), items = ref([]), form = ref({}), editing = ref(false), error = ref(''), busy = ref(false)
const roomTypes = ref([]), rooms = ref([]), refLoading = ref(false), refError = ref('')
function reset() { editing.value = false; form.value = {code:'', name:'', species:'', active:true, enabled:true, roomTypeId:'', roomId:'', description:''} }
async function load() {
  error.value = ''
  try { items.value = await staffApi.get('/staff/inventory/' + type.value) } catch(e) { items.value=[]; error.value = e.message || '加载失败，请重试' }
}
async function loadRefs() {
  refLoading.value = true; refError.value = ''
  try {
    const [rtData, rmData] = await Promise.all([
      staffApi.get('/staff/inventory/room-types'),
      staffApi.get('/staff/inventory/rooms')
    ])
    roomTypes.value = Array.isArray(rtData) ? rtData : []
    rooms.value = Array.isArray(rmData) ? rmData : []
  } catch(e) { refError.value = '房型/房间列表加载失败，可稍后重试；不影响保存。' } finally { refLoading.value = false }
}
function refLabel(r) { return (r.name || r.code) + '（' + r.code + '）' }
function refValue(id) { return String(id) }
function edit(item) { editing.value = true; form.value = {...item, species: (item.species || []).join(', ')}; error.value='' }
async function save() {
  if (busy.value) return
  busy.value=true; error.value=''
  const f=form.value
  const body = {code:f.code, ...(type.value === 'room-types' ? {name:f.name,active:f.active,species:f.species.split(/[,，]/).map(s=>s.trim()).filter(Boolean)} : type.value === 'rooms' ? {name:f.name,active:f.active,roomTypeId:String(f.roomTypeId)} : type.value === 'slots' ? {enabled:f.enabled,roomId:String(f.roomId),...(editing.value ? {version:f.version} : {})} : {name:f.name,active:f.active,description:f.description})}
  try {
    const path = '/staff/inventory/' + type.value
    if (editing.value) await staffApi.patch(path + '/' + f.id, body)
    else await staffApi.post(path, body)
    reset(); await load()
  } catch(e) { error.value = e.message || '保存失败，请重试' } finally { busy.value=false }
}
watch(type, () => { reset(); load(); loadRefs() }, {immediate:true})
</script>

<template>
  <section class="inventory">
    <div class="pn-page-head inv-head">
      <h3 class="pn-page-title">房位与服务管理</h3>
      <nav class="pn-tabs inv-tabs" aria-label="基础信息分类">
        <button
          v-for="t in types"
          :key="t.id"
          type="button"
          class="pn-tab"
          :class="{ 'is-active': type === t.id }"
          :aria-pressed="type === t.id"
          @click="type = t.id"
        >{{ t.label }}</button>
      </nav>
    </div>

    <p v-if="error" role="alert" class="pn-alert inv-error" data-tone="danger">{{ error }}</p>

    <div class="pn-grid-2 inv-grid">
      <div class="pn-card inv-card inv-list-card">
        <div class="pn-card-head">
          <h4 class="pn-card-title">{{ types.find(t => t.id === type)?.label }}</h4>
        </div>
        <ul v-if="items.length" class="inv-list">
          <li v-for="item in items" :key="item.id" class="inv-row">
            <img v-if="type === 'room-types' && item.species?.length === 1 && ['DOG','CAT'].includes(item.species[0])"
              class="inv-animal" :src="item.species[0] === 'DOG' ? '/nest/dog.jpg' : '/nest/cat.jpg'" alt="" />
            <div class="inv-row-info">
              <p class="inv-row-line">
                <strong class="inv-row-name">{{ item.name || item.code }}</strong>
                <span class="inv-row-id pn-num">{{ item.name ? item.code : '编号 ' + item.id }}</span>
              </p>
              <div class="inv-row-tags">
                <span v-if="type === 'room-types'" class="inv-species">{{ item.species?.map(s => ({ DOG: '狗狗', CAT: '猫咪' })[s] || s).join(' · ') }}</span>
                <template v-if="type === 'slots'">
                  <span class="pill pill-info">{{ ({ OCCUPIED: '在住', CLEANING: '待清洁', READY: '可订', RESERVED: '已订' })[item.liveState] || item.liveState }}</span>
                  <span class="pill" :class="slotOn(item) ? 'pill-leaf' : 'pill-mute'">{{ slotOn(item) ? '启用' : '停用' }}</span>
                </template>
                <span v-else class="pill" :class="item.active ? 'pill-leaf' : 'pill-mute'">{{ item.active ? '启用' : '停用' }}</span>
              </div>
            </div>
            <el-button link @click="edit(item)">编辑</el-button>
          </li>
        </ul>
        <p v-if="!items.length && !error" class="pn-empty"><span>暂无记录</span></p>
      </div>

      <div class="pn-card inv-card inv-form-card">
        <div class="pn-card-head">
          <h4 class="pn-card-title">{{ editing ? '编辑' : '新增' }}{{ types.find(t => t.id === type)?.label }}</h4>
        </div>
        <form class="inv-form" @submit.prevent="save">
          <div class="pn-form-grid">
            <div class="pn-field">
              <label>编码 <el-input v-model="form.code" maxlength="32" required /></label>
            </div>
            <div v-if="type !== 'slots'" class="pn-field">
              <label>名称 <el-input v-model="form.name" maxlength="64" required /></label>
            </div>
            <div v-if="type === 'room-types'" class="pn-field">
              <label>适用物种（逗号分隔）<el-input v-model="form.species" placeholder="DOG, CAT" /></label>
            </div>
            <div v-if="type === 'rooms'" class="pn-field">
              <label for="inv-room-type">房型编号</label>
              <el-select id="inv-room-type" v-model="form.roomTypeId" placeholder="请选择房型" required>
                <el-option v-for="r in roomTypes" :key="r.id" :label="refLabel(r)" :value="refValue(r.id)" />
                <el-option
                  v-if="form.roomTypeId && !roomTypes.some(r => refValue(r.id) === refValue(form.roomTypeId))"
                  :label="'当前房型 #' + form.roomTypeId"
                  :value="refValue(form.roomTypeId)"
                />
              </el-select>
              <p class="pn-muted inv-ref-hint">
                {{ refLoading ? '正在加载房型列表…' : refError ? refError : roomTypes.length ? '从列表选择房型，无需手填编号' : '暂无可选房型，请先新增房型' }}
              </p>
            </div>
            <div v-if="type === 'slots'" class="pn-field">
              <label for="inv-room-id">房间编号</label>
              <el-select id="inv-room-id" v-model="form.roomId" placeholder="请选择房间" required>
                <el-option v-for="r in rooms" :key="r.id" :label="refLabel(r)" :value="refValue(r.id)" />
                <el-option
                  v-if="form.roomId && !rooms.some(r => refValue(r.id) === refValue(form.roomId))"
                  :label="'当前房间 #' + form.roomId"
                  :value="refValue(form.roomId)"
                />
              </el-select>
              <p class="pn-muted inv-ref-hint">
                {{ refLoading ? '正在加载房间列表…' : refError ? refError : rooms.length ? '从列表选择房间，无需手填编号' : '暂无可选房间，请先新增房间' }}
              </p>
            </div>
            <div v-if="type === 'services'" class="pn-field inv-span-2">
              <label>说明 <el-input v-model="form.description" maxlength="500" /></label>
            </div>
            <div class="inv-check-field">
              <label class="inv-check">
                <el-switch v-if="type === 'slots'" v-model="form.enabled" />
                <el-switch v-else v-model="form.active" />
                启用
              </label>
            </div>
          </div>

          <p v-if="type === 'slots' && !form.enabled" role="status" class="pn-alert" data-tone="warning">停用前请核对订单；有尚未结束的预订时无法停用。</p>

          <div class="inv-actions">
            <el-button type="primary" native-type="submit" :loading="busy">保存</el-button>
            <el-button @click="reset">新建</el-button>
          </div>
        </form>
      </div>
    </div>
  </section>
</template>

<style scoped>
.inventory {
  display: grid;
  gap: 16px;
  min-width: 0;
  color: var(--pn-ink-900);
}

.inventory .pn-page-head {
  align-items: center;
  margin-bottom: 0;
}

.inventory h3.pn-page-title {
  margin: 0;
  font-size: 24px;
  line-height: 32px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--pn-ink-900);
}

.inventory h4.pn-card-title {
  margin: 0;
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  letter-spacing: normal;
  color: var(--pn-ink-900);
}

.inv-tabs {
  flex-wrap: wrap;
}

.inventory .pn-tab.is-active {
  color: var(--pn-brand-700);
}

.inv-error {
  margin: 0;
}

.inv-grid > .inv-card {
  min-width: 0;
}

.inv-card .pn-card-head {
  margin-bottom: 14px;
}

/* 左侧列表 */
.inv-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
}

.inv-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 12px 11px 14px;
  border: 1px solid var(--pn-line-faint);
  border-radius: var(--pn-radius-card);
  background: var(--pn-surface-soft);
  transition: border-color 0.18s ease, background-color 0.18s ease;
}

.inv-row:hover {
  border-color: var(--pn-line-soft);
  background: var(--pn-brand-50);
}

.inv-animal { width: 60px; height: 60px; object-fit: cover; border-radius: 14px; }
.inv-species { color: var(--pn-ink-600); font-size: 13px; }
.inv-row-info {
  flex: 1;
  min-width: 0;
  display: grid;
  gap: 6px;
}

.inv-row-line {
  margin: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 2px 6px;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 22px;
}

.inv-row-id {
  color: var(--pn-ink-600);
  font-size: 14px;
}


.inv-row-name {
  color: var(--pn-ink-900);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.inv-row-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.inv-row .el-button {
  flex: none;
}

/* 右侧表单 */
.inv-form {
  display: grid;
  gap: 16px;
}

.inv-form .pn-field > label {
  display: grid;
  gap: 6px;
  min-width: 0;
  margin: 0;
  cursor: pointer;
}

.inv-form .pn-field :deep(.el-input) {
  width: 100%;
}

.inv-form .pn-field :deep(.el-select) {
  width: 100%;
}

.inv-ref-hint {
  margin: 0;
}

.inv-form .pn-field > label :deep(.el-input__inner) {
  font-weight: 400;
}

.inv-span-2 {
  grid-column: 1 / -1;
}

.inv-check-field {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  min-height: 24px;
}

.inv-check {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 20px;
  cursor: pointer;
}

.inv-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 4px;
}

.inv-actions .el-button + .el-button {
  margin-left: 0;
}

.inv-form .pn-alert {
  margin: 0;
}

@media (max-width: 760px) {
  .inventory .pn-page-head {
    align-items: flex-start;
  }

  .inv-span-2 {
    grid-column: auto;
  }

  .inv-row {
    flex-wrap: wrap;
  }

  .inv-actions {
    justify-content: flex-start;
  }
}
</style>
