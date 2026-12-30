<script setup>
import {ref,onMounted,watch,computed} from 'vue'
import PnConfirmDialog from '@/components/petnest/PnConfirmDialog.vue'
import staffApi from '@/utils/staffApi'
const props=defineProps({token:String,canAssess:Boolean,canKnowledge:Boolean})
const pdfInput=ref(null)
const orderPage=ref(1)
const mode=ref(''),caps=ref(null),orders=ref([]),orderId=ref(''),assessments=ref([]),manual=ref(''),error=ref(''),busy=ref(false),docs=ref([]),code=ref(''),title=ref(''),content=ref(''),version=ref(0),query=ref(''),hits=ref([]),keys=new Map()
/** 薄适配层：统一经 staffApi（Bearer 自动附带、401 跳登录、403 提示、超时与错误码中文兜底）。 */
async function api(path,options={}){
  const method=(options.method||'GET').toUpperCase()
  const data=options.body?(typeof options.body==='string'?JSON.parse(options.body):options.body):undefined
  return staffApi.request({method,url:path,data,headers:options.headers})
}
async function run(fn){if(busy.value)return;busy.value=true;error.value='';try{await fn()}catch(e){error.value=e.message}finally{busy.value=false}}
async function write(path,body){const signature=path+JSON.stringify(body);const key=keys.get(signature)||crypto.randomUUID();keys.set(signature,key);const d=await api(path,{method:'POST',headers:{'Idempotency-Key':key},body:JSON.stringify(body)});keys.delete(signature);return d}
async function loadOrders(){orders.value=await api('/staff/ai/orders?page='+orderPage.value)}
async function load(){if(orderId.value)assessments.value=(await api('/staff/orders/'+orderId.value+'/assessments')).map(r=>({...r,parsed:JSON.parse(r.content)}))}
watch(orderId,()=>{assessments.value=[];run(load)})
async function assess(){await run(async()=>{await write('/staff/orders/'+orderId.value+'/assessments',{});await load()})}
async function manualAssessment(){await run(async()=>{await write('/staff/orders/'+orderId.value+'/assessments/manual',{summary:manual.value});await load()})}
async function review(r){await run(async()=>{await write('/staff/assessments/'+r.id+'/review',{version:r.version,summary:r.parsed.summary});await load()})}
const pendingPdf = ref(null)
const confirmVisible = computed({
  get: () => !!pendingPdf.value,
  set: v => { if (!v) pendingPdf.value = null }
})
async function importPdf(event) {
  const file = event.target.files[0]
  if (!file) return
  event.target.value = ''
  if (content.value) { pendingPdf.value = file; return }
  await uploadPdf(file)
}
async function confirmImport() {
  const file = pendingPdf.value
  pendingPdf.value = null
  await uploadPdf(file)
}
function choosePdf(){if(!busy.value&&pdfInput.value)pdfInput.value.click()}
async function uploadPdf(file) {
  await run(async () => {
    const body = new FormData()
    body.append('file', file)
    try {
      const res = await staffApi.request({ method:'POST', url:'/staff/knowledge/pdf', data: body })
      content.value = res.content
      if (!title.value) title.value = file.name.replace(/\.pdf$/i,'').slice(0,100)
    } catch (e) {
      // 4xx 统一提示上传要求；网络/5xx 走 staffApi 归一化文案
      if (e.status && e.status >= 400 && e.status < 500) throw new Error('请使用不超过 5 MB、100 页和 2 万字的非加密文字 PDF，扫描件请先做 OCR。')
      throw e
    }
  })
}
async function refreshDocs(){docs.value=await api('/staff/knowledge')}
function edit(d){code.value=d.code;title.value=d.title;content.value=d.content;version.value=d.version}
function orderLabel(o){
  const hasBusinessFields=o.petName||o.slotCode||o.arrival||o.departure||o.orderNo
  if(!hasBusinessFields)return o.id+' · 宠物 '+o.petId
  const pet=o.petName||('宠物 '+o.petId)
  const range=o.arrival&&o.departure?(o.arrival+' 至 '+o.departure):(o.arrival||o.departure||'')
  return [pet,o.slotCode,range,'订单 #'+(o.orderNo||o.id)].filter(Boolean).join(' · ')
}
async function saveKnowledge(){await run(async()=>{await api('/staff/knowledge',{method:'POST',body:JSON.stringify({code:code.value,title:title.value,content:content.value,version:version.value})});await refreshDocs();const d=docs.value.find(d=>d.code===code.value);if(d)version.value=d.version})}
onMounted(async()=>{try{caps.value=await api('/ai/capabilities');mode.value=caps.value.mode;if(props.canAssess)await loadOrders();if(props.canKnowledge)await refreshDocs()}catch(e){error.value=e.message}})
</script>

