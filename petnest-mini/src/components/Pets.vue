<script setup>
import { ref, computed, onMounted, watch } from 'vue'
import { petAvatar } from '../services/pet-avatar.js'
import { speciesLabel, HEALTH_STATUS_MAP, messageForCode } from '../services/constants.js'
import PnFeedback from './shared/PnFeedback.vue'

const props = defineProps({ api: { type: Function, required: true } })
const emit = defineEmits(['changed'])

const PAGE_SIZE = 20
const pets = ref([])
const form = ref(null)
const detail = ref(null)
const loaded = ref(false)
const feedback = ref({ tone: 'info', text: '' })
const busy = ref(false)
const key = ref('')
const latest = ref(null)
const page = ref(1)
const total = ref(0)
const duplicate = ref(false)
const loading = ref(false)

const health = ref(null)
const healthError = ref('')

async function openDetail(pet) {
  detail.value = pet
  feedback.value = { tone: 'info', text: '' }
  health.value = null
  healthError.value = ''
  try {
    const r = await props.api('/owner/pets/' + pet.id + '/health')
    if (r.statusCode === 200 && r.data?.status) health.value = r.data
    else healthError.value = '健康档案加载失败'
  } catch {
    healthError.value = '健康档案加载失败'
  }
}

const empty = () => ({ name: '', species: '', breed: '', weightKg: '', habits: '', restrictions: '', notes: '', birthday: '' })

/* 物种分段选择：仅提供 狗/猫；编辑历史档案时若物种不是 DOG/CAT，保留原值按钮避免数据丢失 */
const legacySpecies = ref('')
const speciesOptions = computed(() => {
  const options = [
    { value: 'DOG', label: '狗狗' },
    { value: 'CAT', label: '猫咪' }
  ]
  if (legacySpecies.value) options.push({ value: legacySpecies.value, label: legacySpecies.value + ' · 原值' })
  return options
})

async function load(reset = false, silent = false) {
  // 静默刷新（下拉刷新）不翻整页加载占位，保留已有列表避免闪烁
  if (!silent) loading.value = true
  if (!busy.value) feedback.value = { tone: 'info', text: '' }
  try {
    const r = await props.api('/owner/pets?page=' + page.value + '&size=' + PAGE_SIZE)
    if (r.statusCode !== 200) throw Error(messageForCode(r.data?.code, '加载宠物档案失败'))
    const items = r.data.items || []
    pets.value = reset ? items : pets.value.concat(items)
    total.value = r.data.total || 0
    loaded.value = true
  } catch (e) {
    if (!silent) loaded.value = false
    feedback.value = { tone: 'error', text: e.message }
  } finally {
    if (!silent) loading.value = false
  }
}

/** 触底 / 加载更多：追加下一页 */
async function loadMore() {
  if (loading.value || busy.value) return
  if (page.value * PAGE_SIZE >= total.value) return
  page.value += 1
  await load()
}

/** 下拉刷新：回到第一页静默重拉档案；在途加载则跳过，避免并发重复请求 */
async function refresh() {
  if (loading.value || busy.value) return
  page.value = 1
  await load(true, true)
}

function create() {
  form.value = empty()
  latest.value = null
  key.value = `pet-${Date.now()}-${Math.random().toString(36).slice(2)}`
  legacySpecies.value = ''
  feedback.value = { tone: 'info', text: '' }
}

function edit(p) {
  form.value = { ...p, weightKg: p.weightKg ?? '' }
  latest.value = null
  legacySpecies.value = p.species && p.species !== 'DOG' && p.species !== 'CAT' ? p.species : ''
  feedback.value = { tone: 'info', text: '' }
}

