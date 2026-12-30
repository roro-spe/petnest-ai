// 默认头像仅用于档案标识。每只宠物在不同页面按同一个宠物 ID 选图。
const icons = {
  DOG: ['golden', 'corgi', 'poodle'],
  CAT: ['british', 'ragdoll', 'ginger', 'tuxedo', 'persian']
}
export function petAvatar(pet) {
  if (pet?.avatarUrl) return pet.avatarUrl
  const group = icons[pet?.species]
  if (!Array.isArray(group)) return ''
  const id = String(pet.petId ?? pet.id ?? '')
  let hash = 0
  for (const ch of id) hash = (hash * 31 + ch.charCodeAt(0)) >>> 0
  return '/static/nest/avatars/' + group[hash % group.length] + '.jpg'
}