<template>
  <section class="ai">
    <div class="pn-page-head ai-head">
      <div>
        <h3 class="pn-page-title">评估与知识库</h3>
        <div v-if="caps" class="ai-modes">
          <span v-for="(label, key) in { assessment:'评估', report:'日报', chat:'客服', knowledge:'知识库' }" :key="key">{{ label }} · {{ caps[key] ?? '未配置' }}</span>
        </div>
        <p v-else class="pn-page-desc">{{ error ? '能力配置暂不可用' : '正在读取能力配置' }}</p>
      </div>
    </div>

    <p v-if="error" role="alert" class="pn-alert" data-tone="danger">{{ error }}；可核对配置后重试，或人工填写。</p>

    <div v-if="canAssess || canKnowledge" class="pn-grid-2 ai-grid" :class="{ 'ai-grid--single': !(canAssess && canKnowledge) }">
      <div v-if="canAssess" class="pn-stack ai-col">
        <div class="pn-card pn-stack">
          <h4 class="pn-card-title">寄养评估</h4>
          <div class="ai-order-row">
            <div class="pn-field ai-order-field">
              <label class="pn-field">评估订单
                <el-select v-model="orderId" placeholder="请选择" aria-label="评估订单">
                  <el-option v-for="o in orders" :key="o.id" :value="o.id" :label="orderLabel(o)" />
                </el-select>
              </label>
            </div>
            <div v-if="orderPage > 1 || orders.length >= 50" class="ai-pager">
              <el-button :disabled="busy || orderPage <= 1" @click="orderPage--;run(loadOrders)">上一页评估订单</el-button>
              <el-button :disabled="busy || orders.length < 50" @click="orderPage++;run(loadOrders)">下一页评估订单</el-button>
            </div>
          </div>
          <div class="ai-actions">
            <el-button type="primary" :disabled="busy || !orderId" @click="assess">生成评估建议</el-button>
          </div>

          <div class="ai-subsection pn-stack">
            <div class="pn-field">
              <label for="ai-manual">人工评估</label>
              <el-input id="ai-manual" v-model="manual" type="textarea" :rows="3" maxlength="2000" />
            </div>
            <div class="ai-actions">
              <el-button :disabled="busy || !orderId || !manual" @click="manualAssessment">保存人工评估草稿</el-button>
            </div>
          </div>
        </div>

        <article v-for="r in assessments" :key="r.id" class="pn-card ai-result">
          <p class="ai-result-meta">{{ r.source }} · {{ r.provider_model }} · {{ r.status }}</p>
          <div class="pn-field">
            <label :for="'ai-summary-' + r.id">评估摘要</label>
            <el-input :id="'ai-summary-' + r.id" v-model="r.parsed.summary" type="textarea" :rows="3" :disabled="r.status !== 'DRAFT'" />
          </div>
          <div class="ai-facts">
            <p>待核对：{{ r.parsed.reviewItems.join('；') }}</p>
            <p>建议：{{ r.parsed.suggestions.join('；') }}</p>
            <p>缺失资料：{{ r.parsed.missingFields.join('；') || '请店员核对完整性' }}</p>
          </div>
          <div v-if="r.status === 'DRAFT'" class="ai-result-actions">
            <el-button type="primary" :disabled="busy" @click="review(r)">核对并采用评估</el-button>
          </div>
        </article>

        <p class="pn-muted ai-note">采用评估只保存核对记录；计划和入住需分别办理。</p>
      </div>

      <div v-if="canKnowledge" class="pn-stack ai-col">
        <div class="pn-card pn-stack">
          <div class="pn-card-head ai-card-head">
            <h4 class="pn-card-title">原创店规与版本</h4>
            <el-button @click="run(refreshDocs)">刷新店规</el-button>
          </div>
          <ul class="ai-doc-list">
            <li v-for="d in docs" :key="d.code" class="ai-doc-row">
              <span class="ai-doc-text"><strong>{{ d.title }}</strong> · v{{ d.version }}
                <small>{{ d.state }} · {{ d.index_source }} · 最近索引 {{ d.index_state }}</small>
              </span>
              <el-button link type="primary" @click="edit(d)">查看并替换</el-button>
            </li>
          </ul>
        </div>

        <div class="pn-card">
          <div class="pn-stack">
            <div class="pn-form-grid">
              <div class="pn-field">
                <label for="ai-doc-code">文档编码</label>
                <el-input id="ai-doc-code" v-model="code" />
              </div>
              <div class="pn-field">
                <label for="ai-doc-title">标题</label>
                <el-input id="ai-doc-title" v-model="title" />
              </div>
              <div class="pn-field ai-span-2">
                <el-button :disabled="busy" @click="choosePdf">导入 PDF，核对文本后发布</el-button>
                <input ref="pdfInput" class="ai-file-input" type="file" accept=".pdf" :disabled="busy" @change="importPdf" />
                <label for="ai-doc-content">公开店规内容</label>
                <el-input id="ai-doc-content" v-model="content" type="textarea" :rows="8" maxlength="20000" />
              </div>
            </div>
            <p class="pn-muted">正在替换的版本：{{ version }}。仅填写公开店规，私人档案与照片请勿填入。</p>
            <div class="ai-actions">
              <el-button type="primary" :disabled="busy" @click="saveKnowledge">发布新知识版本</el-button>
            </div>
          </div>
        </div>

        <div class="pn-card pn-stack">
          <div class="ai-search-row">
            <div class="pn-field ai-search-field">
              <label for="ai-query">检索测试</label>
              <el-input id="ai-query" v-model="query" />
            </div>
            <el-button type="primary" @click="run(async()=>{hits=(await api('/staff/knowledge/search?query='+encodeURIComponent(query))).citations})">检索店规</el-button>
          </div>
          <div v-if="hits.length" class="ai-hit-list">
            <article v-for="h in hits" :key="h.revisionId+'-'+h.section" class="ai-hit">
              <p class="ai-hit-title">{{ h.title }} · v{{ h.version }} · 第{{ h.section }}节</p>
              <p class="ai-hit-text">{{ h.text }}</p>
            </article>
          </div>
          <p v-if="!hits.length" class="pn-empty"><span>暂无匹配依据</span></p>
        </div>
      </div>
    </div>

    <PnConfirmDialog v-model="confirmVisible" title="替换店规内容" danger :loading="busy" confirm-text="确认替换" @confirm="confirmImport">
      <p>用 PDF 文本替换当前编辑区内容？未保存的原有内容将被覆盖。</p>
    </PnConfirmDialog>
  </section>
