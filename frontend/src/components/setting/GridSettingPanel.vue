<template>
  <AppGroup
    v-if="active"
    title="网格监控对象"
    code="WATCH"
    :meta="gridWatch.length ? `${gridWatch.length} 只持仓` : '当前无持仓标的'"
    :meta-ok="!gridBlocked.length"
  >
    <template #icon>
      <span v-html="GROUP_ICONS.GRID" />
    </template>

    <div v-if="!gridWatch.length" class="app-listempty">
      当前没有持有中的标的。网格按标的划格子，先把标的录入持仓，这里才会列出它。
    </div>

    <div v-else class="app-pick">
      <button
        v-for="row in gridWatch"
        :key="row.varietyKey"
        type="button"
        class="app-pick__item"
        :class="{ 'app-pick__item--on': selectedGrid === row.varietyKey }"
        @click="selectGrid(row)"
      >
        <span class="app-pick__nm">{{ row.varietyName ?? row.varietyKey }}</span>
        <span class="app-pick__cd">{{ row.varietyCode }}</span>
        <span class="app-pick__tag" :class="gridTagClass(row)">
          {{ gridTagText(row) }}
        </span>
      </button>
    </div>

    <template v-if="gridDetail">
      <div class="app-spec">
        <div class="app-spec__row">
          <span class="app-spec__k">价格口径</span>
          <span class="app-spec__v">
            {{ gridDetail.basisLabel ?? '—' }}
            <span v-if="gridDetail.proxySymbol" class="app-spec__sub">
              对标 {{ gridDetail.proxySymbol }}
            </span>
          </span>
        </div>
        <div class="app-spec__row">
          <span class="app-spec__k">当前价</span>
          <span class="app-spec__v app-spec__v--num">
            <template v-if="gridDetail.currentPrice != null">
              {{ plain(gridDetail.currentPrice, 4) }} 元
              <span class="app-spec__sub">
                {{ gridDetail.priceDate ?? '' }} · {{ gridDetail.priceSource ?? '' }}
              </span>
            </template>
            <template v-else>取不到</template>
          </span>
        </div>
        <div v-if="gridDetail.positionNote" class="app-spec__row">
          <span class="app-spec__k">区间位置</span>
          <span
            class="app-spec__v"
            :class="{ 'app-spec__v--warn': gridDetail.position !== 'INSIDE' }"
          >
            {{ gridDetail.positionNote }}
          </span>
        </div>
        <div v-if="gridDetail.customized === false" class="app-spec__row">
          <span class="app-spec__k">配置状态</span>
          <span class="app-spec__v app-spec__v--warn"> 还没划格子，网格对这只不生效 </span>
        </div>
        <ul v-if="gridDetail.paramIssues?.length" class="app-spec__why">
          <li v-for="(issue, index) in gridDetail.paramIssues" :key="index">
            {{ issue }}
          </li>
        </ul>
      </div>

      <div class="app-dividend-form">
        <AppField
          label="价格下界"
          description="格子区间的下沿，价格跌破后没有可买的线"
          :error="gridError('lowerBound')"
        >
          <AppInput
            :model-value="gridDraft.lowerBound"
            :numeric="true"
            :invalid="Boolean(gridError('lowerBound'))"
            inputmode="decimal"
            placeholder="1.57"
            @update:model-value="gridDraft.lowerBound = $event"
          />
          <span class="app-unit">元</span>
        </AppField>
        <AppField
          label="价格上界"
          description="格子区间的上沿，必须大于下界"
          :error="gridError('upperBound')"
        >
          <AppInput
            :model-value="gridDraft.upperBound"
            :numeric="true"
            :invalid="Boolean(gridError('upperBound'))"
            inputmode="decimal"
            placeholder="1.66"
            @update:model-value="gridDraft.upperBound = $event"
          />
          <span class="app-unit">元</span>
        </AppField>
        <AppField
          label="格子大小"
          description="相邻网格线的价格间距，按上下界至少要能划出两格"
          :error="gridError('step')"
        >
          <AppInput
            :model-value="gridDraft.step"
            :numeric="true"
            :invalid="Boolean(gridError('step'))"
            inputmode="decimal"
            placeholder="0.02"
            @update:model-value="gridDraft.step = $event"
          />
          <span class="app-unit">元</span>
        </AppField>
        <AppField
          label="每格金额"
          description="价格穿越一条网格线时建议买卖的金额"
          :error="gridError('amountPerGrid')"
        >
          <AppInput
            :model-value="gridDraft.amountPerGrid"
            :numeric="true"
            :invalid="Boolean(gridError('amountPerGrid'))"
            inputmode="decimal"
            placeholder="40"
            @update:model-value="gridDraft.amountPerGrid = $event"
          />
          <span class="app-unit">元</span>
        </AppField>
      </div>

      <div class="app-actions">
        <AppButton variant="primary" :disabled="gridSaving" @click="saveGridRow">
          {{ gridSaving ? '保存中…' : '保存这只的格子' }}
        </AppButton>
        <AppButton :disabled="gridDetail.customized === false" @click="clearGridRow">
          清除这只的格子
        </AppButton>
        <span v-if="gridSavedNote" class="app-actions__picked">{{ gridSavedNote }}</span>
        <span v-if="gridLines.length" class="app-actions__lines">
          划出 {{ gridLines.length }} 条线：{{
            gridLines.map((value) => plain(value, 4)).join(' / ')
          }}
        </span>
      </div>

      <p class="app-hint">
        网格参数按标的各存一套，没有全局兜底：没划格子的标的在收盘前邮件里只列一行说明，
        不会拿别的标的的区间硬套。场外基金按跟踪 ETF 的涨跌在尾盘估净值，盘中价还会变。
      </p>
    </template>
  </AppGroup>
