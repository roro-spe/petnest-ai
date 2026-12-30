<script setup>
import { ref, computed, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import staffApi from '@/utils/staffApi'
const props=defineProps({section:String, token:String})
const users=props.section==='users', roles=props.section==='roles'
const title=users?'用户管理':roles?'角色管理':'菜单管理'
const data=ref({}), search=ref(''), form=ref({}), open=ref(false), busy=ref(false)
const rows=computed(()=>(data.value[props.section]||[]).filter(r=>
  [r.username,r.display_name,r.name,r.code,r.title,r.section_key].some(x=>String(x ?? '').toLowerCase().includes(search.value.trim().toLowerCase()))))
const names=(id)=>data.value.members.filter(m=>m.account_id===id)
  .map(m=>data.value.roles.find(r=>r.id===m.role_id)?.name).join('、')
async function request(path='',method='GET',body){
  const url = '/staff/admin' + path
  if (method === 'DELETE') return staffApi.delete(url)
  if (method === 'GET') return staffApi.get(url)
  return staffApi.request({ method, url, data: body })
}
async function load(){
  try {data.value=await request()} catch(e){ElMessage.error(e.message)}
}
onMounted(load)
function edit(row={}){
  const id=row.id
  if(users) form.value={id,username:row.username,name:row.display_name,password:'',enabled:!!(row.enabled??true),
    roles:data.value.members.filter(m=>m.account_id===id).map(m=>m.role_id)}
  else if(roles) form.value={id,code:row.code,name:row.name,permissions:data.value.permissions
    .filter(p=>p.code==='staff:dashboard:view'||data.value.grants.some(g=>g.role_id===id&&g.permission_id===p.id)).map(p=>p.id)}
  else form.value={key:row.section_key,title:row.title,sort:row.sort_no,visible:!!row.visible}
  open.value=true
}
async function save(removeId){
  if(busy.value)return
  if(removeId && !await ElMessageBox.confirm('删除未分配的角色？','确认删除').then(()=>true).catch(()=>false))return
  busy.value=true
  try{
    if(removeId) await request('/roles/'+removeId,'DELETE')
    else await request('/'+props.section,'POST',form.value)
    open.value=false
    ElMessage.success('操作成功')
    if(!users&&!roles) location.reload()
    else await load()
  }catch(e){
    ElMessage.error(e.status===409?'账号、角色编码重复或仍被使用':e.status===422?'请检查权限、必填项及角色分配':(e.message||'操作失败，请稍后重试'))
  }finally{busy.value=false}
}
const locked=r=>users?r.username==='admin':roles?['system-admin','store-staff','owner-lookup'].includes(r.code):r.section_key==='workspace'
</script>
<template>
  <section class="pn-card">
    <header class="pn-page-head">
      <h2 class="pn-page-title">{{ title }}</h2>
      <el-space wrap>
        <el-input v-model="search" clearable :placeholder="users ? '输入员工姓名或账号' : '输入名称或编码'" />
        <el-button v-if="users||roles" type="primary" :disabled="!data.roles" @click="edit()">新增{{users?'员工':'角色'}}</el-button>
      </el-space>
    </header>
    <el-table :data="rows" stripe>
      <el-table-column :prop="users?'username':roles?'code':'section_key'" :label="users?'账号':'编码'" />
      <el-table-column label="名称" min-width="142">
        <template #default="{row}">
          <div v-if="users" class="pn-pet-line">
            <img v-if="row.avatarUrl" :src="row.avatarUrl" class="pn-pet-thumb" alt="" />
            <span v-else class="pn-initial">{{row.display_name?.replace(/^小(?=.)/, '').slice(0,1)}}</span>
            {{row.display_name}}
          </div>
          <strong v-else>{{ roles ? row.name : row.title }}</strong>
        </template>
      </el-table-column>
      <el-table-column v-if="users" label="角色"><template #default="{row}">{{names(row.id)}}</template></el-table-column>
      <el-table-column v-if="!users&&!roles" prop="sort_no" label="排序" />
      <el-table-column v-if="!roles" label="状态">
        <template #default="{row}">
          <span class="pill" :class="(users ? row.enabled : row.visible) ? 'pill-leaf' : 'pill-mute'">{{users?(row.enabled?'启用':'停用'):(row.visible?'显示':'隐藏')}}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作"><template #default="{row}">
        <span v-if="locked(row)">系统内置</span>
        <template v-else>
          <el-button link type="primary" @click="edit(row)">编辑</el-button>
          <el-button v-if="roles" link type="danger" @click="save(row.id)">删除</el-button>
        </template>
      </template></el-table-column>
    </el-table>
    <el-dialog v-model="open" :title="title" width="min(540px,95vw)" append-to-body>
      <el-form label-width="96px">
        <el-form-item v-if="users" label="员工账号"><el-input v-model="form.username" :disabled="!!form.id" /></el-form-item>
        <el-form-item v-if="roles" label="角色编码"><el-input v-model="form.code" :disabled="!!form.id" /></el-form-item>
        <el-form-item v-if="roles||users" label="名称"><el-input v-model="form.name" maxlength="64" /></el-form-item>
        <template v-if="users">
          <el-form-item label="密码"><el-input v-model="form.password" type="password" autocomplete="new-password" placeholder="至少 8 位，编辑时留空保留原密码" /></el-form-item>
          <el-form-item label="分配角色"><el-select multiple v-model="form.roles"><el-option v-for="r in data.roles" :key="r.id" :label="r.name" :value="r.id" /></el-select></el-form-item>
          <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
        </template>
        <el-form-item v-else-if="roles" label="菜单与权限">
          <el-checkbox-group v-model="form.permissions"><el-checkbox v-for="p in data.permissions" :key="p.id" :label="p.id" :disabled="p.code==='staff:dashboard:view'">{{p.name}}</el-checkbox></el-checkbox-group>
        </el-form-item>
        <template v-else>
          <el-form-item label="菜单标题"><el-input v-model="form.title" maxlength="64" /></el-form-item>
          <el-form-item label="排序"><el-input-number v-model="form.sort" :min="1" :max="9999" /></el-form-item>
          <el-form-item label="显示"><el-switch v-model="form.visible" :disabled="form.key==='menus'" /></el-form-item>
          <p>隐藏只影响导航，访问权限由角色控制。</p>
        </template>
      </el-form>
      <template #footer><el-button @click="open=false">取消</el-button><el-button type="primary" :loading="busy" @click="save()">保存</el-button></template>
    </el-dialog>
  </section>
</template>
