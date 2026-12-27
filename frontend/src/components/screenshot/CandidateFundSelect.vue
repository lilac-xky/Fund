<template>
  <select
    class="app-select"
    :value="modelValue"
    @change="emit('update:modelValue', ($event.target as HTMLSelectElement).value)"
  >
    <option value="">请选择</option>
    <option v-for="candidate in candidates" :key="candidate.fundCode" :value="candidate.fundCode">
      {{ labelOf(candidate) }}
    </option>
  </select>
</template>

<script setup lang="ts">
/** 候选基金下拉：多候选时由人工选定 6 位代码 */
const props = withDefaults(
  defineProps<{
    /** 候选基金列表 */
    candidates?: API.Candidate[]
    /** 当前选中的 6 位代码 */
    modelValue?: string
    /** 待确认行以名称开头，身份栏以代码开头 */
    variant?: 'row' | 'identity'
  }>(),
  { candidates: () => [], modelValue: '', variant: 'row' },
)

const emit = defineEmits<{ (event: 'update:modelValue', value: string): void }>()

/** 按所在栏位生成候选文案，注册状态只做尾注 */
function labelOf(candidate: API.Candidate): string {
  if (props.variant === 'identity') {
    const suffix = candidate.registered ? ' · 已注册' : ''
    return `${candidate.fundCode ?? ''} · ${candidate.fundName ?? ''}${suffix}`
  }
  const suffix = candidate.registered ? '' : ' · 未注册'
  return `${candidate.fundName ?? ''}（${candidate.fundCode ?? ''}）${suffix}`
}
</script>

<style scoped>
.app-select {
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--hair);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font-size: 12px;
  font-family: inherit;
  max-width: 220px;
}

@media (max-width: 720px) {
  .app-select {
    flex: 1;
    max-width: none;
    width: auto;
  }
}
</style>
