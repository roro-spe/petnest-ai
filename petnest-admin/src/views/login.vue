<template>
  <div class="pn-login">
    <aside class="pn-login-brand">
      <div class="pn-brand-top">
        <svg viewBox="0 0 64 64" width="46" height="46" fill="currentColor" aria-hidden="true">
          <ellipse cx="11" cy="26" rx="7" ry="9"/><ellipse cx="25" cy="14" rx="7" ry="10"/>
          <ellipse cx="41" cy="14" rx="7" ry="10"/><ellipse cx="54" cy="26" rx="7" ry="9"/>
          <path d="M32 28C22 28 6 45 12 54S26 55 32 55 47 63 53 54 42 28 32 28"/>
        </svg>
        <span class="pn-brand-word">宠栖智联<em>PetNest AI</em></span>
      </div>
      <div class="pn-brand-copy">
        <p class="pn-brand-eyebrow">PET BOARDING OPERATIONS</p>
        <h1>让每一只毛孩子，<br />都被温柔以待。</h1>
        <p class="pn-brand-lead">从入住到接回，记录每一天的陪伴。</p>
      </div>
      <img class="brand-family" src="/nest/family.jpg" alt="" />
    </aside>

    <main class="pn-login-panel">
      <div class="pn-login-card">
        <p class="pn-eyebrow">STAFF PORTAL</p>
        <h2>登录门店工作台</h2>
        <p class="pn-login-desc">使用门店员工账号进入，菜单与操作权限由岗位决定。</p>

        <div class="connection-row">
          <span role="status" class="pn-conn" :data-online="serviceStatus === '后端服务已连接'">
            <span class="pn-conn-dot" aria-hidden="true"></span>{{ serviceStatus }}
          </span>
          <el-button link :loading="checking" @click="checkService">检查连接</el-button>
        </div>

        <el-form ref="loginRef" :model="form" :rules="rules" class="login-form" @submit.prevent="submit">
          <label for="staff-username">员工账号</label>
          <el-form-item prop="username">
            <el-input id="staff-username" v-model="form.username" placeholder="请输入员工账号" autocomplete="username" size="large" />
          </el-form-item>
          <label for="staff-password">密码</label>
          <el-form-item prop="password">
            <el-input id="staff-password" v-model="form.password" aria-label="密码" placeholder="密码" type="password" autocomplete="current-password" show-password size="large" />
          </el-form-item>
          <p v-if="error" class="pn-login-error" role="alert">{{ error }}</p>
          <el-button native-type="submit" type="primary" size="large" :loading="loading" class="pn-login-submit">登录</el-button>
        </el-form>
      </div>
    </main>
  </div>
</template>

<script setup>
import { onMounted } from 'vue'
import useUserStore from '@/store/modules/user'

