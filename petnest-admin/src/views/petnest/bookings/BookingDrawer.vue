<script setup>
import { money, speciesLabel } from './common'
import SlotEnvironment from './SlotEnvironment.vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  drawerError: { type: String, default: '' },
  availabilityLoaded: { type: Boolean, default: false },
  owners: { type: Array, default: () => [] },
  ownerTotal: { type: Number, default: 0 },
  pets: { type: Array, default: () => [] },
  petTotal: { type: Number, default: 0 },
  slots: { type: Array, default: () => [] },
  drawerQuote: { type: Object, default: null },
  drawerQuoteError: { type: String, default: '' },
  keyword: { type: String, default: '' },
  ownerId: { type: String, default: '' },
  petId: { type: String, default: '' },
  arrival: { type: String, default: '' },
  departure: { type: String, default: '' },
  slotId: { type: String, default: '' }
})

const emit = defineEmits([
  'update:modelValue',
  'update:keyword',
  'update:ownerId',
  'update:petId',
  'update:arrival',
  'update:departure',
  'update:slotId',
  'search-owners',
  'choose-owner',
  'page-owners',
  'page-pets',
  'availability',
  'select-slot',
  'book'
])

function close() {
  emit('update:modelValue', false)
}
</script>

<template>
  <el-drawer
    :model-value="modelValue"
    title="新建代订"
    size="min(100%, 520px)"
    :close-on-click-modal="!busy"
    :show-close="!busy"
    :close-on-press-escape="!busy"
    @update:model-value="close"
  >
    <p v-if="drawerError" role="alert" class="pn-alert drawer-alert" data-tone="danger">{{ drawerError }}</p>

    <div class="booking-form">
      <div class="owner-search">
        <label class="pn-field">主人姓名或完整账号
          <el-input
            :model-value="keyword"
            placeholder="输入至少两个字符搜索"
            @update:model-value="emit('update:keyword', $event)"
          />
        </label>
        <el-button @click="emit('search-owners')">搜索主人</el-button>
      </div>

      <div class="booking-fields pn-form-grid">
        <div class="booking-field">
          <label class="pn-field">主人
            <el-select
              :model-value="ownerId"
              placeholder="请选择主人"
              @update:model-value="emit('update:ownerId', $event)"
              @change="emit('choose-owner')"
            >
              <el-option v-for="owner in owners" :key="owner.id" :value="owner.id" :label="owner.displayName" />
            </el-select>
          </label>
          <div v-if="ownerTotal > 50" class="table-tools owner-pager">
            <el-button size="small" :disabled="false" @click="emit('page-owners', -1)">上一页</el-button>
            <el-button size="small" :disabled="false" @click="emit('page-owners', 1)">下一页</el-button>
          </div>
        </div>

        <div class="booking-field">
          <label class="pn-field">宠物
            <el-select
              :model-value="petId"
              placeholder="请选择宠物"
              @update:model-value="emit('update:petId', $event)"
            >
              <el-option
                v-for="pet in pets"
                :key="pet.id"
                :value="pet.id"
                :label="`${pet.name} · ${speciesLabel(pet.species)}`"
              />
            </el-select>
          </label>
          <div v-if="petTotal > 50" class="table-tools owner-pager">
            <el-button size="small" @click="emit('page-pets', -1)">上一页</el-button>
            <el-button size="small" @click="emit('page-pets', 1)">下一页</el-button>
          </div>
        </div>

        <label class="pn-field">入住日期
          <el-date-picker
            :model-value="arrival"
            type="date"
            placeholder="入住日期"
            value-format="YYYY-MM-DD"
            class="full-width"
            @update:model-value="emit('update:arrival', $event)"
          />
        </label>
        <label class="pn-field">离店日期
          <el-date-picker
            :model-value="departure"
            type="date"
            placeholder="离店日期"
            value-format="YYYY-MM-DD"
            class="full-width"
            @update:model-value="emit('update:departure', $event)"
          />
        </label>
      </div>

      <el-button class="availability-submit" @click="emit('availability')">查询可售房位</el-button>
    </div>

    <label v-if="slots.length" class="pn-field room-choice">房位
      <el-select
        :model-value="slotId"
        placeholder="请选择"
        @update:model-value="emit('update:slotId', $event)"
        @change="emit('select-slot')"
      >
        <el-option
          v-for="slot in slots"
          :key="slot.slotId"
          :value="slot.slotId"
          :label="`${slot.slotCode} · ${slot.roomName} · ${slot.roomTypeName}`"
        >
          {{ slot.slotCode }} · {{ slot.roomName }} · {{ slot.roomTypeName }}
          <SlotEnvironment :environment="slot.environment" compact />
        </el-option>
      </el-select>
    </label>
    <SlotEnvironment v-if="slotId" :environment="slots.find(slot => String(slot.slotId) === String(slotId))?.environment" />
    <p v-if="availabilityLoaded && !slots.length" class="pn-empty drawer-empty">当前条件下没有可售房位</p>

    <p v-if="slotId && drawerQuoteError" role="alert" class="pn-alert" data-tone="danger">{{ drawerQuoteError }}</p>
    <p v-if="drawerQuote" class="pn-muted drawer-quote">
      预估费用：<strong>{{ money(drawerQuote.totalCents) }}</strong>
      （{{ drawerQuote.nights }} 晚，按夜计费<template v-if="drawerQuote.serviceFeeCents">，含服务费 {{ money(drawerQuote.serviceFeeCents) }}</template>）
    </p>
    <ul v-if="drawerQuote && drawerQuote.serviceItems && drawerQuote.serviceItems.length" class="drawer-fee-list">
      <li v-for="fee in drawerQuote.serviceItems" :key="fee.code">服务费项目：{{ fee.name }} {{ money(fee.priceCents) }}</li>
    </ul>

    <template #footer>
      <div class="drawer-footer">
        <el-button :disabled="busy" @click="close">关闭</el-button>
        <el-button
          type="primary"
          :disabled="!slotId || busy || !!drawerQuoteError"
          :loading="busy"
          @click="emit('book')"
        >代主人预订</el-button>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
:global(.el-select-dropdown__item:has(.slot-environment)) { height: auto; min-height: 48px; line-height: 1.4; padding-top: 4px; padding-bottom: 4px; }
.owner-search { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: end; gap: 8px; }
.owner-search .el-button { min-height: 44px; }
.booking-fields { margin: 16px 0; gap: 14px 16px; }
.booking-field { display: grid; gap: 6px; align-content: start; min-width: 0; }
.full-width { width: 100%; }
.availability-submit { width: 100%; min-height: 44px; margin-top: 2px; }
.room-choice { margin-top: 16px; }
.drawer-alert { margin-bottom: 14px; }
.drawer-empty { margin-top: 16px; }
.owner-pager { margin-top: 6px; gap: 6px; }
.drawer-footer { display: flex; align-items: center; justify-content: flex-end; gap: 8px; }
.drawer-footer .el-button { min-height: 44px; }
.drawer-fee-list { margin: 4px 0 0; padding-left: 20px; color: var(--pn-ink-600); font-size: 13px; }
</style>
