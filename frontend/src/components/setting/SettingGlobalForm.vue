<template>
  <template v-if="group === 'BOND'">
    <AppGroup
      v-if="activeGroupMeta"
      title="债券监控"
      code="BOND"
      :meta="bondWatch.length ? `${bondWatch.length} 只债券持仓共用这组参数` : '当前无债券持仓'"
      :meta-ok="true"
    >
      <template #icon>
        <span v-html="GROUP_ICONS.BOND" />
      </template>

      <AppField
        v-for="item in activeGroupMeta.items ?? []"
        :key="item.key"
        :label="item.label ?? ''"
        :description="item.description"
        :error="errorOf('BOND', item.key ?? '')"
      >
        <AppInput
          :model-value="valueOf('BOND', item.key ?? '')"
          :numeric="true"
          :invalid="Boolean(errorOf('BOND', item.key ?? ''))"
          inputmode="decimal"
          @update:model-value="(value) => setValue('BOND', item.key ?? '', value)"
        />
        <span v-if="item.unit" class="app-unit">{{ item.unit }}</span>
      </AppField>

      <p class="app-hint">
        债券基金不做当日预估：债券日波动常在 0.02% 上下，小于预估本身的误差量级。
        这里改为看<b>历史净值序列</b>——净值连续多日几乎不动（横盘），或回看窗口内
        年化斜率转负且波动放大（趋势转弱）时，收盘前邮件会提示「考虑换仓」。
        这组阈值是全局的，所有债券持仓共用。
      </p>
    </AppGroup>
  </template>

  <AppGroup
    v-if="group === 'INDICATOR' || group === 'ALERT'"
    :key="activeGroupMeta?.group"
    :title="activeGroupMeta?.label ?? ''"
    :code="activeGroupMeta?.group ?? ''"
    :meta="group === 'INDICATOR' ? '已内置默认值，不改也能跑' : ''"
    :meta-ok="group === 'INDICATOR'"
  >
    <template #icon>
      <span v-html="GROUP_ICONS[activeGroupMeta?.group ?? ''] ?? ''" />
    </template>

    <AppField
      v-for="item in activeGroupMeta?.items ?? []"
      :key="item.key"
      :label="item.label ?? ''"
      :description="item.description"
      :error="errorOf(group, item.key ?? '')"
    >
      <AppSwitch
        v-if="item.type === 'BOOLEAN'"
        :model-value="valueOf(group, item.key ?? '') === 'true'"
        @update:model-value="(value) => setValue(group, item.key ?? '', value ? 'true' : 'false')"
      />
      <template v-else>
        <AppInput
          :model-value="valueOf(group, item.key ?? '')"
          :numeric="item.type !== 'TEXT'"
          :invalid="Boolean(errorOf(group, item.key ?? ''))"
          :inputmode="item.type === 'TEXT' ? 'text' : 'decimal'"
          @update:model-value="(value) => setValue(group, item.key ?? '', value)"
        />
        <span v-if="item.unit" class="app-unit">{{ item.unit }}</span>
      </template>
    </AppField>
  </AppGroup>
</template>

<script setup lang="ts">
/** 通用参数表单：债券、技术指标与警示参数的分组渲染、校验及独立保存状态 */
import { computed, onMounted, reactive, ref } from 'vue'
import AppField from '@/ui/AppField.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import AppSwitch from '@/ui/AppSwitch.vue'
import { overview as overviewApi, save as saveApi } from '@/api/settingController'
import { list as listBondApi } from '@/api/bondController'
import { GROUP_ICONS, type SettingChange } from './settingShared'

/** 当前激活的分组，仅 BOND / INDICATOR / ALERT 由本组件渲染 */
const props = defineProps<{ group: string }>()

/** 待保存的分组，values 是「参数键 → 参数值」的键值表 */
interface SettingGroupPayload {
  group: string
  values: Record<string, string>
}

/** 参数分组名称集合，只有全局分组走 /setting 接口 */
const PARAM_GROUPS = ['BOND', 'INDICATOR', 'ALERT'] as const

/** 分组数据，来自生成的 SettingGroupVO */
const groups = ref<API.SettingGroupVO[]>([])

/** 编辑中的值，键为「分组.字段」 */
const draft = reactive<Record<string, string>>({})

/** 服务端的原始值，用于算脏值与改动对照 */
const baseline = reactive<Record<string, string>>({})

/** 字段级错误，键为「分组.字段」 */
const errors = reactive<Record<string, string>>({})

/** 无字段名的错误，提到页面顶部展示 */
const topError = ref('')

/** 保存中 */
const saving = ref(false)

/** 生效说明，来自参数总览 */
const effectiveNote = ref('')

/** 债券监控对象，只用来说明这组参数管几只 */
const bondWatch = ref<API.BondMonitorVO[]>([])

/** 当前显示的分组元信息 */
const activeGroupMeta = computed(() => groups.value.find((item) => item.group === props.group))

/** 键拼装 */
function keyOf(group: string, field: string): string {
  return `${group}.${field}`
}

/** 按分组取字段列表 */
function itemsOf(group: string): API.SettingItemVO[] {
  return groups.value.find((item) => item.group === group)?.items ?? []
}

/** 脏值数量，只算全局分组 */
const dirtyCount = computed(() => {
  let count = 0
  Object.keys(draft).forEach((key) => {
    if (draft[key] !== baseline[key]) {
      count++
    }
  })
  return count
})

/** 错误条数 */
const errorCount = computed(() => Object.keys(errors).length)

/** 第一条错误文案 */
const firstError = computed(() => Object.values(errors)[0] ?? '')