async function save() {
  if (busy.value) return
  if (!form.value.name.trim() || !form.value.species.trim()) {
    feedback.value = { tone: 'warning', text: '请填写名字和物种' }
    return
  }
  const weightText = form.value.weightKg === null || form.value.weightKg === undefined ? '' : String(form.value.weightKg).trim()
  if (weightText !== '') {
    const weightValue = Number(weightText)
    if (!Number.isFinite(weightValue) || weightValue <= 0 || weightValue > 9999.99) {
      feedback.value = { tone: 'warning', text: '请填写有效的体重（公斤）' }
      return
    }
  }
  busy.value = true
  feedback.value = { tone: 'info', text: '' }
  const { id, ...data } = form.value
  data.weightKg = data.weightKg === '' ? null : Number(data.weightKg)
  data.birthday = data.birthday || null
  try {
    const r = await props.api('/owner/pets' + (id ? '/' + id : ''), {
      method: id ? 'PATCH' : 'POST',
      data,
      headers: id ? {} : { 'Idempotency-Key': key.value }
    })
    if (r.statusCode === 409 && r.data?.code === 'VERSION_CONFLICT') {
      latest.value = r.data.current
      feedback.value = { tone: 'warning', text: '档案已被修改。请对照最新内容，确认后选择采用最新版本再保存。' }
      await load()
      return
    }
    if (r.statusCode === 409 && !id) {
      feedback.value = { tone: 'warning', text: '本次创建的内容与之前提交不一致，请复制已填内容后重新开始创建' }
      return
    }
    if (r.statusCode !== 200 && r.statusCode !== 201) {
      feedback.value = { tone: 'error', text: '保存失败，请检查内容后重试' }
      return
    }
    form.value = null
    feedback.value = { tone: 'success', text: '保存成功' }
    emit('changed')
    await load()
  } catch (e) {
    feedback.value = { tone: 'error', text: e.message + '，可重试本次提交' }
  } finally {
    busy.value = false
  }
}

/* 同名检查：序号防竞态，丢弃在途旧响应 */
let nameCheck = 0
watch(() => form.value?.id ? '' : (form.value?.name || '').trim(), async name => {
  const current = ++nameCheck
  duplicate.value = false
  if (!name || name.length > 64) return
  try {
    const r = await props.api('/owner/pets?size=1&name=' + encodeURIComponent(name))
    if (current === nameCheck && r.statusCode === 200) duplicate.value = r.data.total > 0
  } catch {
    if (current === nameCheck) feedback.value = { tone: 'warning', text: '同名检查暂不可用，请稍后重试' }
  }
})

defineExpose({ loadMore, refresh })

onMounted(() => load(true))
</script>

