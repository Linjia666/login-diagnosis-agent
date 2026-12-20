<script setup lang="ts">
// 4b 脱敏文本渲染组件：后端已完成脱敏，这里只把掩码片段（[已脱敏]/手机号/邮箱/IP）用区分样式展示，不使用 v-html
import { computed } from 'vue'
import { splitRedacted } from '../utils/redact'

const props = defineProps<{ text: string | null | undefined }>()
const segments = computed(() => splitRedacted(props.text ?? ''))
</script>

<template>
  <span class="redacted-text">
    <template v-for="(seg, idx) in segments" :key="idx">
      <span v-if="seg.masked" class="redacted-token">{{ seg.text }}</span>
      <template v-else>{{ seg.text }}</template>
    </template>
  </span>
</template>

<style scoped>
.redacted-token {
  display: inline-block;
  padding: 0 3px;
  border-radius: 3px;
  background: #fee2e2;
  color: #b91c1c;
  font-weight: 600;
  line-height: 1.4;
}
</style>
