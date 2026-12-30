/**
 * useDrawer —— 新建代订抽屉编排（主人 / 宠物 / 房位 / 报价）
 *
 * 从 Bookings.vue 原样搬移：抽屉表单、主人与宠物分页、可售房位与报价状态
 * 集中在此；请求仍走 staffApi（/staff/owners、/staff/pets、/staff/availability、
 * /staff/quote、/staff/orders），竞态序号、幂等键与 409 冲突恢复不变。
 */
import { ref, watch } from 'vue'
import { staffApi, idempotencyKey } from '@/utils/staffApi'
import { todayShanghai, compareShanghaiDay } from '@/utils/shanghaiTime'

export function useDrawer({ busy, resetListFilters, reload }) {
  const drawer = ref(false)
  const drawerError = ref('')
  const availabilityLoaded = ref(false)
  const keyword = ref('')
  const owners = ref([])
  const ownerTotal = ref(0)
  const ownerPage = ref(1)
  const pets = ref([])
  const petTotal = ref(0)
  const petPage = ref(1)
  const ownerId = ref('')
  const petId = ref('')
  const arrival = ref('')
  const departure = ref('')
  const slotId = ref('')
  const slots = ref([])
  const drawerQuote = ref(null)
  const drawerQuoteError = ref('')
  let bookKey = idempotencyKey()

  watch([ownerId, petId, arrival, departure], () => {
    slots.value = []
    slotId.value = ''
    bookKey = idempotencyKey()
    availabilityLoaded.value = false
  }, { flush: 'sync' })

  watch(slotId, () => {
    bookKey = idempotencyKey()
    drawerQuote.value = null
    drawerQuoteError.value = ''
  }, { flush: 'sync' })

  async function findOwners() {
    drawerError.value = ''
    ownerPage.value = 1
    try {
      const result = await staffApi.get('/staff/owners', {
        params: { keyword: keyword.value.trim(), page: ownerPage.value, size: 50 }
      })
      owners.value = result.items
      ownerTotal.value = result.total
    } catch (e) {
      if (e.name === 'CanceledError') return
      drawerError.value = e.message
    }
  }

  async function chooseOwner(reset = true) {
    petId.value = ''
    pets.value = []
    petTotal.value = 0
    if (reset) petPage.value = 1
    const id = ownerId.value
    if (!id) return
    try {
      const selectedPage = petPage.value
      const result = await staffApi.get('/staff/pets', {
        params: { ownerId: id, page: selectedPage, size: 50 }
      })
      if (id !== ownerId.value || selectedPage !== petPage.value) return
      pets.value = result.items
      petTotal.value = result.total
    } catch (e) {
      if (e.name === 'CanceledError') return
      if (id === ownerId.value) drawerError.value = e.message
    }
  }

  function pageOwners(delta) {
    ownerPage.value += delta
    findOwners()
  }

  function pagePets(delta) {
    petPage.value += delta
    chooseOwner(false)
  }

  function validateBookingDates() {
    if (!arrival.value || !departure.value || compareShanghaiDay(arrival.value, departure.value) >= 0) {
      return '请选择有效的入住与离店日期'
    }
    if (compareShanghaiDay(departure.value, todayShanghai()) <= 0) return '离店日期必须晚于门店今天'
    return ''
  }

  async function availability() {
    drawerError.value = ''
    slots.value = []
    slotId.value = ''
    availabilityLoaded.value = false
    const rangeError = validateBookingDates()
    if (rangeError) { drawerError.value = rangeError; return }
    try {
      const result = await staffApi.get('/staff/availability', {
        params: { petId: petId.value, arrival: arrival.value, departure: departure.value }
      })
      slots.value = result
      availabilityLoaded.value = true
    } catch (e) {
      if (e.name === 'CanceledError') return
      slots.value = []
      slotId.value = ''
      availabilityLoaded.value = false
      drawerError.value = e.message
    }
  }

  async function loadDrawerQuote() {
    drawerQuote.value = null
    drawerQuoteError.value = ''
    if (!slotId.value || !arrival.value || !departure.value) return
    try {
      drawerQuote.value = await staffApi.get('/staff/quote', {
        params: { slotId: slotId.value, arrival: arrival.value, departure: departure.value }
      })
    } catch (e) {
      if (e.name === 'CanceledError') return
      drawerQuoteError.value = e.message
    }
  }

  async function book() {
    if (busy.value) return
    busy.value = true
    drawerError.value = ''
    const rangeError = validateBookingDates()
    if (rangeError) { drawerError.value = rangeError; busy.value = false; return }
    try {
      await staffApi.post('/staff/orders', {
        ownerId: ownerId.value,
        petId: petId.value,
        slotId: slotId.value,
        arrival: arrival.value,
        departure: departure.value
      }, { idempotencyKey: bookKey })
      bookKey = idempotencyKey()
      slots.value = []
      slotId.value = ''
      availabilityLoaded.value = false
      drawer.value = false
      resetListFilters()
      await reload()
    } catch (e) {
      if (e.name === 'CanceledError') return
      slots.value = []
      slotId.value = ''
      availabilityLoaded.value = false
      if (e.status === 409) {
        await availability()
        drawerError.value = '房位或宠物已被占用，请核对日期并重新选择房位。'
      } else {
        drawerError.value = e.message
      }
    } finally {
      busy.value = false
    }
  }

  return {
    drawer,
    drawerError,
    availabilityLoaded,
    keyword,
    owners,
    ownerTotal,
    ownerPage,
    pets,
    petTotal,
    petPage,
    ownerId,
    petId,
    arrival,
    departure,
    slotId,
    slots,
    drawerQuote,
    drawerQuoteError,
    findOwners,
    chooseOwner,
    pageOwners,
    pagePets,
    availability,
    loadDrawerQuote,
    book
  }
}