<template>
  <view class="pets">
    <template v-if="!form && !detail">
      <view class="pets-heading">
        <view class="app-heading">我的宠物</view>
        <button class="app-action primary-action add-action" :disabled="loading" @click="create">添加宠物</button>
      </view>

      <view v-if="loading" class="app-empty">正在读取档案…</view>
      <template v-else>
        <button v-for="p in loaded ? pets : []" :key="p.id" class="pet" @click="openDetail(p)">
          <image v-if="petAvatar(p)" class="portrait" :src="petAvatar(p)" mode="aspectFill" />
          <view v-else class="portrait">{{ p.name.slice(0, 1) }}</view>
          <view class="pet-name">
            <view>{{ p.name }}</view>
            <view class="pet-meta">{{ p.breed || speciesLabel(p.species) || p.species }}<text v-if="p.weightKg"> · {{ p.weightKg }} kg</text></view>
          </view>
          <text class="pet-details">查看详情 ›</text>
        </button>

        <view v-if="loaded && !pets.length" class="app-empty">暂无宠物档案</view>
        <view v-if="loaded && !pets.length" class="empty-hint">点击上方按钮，为毛孩子建立第一份档案</view>
        <button v-if="!loaded" class="app-action primary-action pager-action" @click="load(true)">重新加载</button>

        <view v-if="total > PAGE_SIZE" class="pager-bar">
          <text class="pager-summary">第 {{ page }} / {{ Math.max(1, Math.ceil(total / PAGE_SIZE)) }} 页 · 共 {{ total }} 只</text>
          <button v-if="page * PAGE_SIZE < total" class="app-action pager-action" :disabled="loading || busy" @click="loadMore">加载更多</button>
        </view>
      </template>
    </template>

    <view v-if="detail" class="form detail-card">
      <view class="profile-head">
        <image v-if="petAvatar(detail)" class="portrait" :src="petAvatar(detail)" mode="aspectFill" />
        <view class="pet-name">{{ detail.name }}<view class="pet-meta">{{ speciesLabel(detail.species) || detail.species }} · 编号 {{ detail.id }}</view></view>
      </view>
      <view class="detail-row">品种：{{ detail.breed || '未填写' }}　体重：{{ detail.weightKg == null ? '未填写' : detail.weightKg + ' kg' }}</view>
      <view class="detail-row">生日：{{ detail.birthday || '未填写' }}</view>
      <view class="detail-row">习惯：{{ detail.habits || '未填写' }}</view>
      <view class="detail-row">禁忌：{{ detail.restrictions || '未填写' }}</view>
      <view class="detail-row">备注：{{ detail.notes || '未填写' }}</view>
      <view class="health-section">
        <view class="form-title">健康档案</view>
        <view v-if="healthError" class="message">{{ healthError }}</view>
        <view v-else-if="!health" class="message">正在读取健康档案…</view>
        <template v-else>
          <view class="detail-row">疫苗：{{ HEALTH_STATUS_MAP[health.status.vaccine] || health.status.vaccine }}　驱虫：{{ HEALTH_STATUS_MAP[health.status.deworming] || health.status.deworming }}</view>
          <view v-if="health.warnings?.length" class="message hint-warning">{{ health.warnings.join('；') }}</view>
          <view class="detail-row">过敏史：{{ health.allergyHistory || '未填写' }}</view>
          <view class="detail-row">既往病史：{{ health.medicalHistory || '未填写' }}</view>
          <view class="detail-row">用药说明：{{ health.medicationNotes || '未填写' }}</view>
          <view class="detail-row">行为禁忌：{{ health.behaviorRestrictions || '未填写' }}</view>
          <view class="detail-row">紧急联系人：{{ health.emergencyContactName || '未填写' }} {{ health.emergencyContactPhone || '' }}</view>
          <view v-for="r in health.records" :key="r.id" class="detail-row">{{ r.recordType === 'VACCINE' ? '疫苗' : '驱虫' }}：{{ r.name }} · {{ r.performedOn }} 至 {{ r.validUntil }} · {{ HEALTH_STATUS_MAP[r.status] || r.status }}{{ r.expiringSoon ? '（即将到期）' : '' }}</view>
          <view v-for="a in health.attachments || []" :key="a.id" class="detail-row">附件：{{ a.fileName }} · {{ a.recordId ? '关联记录' : '检查单' }} · {{ a.uploaderName || '门店' }}</view>
        </template>
      </view>
      <view class="form-actions">
        <button class="app-action primary-action" @click="edit(detail); detail = null">编辑</button>
        <button class="app-action" @click="detail = null">关闭详情</button>
      </view>
    </view>

    <view v-if="form" class="form edit-card">
      <view class="form-title">{{ form.id ? '编辑档案' : '新建档案' }}</view>
      <view class="form-field">
        <view><view class="field-label">名字（必填）</view><input :disabled="busy" aria-label="名字（必填）" v-model="form.name" class="app-field" placeholder="请输入宠物名字" maxlength="64" /></view>
      </view>
      <view class="form-field">
        <view class="field-label form-label">物种（必填）</view>
        <view class="species-choices" role="group" aria-label="物种">
          <button
            v-for="option in speciesOptions"
            :key="option.value"
            type="button"
            :disabled="busy"
            class="species-choice"
            :class="{ 'is-selected': form.species === option.value }"
            :aria-pressed="form.species === option.value ? 'true' : 'false'"
            @click="form.species = option.value"
          >
            <text v-if="form.species === option.value" class="species-mark" aria-hidden="true">✓</text>
            <text class="species-copy">{{ option.label }}</text>
          </button>
        </view>
      </view>
      <view v-if="!form.id && form.name.trim() && duplicate" class="message hint-warning">已有同名宠物，请核对是否重复建档；确认后仍可保存。</view>
      <view class="form-row">
        <view><view class="field-label">品种</view><input :disabled="busy" aria-label="品种" v-model="form.breed" class="app-field pet-field-breed" placeholder="选填" maxlength="64" /></view>
        <view><view class="field-label">体重（公斤）</view><input :disabled="busy" aria-label="体重（公斤）" v-model="form.weightKg" class="app-field" type="digit" placeholder="选填" /></view>
      </view>
      <view class="form-field">
        <view class="field-label form-label">生日（选填）</view>
        <picker :disabled="busy" class="app-field birthday-picker" mode="date" :value="form.birthday" aria-label="生日" @change="form.birthday = $event.detail.value">
          <view class="birthday-picker-value" :class="{ 'is-placeholder': !form.birthday }">{{ form.birthday || '请选择生日（选填）' }}</view>
        </picker>
      </view>
      <view><view class="field-label">生活习惯</view><textarea auto-height :cursor-spacing="100" :disabled="busy" aria-label="生活习惯" v-model="form.habits" class="app-field" placeholder="饮食、作息或安抚方式" maxlength="500" /></view>
      <view><view class="field-label">禁忌</view><textarea auto-height :cursor-spacing="100" :disabled="busy" aria-label="禁忌" v-model="form.restrictions" class="app-field" placeholder="过敏食物或应避免的活动" maxlength="500" /></view>
      <view><view class="field-label">备注</view><textarea auto-height :cursor-spacing="100" :disabled="busy" aria-label="备注" v-model="form.notes" class="app-field" placeholder="其他照护提醒" maxlength="500" /></view>
      <view v-if="latest" class="message latest-note">最新档案：{{ latest.name }} / {{ latest.species }} / {{ latest.breed || '未填品种' }} / {{ latest.weightKg ?? '未填体重' }} 公斤；生日：{{ latest.birthday || '未填写' }}；习惯：{{ latest.habits || '无' }}；禁忌：{{ latest.restrictions || '无' }}；备注：{{ latest.notes || '无' }}<button class="app-action primary-action adopt-action" @click="form.version = latest.version; latest = null">保留我的内容并采用最新版本</button></view>
      <view class="form-actions">
        <button class="app-action primary-action" :loading="busy" :disabled="busy || !!latest" @click="save">保存</button>
        <button class="app-action" :disabled="busy" @click="form = null; feedback = { tone: 'info', text: '' }">取消</button>
      </view>
    </view>

    <PnFeedback :tone="feedback.tone" :text="feedback.text" />
  </view>
