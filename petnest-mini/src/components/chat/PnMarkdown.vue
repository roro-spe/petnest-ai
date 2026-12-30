<script setup>
/**
 * 轻量安全 Markdown 渲染器（不引 marked / 不使用 v-html）。
 * - 先按行解析为段落 / 列表 / 来源标注块；
 * - 行内支持 **加粗** 与 `行内代码`；
 * - 所有文本经 Vue 插值 {{ }} 渲染，HTML 天然转义，杜绝未转义注入。
 *
 * props:
 * - text: string  AI 回复纯文本
 */
import { computed } from 'vue'

const props = defineProps({ text: { type: String, default: '' } })

/** 行内解析：**bold** / `code` / 普通文本 */
function parseInline(raw) {
  const tokens = []
  const regex = /(\*\*[^*]+\*\*|`[^`]+`)/g
  let last = 0
  let m
  while ((m = regex.exec(raw)) !== null) {
    if (m.index > last) tokens.push({ kind: 'text', value: raw.slice(last, m.index) })
    const tok = m[0]
    if (tok.startsWith('**')) tokens.push({ kind: 'bold', value: tok.slice(2, -2) })
    else tokens.push({ kind: 'code', value: tok.slice(1, -1) })
    last = regex.lastIndex
  }
  if (last < raw.length) tokens.push({ kind: 'text', value: raw.slice(last) })
  return tokens
}

const blocks = computed(() => {
  const lines = String(props.text || '').split(/\r?\n/)
  const result = []
  let list = []
  const flushList = () => {
    if (list.length) { result.push({ type: 'list', items: list }); list = [] }
  }
  for (const line of lines) {
    const trimmed = line.trim()
    if (!trimmed) { flushList(); continue }
    const listMatch = trimmed.match(/^[-*•]\s+(.*)$/)
    if (listMatch) { list.push(parseInline(listMatch[1])); continue }
    flushList()
    const sourceMatch = trimmed.match(/^(依据|来源|引用)[：:]\s*(.*)$/)
    if (sourceMatch) {
      result.push({ type: 'source', tokens: parseInline(sourceMatch[2]) })
      continue
    }
    result.push({ type: 'para', tokens: parseInline(trimmed) })
  }
  flushList()
  return result
})
</script>

<template>
  <view class="pn-md">
    <template v-for="(block, bi) in blocks" :key="bi">
      <view v-if="block.type === 'list'" class="pn-md-list">
        <view v-for="(item, ii) in block.items" :key="ii" class="pn-md-item">
          <text class="pn-md-bullet">•</text>
          <view class="pn-md-line">
            <text
              v-for="(token, ti) in item"
              :key="ti"
              :class="token.kind === 'bold' ? 'is-bold' : token.kind === 'code' ? 'is-code' : ''"
            >{{ token.value }}</text>
          </view>
        </view>
      </view>
      <view v-else-if="block.type === 'source'" class="pn-md-source">
        <text
          v-for="(token, ti) in block.tokens"
          :key="ti"
          :class="token.kind === 'bold' ? 'is-bold' : token.kind === 'code' ? 'is-code' : ''"
        >{{ token.value }}</text>
      </view>
      <view v-else class="pn-md-para">
        <text
          v-for="(token, ti) in block.tokens"
          :key="ti"
          :class="token.kind === 'bold' ? 'is-bold' : token.kind === 'code' ? 'is-code' : ''"
        >{{ token.value }}</text>
      </view>
    </template>
  </view>
</template>

<style scoped>
.pn-md { display: block; color: var(--pn-ink-900); font-size: 15px; line-height: 1.65; overflow-wrap: anywhere; }
.pn-md-para { margin: 0; }
.pn-md-para + .pn-md-para,
.pn-md-list + .pn-md-para,
.pn-md-para + .pn-md-list { margin-top: 10rpx; }
.pn-md-list { display: flex; flex-direction: column; gap: 10rpx; margin: 6rpx 0; }
.pn-md-item { display: flex; gap: 12rpx; align-items: flex-start; }
.pn-md-bullet { flex: none; color: var(--pn-brand-600); font-weight: 700; line-height: 1.65; }
.pn-md-line { flex: 1; min-width: 0; }
.is-bold { font-weight: 700; color: var(--pn-ink-900); }
.is-code {
  padding: 2rpx 10rpx;
  border-radius: 8rpx;
  background: var(--pn-surface-muted);
  color: var(--pn-brand-700);
  font-family: var(--pn-font-mono);
  font-size: 14px;
}
.pn-md-source {
  margin: 10rpx 0 0;
  padding: 12rpx 18rpx;
  border-left: 6rpx solid var(--pn-warning-icon);
  border-radius: 0 12rpx 12rpx 0;
  background: var(--pn-surface-soft);
  color: var(--pn-ink-600);
  font-size: 14px;
  line-height: 21px;
}
</style>