</template>

<script setup lang="ts">
/** 网格设置面板：按标的维护网格参数草稿、校验、网格线展示与独立保存状态 */
import { computed, onMounted, reactive, ref } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppField from '@/ui/AppField.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import { ElMessage } from '@/ui/message'
import {
  watch as gridWatchApi,
  planOf as gridPlanOfApi,
  savePlan as saveGridPlanApi,
  removePlan as removeGridPlanApi,
} from '@/api/gridController'
import { plain } from '@/utils/format'
import { GROUP_ICONS, toText, type SettingCheck } from './settingShared'

/** 当前是否显示网格分组 */
defineProps<{ active: boolean }>()

/** 网格监控对象，直接用生成层的类型 */
type GridWatch = API.GridWatchVO

/** 一只标的的网格参数草稿 */
interface GridDraft {
  lowerBound: string
  upperBound: string
  step: string
  amountPerGrid: string
}

/** 网格监控对象 */
const gridWatch = ref<GridWatch[]>([])

/** 当前选中的网格标的 */
const selectedGrid = ref('')

/** 选中标的的完整信息 */
const gridDetail = ref<GridWatch | null>(null)

/** 网格参数草稿 */
const gridDraft = reactive<GridDraft>({
  lowerBound: '',
  upperBound: '',
  step: '',
  amountPerGrid: '',
})

/** 网格字段级错误，键为字段名 */
const gridErrors = reactive<Record<string, string>>({})

/** 网格保存中 */
const gridSaving = ref(false)

/** 网格保存成功提示 */
const gridSavedNote = ref('')

/** 网格线序列，保存后从接口读回 */
const gridLines = ref<number[]>([])

/** 侧栏显示的网格监控对象数量 */
const watchCount = computed(() => gridWatch.value.length)

/** 网格的阻断项，未配置也算阻断，因为它确实不会提醒 */
const gridBlocked = computed(() =>
  gridWatch.value.filter((row) => row.customized === false || row.paramUsable === false),
)

/** 网格分组的校验清单，页面右侧逐项显示 */
const checks = computed<SettingCheck[]>(() => {
  const list: SettingCheck[] = []
  const lower = Number(gridDraft.lowerBound)
  const upper = Number(gridDraft.upperBound)
  const step = Number(gridDraft.step)
  list.push({ label: '上下界都为正数', pass: lower > 0 && upper > 0 })
  list.push({ label: '上界 > 下界', pass: Number.isFinite(upper) && upper > lower })
  list.push({
    label: '至少能划出两格',
    pass: Number.isFinite(step) && step > 0 && (upper - lower) / step >= 2,
  })
  list.push({
    label: '每格金额为正数',
    pass: isPositiveNumber(gridDraft.amountPerGrid),
  })
  return list
})

/** 判断字符串是否是正数，用于校验清单 */
function isPositiveNumber(value: string): boolean {
  const number = Number(value)
  return Number.isFinite(number) && number > 0
}