</template>

<style scoped>
.pets {
  display: flex;
  flex-direction: column;
  gap: 16rpx;
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.45;
}
.pets button::after { border: 0; }

.pets-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
  margin: 0;
}
.pets-heading .app-heading {
  margin: 0;
  min-width: 0;
  color: var(--pn-ink-900);
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
}
.add-action {
  flex: none;
  width: auto;
  min-height: 48px;
  margin: 0;
  padding: 0 28rpx;
  font-size: 14px;
}

/* 宠物列表卡片行 */
.pet {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
  width: 100%;
  margin: 0;
  padding: 20rpx 22rpx;
  border: 1px solid var(--pn-line-soft);
  min-height: 94px;
  border-radius: 16px;
  background: var(--pn-surface);
  box-shadow: 0 4rpx 18rpx rgba(21, 26, 45, 0.05);
  color: var(--pn-ink-900);
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
  text-align: left;
}
.pet::after { border: 0; }
.profile-head { display: flex; gap: 14px; align-items: center; border-bottom: 1px solid var(--pn-line-soft); padding-bottom: 14px; }
.portrait { flex: none; width: 56px; height: 56px; border-radius: 50%; text-align: center; line-height: 56px; background: #f8e7d4; color: #874222; }
.pet-meta { margin-top: 4px; font-size: 13px; font-weight: 400; color: var(--pn-ink-600); }
.pet:active {
  border-color: var(--pn-brand-600);
  background: var(--pn-brand-50);
}
.pet-name {
  font-size: 18px;
  font-weight: 700;
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}
.pet-details {
  flex: none;
  color: var(--pn-brand-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
  white-space: nowrap;
}

.empty-hint {
  color: var(--pn-ink-500);
  font-size: 14px;
  line-height: 21px;
  text-align: center;
}
.pager-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
}
.pager-summary { color: var(--pn-ink-500); font-size: 13px; }
.pager-action {
  flex: none;
  width: auto;
  margin: 0;
  font-size: 15px;
}

/* 详情 / 编辑卡片 */
.form {
  display: flex;
  flex-direction: column;
  gap: 12px;
  box-shadow: var(--pn-shadow-card);
  margin: 0;
  padding: 16px;
  border: 1px solid var(--pn-line-soft);
  border-radius: 16px;
  background: var(--pn-surface);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.45;
}
.form-title {
  padding-bottom: 14rpx;
  border-bottom: 1px solid var(--pn-line-faint);
  color: var(--pn-ink-900);
  font-size: 16px;
  font-weight: 650;
  line-height: 23px;
}
.detail-row {
  padding: 6px 0;
  border-bottom: 1px solid var(--pn-line-faint);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 23px;
  overflow-wrap: anywhere;
}
.form-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 14rpx;
}
.form .app-field {
  width: 100%;
  min-width: 0;
  min-height: 48px;
  margin: 0;
  padding: 18rpx 20rpx;
  border: 1px solid var(--pn-line-control);
  border-radius: 11px;
  background: var(--pn-surface);
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.4;
}
.form textarea.app-field { min-height: 78px; }
.form-field {
  display: flex;
  flex-direction: column;
  gap: 10rpx;
  min-width: 0;
}
.form-label {
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
  line-height: 21px;
}
/* 物种分段选择 */
.species-choices {
  display: flex;
  flex-wrap: wrap;
  gap: 14rpx;
  min-width: 0;
}
.form .species-choice {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 1 1 200rpx;
  gap: 8rpx;
  width: auto;
  min-width: 0;
  min-height: 48px;
  margin: 0;
  padding: 14rpx 20rpx;
  border: 1px solid var(--pn-line-control);
  border-radius: 11px;
  background: var(--pn-surface);
  color: var(--pn-ink-600);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.35;
  text-align: center;
}
.form .species-choice::after { border: 0; }
.form .species-choice:active {
  background: var(--pn-brand-50);
}
.form .species-choice.is-selected {
  border-color: var(--pn-brand-600);
  background: var(--pn-brand-50);
  color: var(--pn-brand-900);
  box-shadow: inset 0 0 0 2rpx var(--pn-brand-600);
}
.species-mark {
  flex: none;
  color: var(--pn-brand-600);
  font-size: 14px;
  font-weight: 700;
  line-height: 21px;
}
.species-copy {
  min-width: 0;
  overflow-wrap: anywhere;
}
/* 生日日期选择 */
.form .birthday-picker {
  display: flex;
  align-items: center;
}
.birthday-picker-value {
  flex: 1;
  min-width: 0;
  color: var(--pn-ink-900);
  font-size: 15px;
  line-height: 1.4;
}
.birthday-picker-value.is-placeholder {
  color: var(--pn-ink-500);
}
.form-actions {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 14rpx;
  margin-top: 6rpx;
}
.form-actions .app-action {
  width: 100%;
  min-height: 48px;
  margin: 0;
  font-size: 15px;
}
.hint-warning {
  margin: 0;
  padding: 16rpx 20rpx;
  border: 1px solid var(--pn-accent-soft);
  border-radius: 11px;
  background: var(--pn-warning-bg);
  color: var(--pn-warning);
  font-size: 14px;
  line-height: 21px;
  overflow-wrap: anywhere;
}
.latest-note {
  margin: 0;
  padding: 18rpx 20rpx;
  border: 1px solid var(--pn-accent-soft);
  border-radius: 11px;
  background: var(--pn-warning-bg);
  color: var(--pn-warning);
  font-size: 14px;
  line-height: 21px;
  overflow-wrap: anywhere;
}
.latest-note .adopt-action {
  display: flex;
  width: 100%;
  min-height: 48px;
  margin: 14rpx 0 0;
  padding: 14rpx 20rpx;
  font-size: 14px;
  line-height: 1.35;
}

@media (max-width: 350px) {
  .form-row { grid-template-columns: minmax(0, 1fr); }
}
</style>
