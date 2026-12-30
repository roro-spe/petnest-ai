<template>
  <div v-if="!hideIfEmpty || total > 0" class="pn-pagination">
    <el-pagination
      v-model:current-page="currentPage"
      v-model:page-size="pageSize"
      :background="background"
      :layout="layout"
      :page-sizes="pageSizes"
      :pager-count="pagerCount"
      :total="total"
      :disabled="disabled"
      @size-change="handleSizeChange"
      @current-change="handleCurrentChange"
    />
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { DEFAULT_PAGE_SIZE } from '@/utils/staffApi'

const props = defineProps({
  /** 数据总条数（必填） */
  total: { type: Number, required: true, default: 0 },
  /** 当前页码（v-model:page），从 1 开始 */
  page: { type: Number, default: 1 },
  /** 每页条数（v-model:page-size），默认值见 DEFAULT_PAGE_SIZE */
  pageSize: { type: Number, default: DEFAULT_PAGE_SIZE },
  /** 可选每页条数 */
  pageSizes: { type: Array, default: () => [10, 20, 30, 50] },
  /** el-pagination 布局，默认含总数 / 页大小 / 翻页 / 跳页 */
  layout: { type: String, default: 'total, sizes, prev, pager, next, jumper' },
  /** 是否带背景色 */
  background: { type: Boolean, default: true },
  /** 是否禁用 */
  disabled: { type: Boolean, default: false },
  /** 页码按钮数量（移动端建议 5） */
  pagerCount: { type: Number, default: 7 },
  /** 总数为 0 时是否隐藏整个分页 */
  hideIfEmpty: { type: Boolean, default: false }
})

const emit = defineEmits(['update:page', 'update:page-size', 'change', 'size-change'])

const currentPage = computed({
  get: () => props.page,
  set: val => emit('update:page', val)
})

const pageSize = computed({
  get: () => props.pageSize,
  set: val => emit('update:page-size', val)
})

function handleSizeChange(size) {
  // 切换页大小后若当前页超出范围，回到第 1 页
  if (currentPage.value * size > props.total) {
    currentPage.value = 1
  }
  emit('size-change', size)
  emit('change', { page: currentPage.value, pageSize: size })
}

function handleCurrentChange(page) {
  emit('change', { page, pageSize: pageSize.value })
}
</script>

<style scoped>
.pn-pagination {
  display: flex;
  justify-content: flex-end;
  padding: 16px 0 4px;
}
</style>