/**
 * 网格监控对象的状态标签文字
 *
 * @param row 监控对象
 * @returns 标签文字
 */
function gridTagText(row: GridWatch): string {
  if (row.customized === false) {
    return '未配置'
  }
  if (row.paramUsable === false) {
    return '参数不全'
  }
  if (row.position === 'ABOVE') {
    return '高于上界'
  }
  if (row.position === 'BELOW') {
    return '低于下界'
  }
  return '正常'
}

/**
 * 网格监控对象的状态标签样式
 *
 * @param row 监控对象
 * @returns 样式类
 */
function gridTagClass(row: GridWatch): string {
  if (row.customized === false || row.paramUsable === false) {
    return 'app-pick__tag--warn'
  }
  return row.position === 'INSIDE' ? 'app-pick__tag--ok' : 'app-pick__tag--warn'
}

/**
 * 拉取网格监控对象，列表本身就是选择器
 *
 * @returns 无
 */
async function loadGridWatch(): Promise<void> {
  try {
    const result = await gridWatchApi()
    gridWatch.value = result.data ?? []
    // 选中项被清仓后在列表里消失时，回退到第一只，避免详情区停在已失效的对象上
    const stillThere = gridWatch.value.some((row) => row.varietyKey === selectedGrid.value)
    if (!stillThere) {
      const first = gridWatch.value[0]
      selectedGrid.value = first?.varietyKey ?? ''
      if (first) {
        fillGridDetail(first)
      } else {
        gridDetail.value = null
      }
    } else {
      const current = gridWatch.value.find((row) => row.varietyKey === selectedGrid.value)
      if (current) {
        fillGridDetail(current)
      }
    }
  } catch {
    // 读取失败保留上次的列表与草稿
  }
}

/**
 * 把监控对象映射进网格详情与草稿
 *
 * @param row 监控对象
 * @returns 无
 */
function fillGridDetail(row: GridWatch): void {
  gridDetail.value = row
  Object.keys(gridErrors).forEach((key) => delete gridErrors[key])
  gridSavedNote.value = ''
  gridDraft.lowerBound = toText(row.lowerBound)
  gridDraft.upperBound = toText(row.upperBound)
  gridDraft.step = toText(row.step)
  gridDraft.amountPerGrid = toText(row.amountPerGrid)
  void loadGridLines(row.varietyKey ?? '')
}

/**
 * 切换选中的网格标的，顺带把它的网格线读回来
 *
 * @param row 监控对象
 * @returns 无
 */
function selectGrid(row: GridWatch): void {
  selectedGrid.value = row.varietyKey ?? ''
  fillGridDetail(row)
}

/**
 * 读回某只标的的网格线，供保存后直接看划格结果
 *
 * @param varietyKey 品种业务主键
 * @returns 无
 */
async function loadGridLines(varietyKey: string): Promise<void> {
  gridLines.value = []
  if (!varietyKey) {
    return
  }
  try {
    const plan = await gridPlanOfApi({ varietyKey })
    gridLines.value = plan.data?.lines ?? []
  } catch {
    // 读不到网格线不影响编辑，只是少一段展示
    gridLines.value = []
  }
}

/**
 * 取网格字段错误
 *
 * @param field 字段名
 * @returns 错误文案，无错误返回空串
 */
function gridError(field: string): string {
  return gridErrors[field] ?? ''
}

/**
 * 保存当前这只标的的网格参数，校验失败就地标红
 *
 * @returns 无
 */