</template>

<style scoped>
.ai {
  display: grid;
  gap: 20px;
  min-width: 0;
  color: var(--pn-ink-900);
}

.ai-modes { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 10px; }
.ai-modes span { background: #fffdfa; border-radius: 20px; padding: 4px 12px; font-size: 13px; color: #804324; }
.ai-doc-text small { display: block; margin-top: 3px; font-size: 13px; color: var(--pn-ink-600); }
.ai > .pn-page-head {
  margin-bottom: 0;
}

.ai h3.pn-page-title {
  margin: 0;
  font-size: 24px;
  line-height: 32px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--pn-ink-900);
}

.ai h4.pn-card-title {
  margin: 0;
  font-size: 18px;
  line-height: 26px;
  font-weight: 600;
  letter-spacing: normal;
  color: var(--pn-ink-900);
}

.ai-grid > .ai-col {
  min-width: 0;
}

.ai-grid--single {
  grid-template-columns: minmax(0, 1fr);
}

.ai-head .pn-page-desc {
  margin-top: 4px;
}

/* 表单控件统一使用 Element Plus；文件选择保留隐藏原生 input 由按钮触发 */
.ai-order-row {
  display: grid;
  gap: 12px;
}

.ai-order-field {
  min-width: 0;
}

.ai-order-field :deep(.el-select) {
  width: 100%;
}

