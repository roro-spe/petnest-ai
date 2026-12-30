import request from '@/utils/request'

// 获取路由
export const getRouters = () => {
  return request({
    url: '/api/v1/staff/routers',
    method: 'get'
  })
}