async function saveGridRow(): Promise<void> {
  const target = gridDetail.value
  if (!target?.varietyKey) {
    return
  }
  Object.keys(gridErrors).forEach((key) => delete gridErrors[key])
  const lower = Number(gridDraft.lowerBound)
  const upper = Number(gridDraft.upperBound)
  const step = Number(gridDraft.step)
  const amount = Number(gridDraft.amountPerGrid)
  if (!Number.isFinite(lower) || lower <= 0) {
    gridErrors.lowerBound = '下界必须为正数'
  }
  if (!Number.isFinite(upper) || upper <= 0) {
    gridErrors.upperBound = '上界必须为正数'
  } else if (Number.isFinite(lower) && upper <= lower) {
    gridErrors.upperBound = '上界必须大于下界'
  }
  if (!Number.isFinite(step) || step <= 0) {
    gridErrors.step = '格子大小必须为正数'
  }
  if (!Number.isFinite(amount) || amount <= 0) {
    gridErrors.amountPerGrid = '每格金额必须为正数'
  }
  if (Object.keys(gridErrors).length > 0) {
    return
  }
  gridSaving.value = true
  try {
    const result = await saveGridPlanApi({
      varietyKey: target.varietyKey,
      lowerBound: lower,
      upperBound: upper,
      step,
      amountPerGrid: amount,
    })
    const lines = result.data?.lines ?? []
    gridLines.value = lines
    gridSavedNote.value = `已保存，可划 ${lines.length} 条网格线`
    ElMessage.success(`${target.varietyName ?? target.varietyKey} 的格子已保存`)
    await loadGridWatch()
  } catch (error) {
    // 后端也会校验，把它的问题逐条摊到字段上，避免只弹一条笼统提示
    const message = error instanceof Error ? error.message : ''
    if (message.includes('下界')) {
      gridErrors.lowerBound = message
    } else if (message.includes('上界')) {
      gridErrors.upperBound = message
    } else if (message.includes('格子')) {
      gridErrors.step = message
    } else if (message.includes('每格金额')) {
      gridErrors.amountPerGrid = message
    }
  } finally {
    gridSaving.value = false
  }
}

/**
 * 清除当前这只标的的网格参数
 *
 * @returns 无
 */
async function clearGridRow(): Promise<void> {
  const target = gridDetail.value
  if (!target?.varietyKey) {
    return
  }
  await removeGridPlanApi({ varietyKey: target.varietyKey })
  ElMessage.success('已清除这只的格子')
  await loadGridWatch()
}

onMounted(() => {
  void loadGridWatch()
})

defineExpose({
  watchCount,
  checks,
})
</script>

<style scoped>
.app-unit {
  flex: none;
  font-size: 11px;
  color: var(--t4);
}

/* ── 标的列表：本身就是选择器 ── */
.app-pick {
  display: grid;
  gap: 7px;
  padding: 12px 0 4px;
}

.app-pick__item {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 9px 12px;
  border: 1px solid var(--hair);
  border-radius: 9px;
  background: var(--s1);
  box-shadow: var(--sh-sm);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition:
    border-color 0.15s,
    background 0.15s;
}

.app-pick__item:hover {
  border-color: var(--hair-2);
  background: var(--s2);
}

.app-pick__item--on {
  border-color: var(--acc-line);
  background: var(--acc-soft);
}

.app-pick__nm {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 550;
  color: var(--t1);
}

.app-pick__cd {
  flex: none;
  font-variant-numeric: tabular-nums;
  font-size: 10.5px;
  color: var(--t4);
}

.app-pick__tag {
  flex: none;
  margin-left: auto;
  padding: 1px 7px;
  border-radius: 4px;
  font-size: 10px;
  font-weight: 650;
  white-space: nowrap;
}

.app-pick__tag--ok {
  background: var(--dn-soft);
  color: var(--dn);
}

.app-pick__tag--warn {
  background: color-mix(in oklab, var(--warn) 14%, transparent);
  color: var(--warn);
}

/* ── 选中标的的详情 ── */
.app-spec {
  margin-top: 12px;
  padding: 11px 14px;
  border: 1px solid var(--hair);
  border-radius: 10px;
  background: var(--s2);
}

.app-spec__row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 5px 0;
  font-size: 11.5px;
}

.app-spec__k {
  flex: none;
  width: 74px;
  color: var(--t4);
}

.app-spec__v {
  min-width: 0;
  color: var(--t2);
  line-height: 1.6;
}

.app-spec__v--num {
  font-variant-numeric: tabular-nums;
  color: var(--t1);
}

.app-spec__v--warn {
  color: var(--warn);
}

.app-spec__sub {
  display: block;
  margin-top: 2px;
  font-size: 10.5px;
  color: var(--t4);
}

.app-spec__why {
  margin: 6px 0 0;
  padding-left: 16px;
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--warn);
}

/* ── 逐只参数表单 ── */
.app-dividend-form {
  margin-top: 4px;
}

.app-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 9px;
  padding: 13px 0 4px;
}

.app-actions__picked {
  font-size: 11px;
  color: var(--dn);
}

.app-actions__lines {
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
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

.app-listempty {
  padding: 18px 0;
  text-align: center;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t4);
}
</style>
