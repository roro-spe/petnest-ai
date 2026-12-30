import request from '@/utils/request'

export function login(username, password) {
  return request({
    url: '/api/v1/auth/staff/login',
    headers: {
      isToken: false,
      repeatSubmit: false
    },
    method: 'post',
    data: { username, password }
  })
}

export function getInfo() {
  return request({
    url: '/api/v1/auth/me',
    method: 'get'
  })
}

export function logout() {
  return request({
    url: '/api/v1/auth/logout',
    method: 'post'
  })
}