const user = useUserStore()
const router = useRouter()
const route = useRoute()
const loginRef = ref()
const form = reactive({ username: '', password: '' })
const loading = ref(false)
const error = ref('')
const checking = ref(false)
const serviceStatus = ref('正在检查服务')
const rules = {
  username: [{ required: true, message: '请输入员工账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

async function checkService() {
  checking.value = true
  try {
    const { data } = await fetch('/api/v1/health', { cache: 'no-store' }).then(async response => {
      if (!response.ok) throw new Error()
      return { data: await response.json() }
    })
    serviceStatus.value = data.status === 'UP' ? '后端服务已连接' : '后端状态异常'
  } catch {
    serviceStatus.value = '无法连接后端服务，请检查服务是否启动'
  } finally {
    checking.value = false
  }
}

async function submit() {
  if (loading.value) return
  if (!await loginRef.value.validate().catch(() => false)) return
  loading.value = true
  error.value = ''
  try {
    await user.login(form)
    const target = route.query.redirect
    await router.push(typeof target === 'string' && target.startsWith('/') && !target.startsWith('//') && !target.startsWith('/login') ? target : '/petnest/dashboard')
  } catch (problem) {
    error.value = problem.response?.status === 401 ? '账号或密码不正确' : '登录服务暂时不可用，请重试'
  } finally {
    form.password = ''
    loading.value = false
  }
}

onMounted(checkService)
</script>

<style scoped lang="scss">
.pn-login {
  display: grid;
  grid-template-columns: minmax(380px, 0.92fr) minmax(440px, 1fr);
  min-height: 100vh;
  background: var(--pn-paper);
  color: var(--pn-ink-900);
}

.pn-login-brand {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 32px;
  padding: clamp(32px, 5vw, 64px);
  overflow: hidden;
  background: linear-gradient(150deg, #fff7ea, #f5dbbc);
  color: #874020;
}

.brand-family { width: min(100%, 530px); mix-blend-mode: multiply; mask-image: radial-gradient(ellipse, black 50%, transparent 75%); }
.pn-brand-top {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 18px;
  font-weight: 700;
}

.pn-brand-word em {
  margin-left: 8px;
  font-style: normal;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.1em;
  color: #a36747;
}

.pn-brand-copy {
  position: relative;
  z-index: 1;
  max-width: 460px;
}

.pn-brand-eyebrow {
  margin: 0 0 18px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0.16em;
  color: #ac622d;
}

.pn-brand-copy h1 {
  margin: 0 0 18px;
  font-size: clamp(30px, 3.2vw, 42px);
  line-height: 1.28;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: #61361e;
}

.pn-brand-lead {
  margin: 0;
  max-width: 380px;
  font-size: 15px;
  line-height: 26px;
  color: #815436;
}

.pn-login-panel {
  display: grid;
  place-items: center;
  padding: 32px clamp(20px, 5vw, 72px);
}

.pn-login-card {
  width: min(420px, 100%);
  padding: 36px 36px 32px;
  border: 1px solid var(--pn-line-soft);
  border-radius: var(--pn-radius-card);
  background: #ffffff;
  box-shadow: var(--pn-shadow-card);
}

.pn-eyebrow {
  margin: 0 0 10px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.14em;
  color: var(--pn-brand-600);
}

.pn-login-card h2 {
  margin: 0 0 8px;
  font-size: 24px;
  line-height: 32px;
  font-weight: 700;
  color: var(--pn-ink-900);
}

.pn-login-desc {
  margin: 0 0 20px;
  font-size: 14px;
  line-height: 22px;
  color: var(--pn-ink-600);
}

.connection-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
  padding: 8px 12px;
  border-radius: var(--pn-radius-control);
  background: var(--pn-surface-soft);
  border: 1px solid var(--pn-line-faint);
  font-size: 14px;
}

.pn-conn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--pn-ink-600);
  font-weight: 500;
}

.pn-conn-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--pn-warning-icon);
}

.pn-conn[data-online='true'] {
  color: var(--pn-success);
}

.pn-conn[data-online='true'] .pn-conn-dot {
  background: var(--pn-success);
}

.login-form {
  display: grid;
}

.login-form label {
  display: block;
  margin: 12px 0 6px;
  color: var(--pn-ink-600);
  font-size: 14px;
  font-weight: 600;
}

.login-form :deep(.el-form-item) {
  margin-bottom: 4px;
}

.login-form :deep(.el-input) {
  --el-input-height: 48px;
  font-size: 16px;
  --el-input-border-color: var(--pn-line-control);
  --el-input-border-radius: var(--pn-radius-control);
}

.login-form :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 1px var(--pn-line-control) inset;
}

.login-form :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--pn-brand-600) inset, var(--pn-ring);
}

.pn-login-error {
  margin: 8px 0 0;
  padding: 8px 12px;
  border-radius: var(--pn-radius-control);
  background: var(--pn-danger-bg);
  color: var(--pn-danger);
  font-size: 14px;
  line-height: 20px;
}

.pn-login-submit {
  width: 100%;
  min-height: 46px;
  margin-top: 18px;
  border-radius: var(--pn-radius-control);
  font-size: 15px;
  font-weight: 600;
  --el-button-bg-color: var(--pn-brand-600);
  --el-button-border-color: var(--pn-brand-600);
  --el-button-hover-bg-color: var(--pn-brand-700);
  --el-button-hover-border-color: var(--pn-brand-700);
  --el-button-active-bg-color: var(--pn-brand-900);
  --el-button-disabled-bg-color: var(--pn-surface-muted);
  --el-button-disabled-border-color: var(--pn-line-soft);
  --el-button-disabled-text-color: var(--pn-ink-400);
}

@media (max-width: 960px) {
  .pn-login {
    grid-template-columns: minmax(0, 1fr);
  }

  .pn-login-brand {
    display: none;
  }

  .pn-login-panel {
    padding: 20px;
  }

  .pn-login-card {
    padding: 28px 22px 24px;
  }
}
</style>
