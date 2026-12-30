import { getInfo, login, logout } from '@/api/login'
import { getToken, removeToken, setToken } from '@/utils/auth'
import defAva from '@/assets/images/profile.jpg'

const useUserStore = defineStore('user', {
  state: () => ({
    token: getToken(),
    id: '',
    name: '',
    username: '',
    avatar: defAva,
    roles: [],
    permissions: []
  }),
  actions: {
    async login(credentials) {
      const result = await login(credentials.username.trim(), credentials.password)
      setToken(result.token)
      this.token = result.token
    },
    async getInfo() {
      const identity = await getInfo()
      if (identity.accountType !== 'STAFF') throw new Error('请使用员工账号登录')
      this.id = identity.id
      this.username = identity.username
      this.name = identity.displayName
      this.avatar = identity.avatarUrl || defAva
      this.roles = ['staff']
      this.permissions = identity.permissions
      return identity
    },
    clearSession() {
      removeToken()
      this.$reset()
      this.token = ''
    },
    async logOut() {
      try {
        await logout()
      } catch (error) {
        if (error.response?.status !== 401) throw error
      }
      this.clearSession()
    }
  }
})

export default useUserStore