/** 改动清单，用于右栏对照 */
const changes = computed<SettingChange[]>(() => {
  const list: SettingChange[] = []
  groups.value.forEach((group) => {
    ;(group.items ?? []).forEach((item) => {
      const key = keyOf(group.group ?? '', item.key ?? '')
      if (draft[key] !== undefined && draft[key] !== baseline[key]) {
        list.push({
          label: item.label ?? '',
          from: baseline[key] || '（未设置）',
          to: draft[key] || '（空）',
          invalid: Boolean(errors[key]),
        })
      }
    })
  })
  return list
})

/** 把草稿与基线一起写入服务端当前显示值，配置是否 customized 不参与脏值比较 */
function seed(next: API.SettingGroupVO[]): void {
  groups.value = next
  Object.keys(draft).forEach((key) => delete draft[key])
  Object.keys(baseline).forEach((key) => delete baseline[key])
  next.forEach((group) => {
    ;(group.items ?? []).forEach((item) => {
      const key = keyOf(group.group ?? '', item.key ?? '')
      draft[key] = item.value ?? ''
      baseline[key] = item.value ?? ''
    })
  })
}

/** 拉取通用参数和生效说明，失败时保留上次成功的结果 */
async function loadOverview(): Promise<void> {
  topError.value = ''
  const overviewResult = await overviewApi()
  const overview = overviewResult.data ?? {}
  seed(overview.groups ?? [])
  effectiveNote.value = overview.effectiveNote ?? ''
}

/** 拉取债券监控对象，用于说明这组参数管几只 */
async function loadBondWatch(): Promise<void> {
  try {
    const result = await listBondApi()
    bondWatch.value = [...(result.data?.items ?? []), ...(result.data?.idleItems ?? [])]
  } catch {
    // 读不到债券持仓只影响数量说明，保留上次结果
  }
}

/** 收集待保存的分组，只提交变过的字段 */
function collectPayload(): SettingGroupPayload[] {
  const payload: SettingGroupPayload[] = []
  PARAM_GROUPS.forEach((groupName) => {
    const values: Record<string, string> = {}
    itemsOf(groupName).forEach((item) => {
      const key = keyOf(groupName, item.key ?? '')
      if (draft[key] !== baseline[key]) {
        values[item.key ?? ''] = draft[key] ?? ''
      }
    })
    if (Object.keys(values).length > 0) {
      payload.push({ group: groupName, values })
    }
  })
  return payload
}

/** 把字段级错误摊平到 errors，无字段名的归到顶部 */
function collectErrors(list: API.SettingFieldError[]): void {
  list.forEach((item) => {
    if (item.field) {
      errors[keyOf(item.group ?? '', item.field)] = item.message ?? '参数不合法'
    } else {
      topError.value = item.message ?? '参数不合法'
    }
  })
}

/** 保存变过的全局参数，成功返回 true，服务端拒绝时保留草稿与错误 */
async function save(): Promise<boolean> {
  Object.keys(errors).forEach((key) => delete errors[key])
  const payload = collectPayload()
  if (payload.length === 0) {
    return true
  }
  saving.value = true
  const submitted: Record<string, string> = {}
  payload.forEach((group) => {
    Object.entries(group.values).forEach(([field, value]) => {
      submitted[keyOf(group.group, field)] = value
    })
  })
  try {
    const body: API.SettingBatchSaveRequest = {
      groups: payload.map((item) => ({
        group: item.group,
        values: item.values,
      })),
    }
    const saveResult = await saveApi(body)
    const result = saveResult.data ?? {}
    if (result.ok) {
      Object.entries(submitted).forEach(([key, value]) => {
        baseline[key] = value
      })
      effectiveNote.value = result.effectiveNote ?? effectiveNote.value
      return true
    }
    collectErrors(result.errors ?? [])
    return false
  } finally {
    saving.value = false
  }
}

/** 单组恢复默认后只刷新该组，不覆盖其他分组尚未保存的草稿 */
async function reloadGroup(group: string): Promise<void> {
  const overview = (await overviewApi()).data ?? {}
  const fresh = (overview.groups ?? []).find((item) => item.group === group)
  if (fresh) {
    groups.value = groups.value.map((item) => (item.group === group ? fresh : item))
    ;(fresh.items ?? []).forEach((item) => {
      const key = keyOf(group, item.key ?? '')
      draft[key] = item.value ?? ''
      baseline[key] = item.value ?? ''
    })
  }
  effectiveNote.value = overview.effectiveNote ?? ''
  Object.keys(errors).forEach((key) => {
    if (key.startsWith(`${group}.`)) {
      delete errors[key]
    }
  })
}

/** 放弃修改，回到基线并清掉错误 */
function discard(): void {
  Object.keys(draft).forEach((key) => {
    if (baseline[key] !== undefined) {
      draft[key] = baseline[key]
    }
  })
  Object.keys(errors).forEach((key) => delete errors[key])
}

/** 输入框的错误提示 */
function errorOf(group: string, field: string): string | undefined {
  return errors[keyOf(group, field)]
}

/** 字段值读写 */
function valueOf(group: string, field: string): string {
  return draft[keyOf(group, field)] ?? ''
}

/** 写入字段值 */
function setValue(group: string, field: string, value: string): void {
  draft[keyOf(group, field)] = value
}

onMounted(() => {
  void loadBondWatch()
})

defineExpose({
  saving,
  dirtyCount,
  errorCount,
  firstError,
  topError,
  changes,
  effectiveNote,
  loadOverview,
  reloadGroup,
  loadBondWatch,
  save,
  discard,
})
</script>

<style scoped>
.app-unit {
  flex: none;
  font-size: 11px;
  color: var(--t4);
}

.app-hint {
  margin: 8px 0 6px;
  padding: 9px 12px;
  border-radius: 8px;
  background: var(--s2);
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--t3);
}
</style>