.ai-pager {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.ai-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.ai-subsection {
  padding-top: 16px;
  border-top: 1px solid var(--pn-line-faint);
}

.ai-subsection :deep(.el-textarea__inner) {
  min-height: 88px;
}

/* 评估结果卡片 */
.ai-result {
  display: grid;
  gap: 14px;
  min-width: 0;
}

.ai-result-meta {
  justify-self: start;
  margin: 0;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--pn-brand-50);
  border: 1px solid var(--pn-line-faint);
  color: var(--pn-ink-600);
  font-size: 13px;
  line-height: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.ai-result :deep(.el-textarea__inner) {
  min-height: 84px;
}

.ai-facts {
  display: grid;
  gap: 8px;
}

.ai-facts p {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--pn-line-faint);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 20px;
  overflow-wrap: anywhere;
}

.ai-facts p:first-child {
  border-color: transparent;
  background: var(--pn-warning-bg);
  color: var(--pn-warning-icon);
  font-weight: 500;
}

.ai-result-actions {
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}

.ai-note {
  margin: 0;
  padding: 0 4px;
}

/* 店规列表 */
.ai-card-head {
  margin-bottom: 0;
}

.ai-doc-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 8px;
}

.ai-doc-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 12px;
  border: 1px solid var(--pn-line-faint);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
}

.ai-doc-text {
  min-width: 0;
  color: var(--pn-ink-900);
  font-size: 14px;
  line-height: 20px;
  font-weight: 500;
  overflow-wrap: anywhere;
}

.ai-doc-row :deep(.el-button) {
  flex: none;
}

/* 店规表单与检索 */
.ai-span-2 {
  grid-column: 1 / -1;
}

.ai-span-2 :deep(.el-textarea__inner) {
  min-height: 180px;
}

.ai-file-input {
  display: none;
}

.ai-search-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 12px;
  align-items: end;
}

.ai-search-field {
  min-width: 0;
}

.ai-hit-list {
  display: grid;
  gap: 10px;
}

.ai-hit {
  padding: 12px 14px;
  border: 1px solid var(--pn-line-faint);
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
}

.ai-hit-title {
  margin: 0 0 4px;
  color: var(--pn-brand-700);
  font-size: 14px;
  line-height: 20px;
  font-weight: 600;
  overflow-wrap: anywhere;
}

.ai-hit-text {
  margin: 0;
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 20px;
  overflow-wrap: anywhere;
}

.ai .pn-empty {
  margin: 0;
}

@media (max-width: 1100px) {
  .ai-search-row {
    grid-template-columns: minmax(0, 1fr);
  }

  .ai-pager :deep(.el-button),
  .ai-search-row :deep(.el-button) {
    flex: 1 1 auto;
  }
}

@media (max-width: 760px) {
  .ai-span-2 {
    grid-column: auto;
  }

  .ai-doc-row {
    flex-wrap: wrap;
  }

  .ai-actions {
    justify-content: flex-start;
  }
}
</style>
