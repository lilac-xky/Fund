<template>
  <AppGroup
    v-if="active"
    title="红利监控对象"
    code="WATCH"
    :meta="dividendWatch.length ? `${dividendWatch.length} 只持仓` : '当前无红利持仓'"
    :meta-ok="!dividendBlocked.length"
  >
    <template #icon>
      <span v-html="GROUP_ICONS.DIVIDEND" />
    </template>

    <div v-if="!dividendWatch.length" class="app-listempty">
      当前没有持有中的红利基金。请在持仓页把基金类型确认为「红利」并登记跟踪指数，
      这里才会列出它参与加减仓建议。
    </div>

    <div v-else class="app-pick">
      <button
        v-for="row in dividendWatch"
        :key="row.varietyKey"
        type="button"
        class="app-pick__item"
        :class="{ 'app-pick__item--on': selectedDividend === row.varietyKey }"
        @click="selectDividend(row)"
      >
        <span class="app-pick__nm">{{ row.varietyName ?? row.varietyKey }}</span>
        <span class="app-pick__cd">{{ row.varietyCode }}</span>
        <span class="app-pick__tag" :class="dividendTagClass(row)">
          {{ dividendTagText(row) }}
        </span>
      </button>
    </div>

    <!-- 选中这只之后的详情：跟踪指数 → 股息率 → 它自己的参数 -->
    <template v-if="dividendDetail">
      <div class="app-spec">
        <div class="app-spec__row">
          <span class="app-spec__k">跟踪指数</span>
          <span class="app-spec__v">
            {{ dividendDetail.indexCode ?? '未登记' }}
            <template v-if="dividendDetail.indexName"> · {{ dividendDetail.indexName }} </template>
          </span>
        </div>
        <div class="app-spec__row">
          <span class="app-spec__k">当前股息率</span>
          <span class="app-spec__v app-spec__v--num">
            <template v-if="dividendDetail.dividendYield != null">
              {{ plain(dividendDetail.dividendYield, 4) }}%
              <span class="app-spec__sub">
                数据 {{ dividendDetail.dataDate ?? '—' }}
                <template v-if="dividendDetail.ageDays != null">
                  · 距今 {{ dividendDetail.ageDays }} 天
                </template>
              </span>
              <span v-if="dividendDetail.stale" class="app-pill app-pill--warn app-spec__pill">
                已过期
              </span>
            </template>
            <template v-else>
              <span class="app-spec__missing">尚无股息率数据</span>
            </template>
          </span>
        </div>

        <!-- 从有数据的那天画到现在：只给最新一期看不出「现在算高还是算低」 -->
        <div v-if="dividendDetail.dividendYield != null" class="app-spec__row app-spec__row--trend">
          <span class="app-spec__k">股息率走势</span>
          <span class="app-spec__v app-spec__v--trend">
            <template v-if="dividendSeries.length >= 2">
              <DividendTrendChart :series="dividendSeries" />
              <span class="app-spec__sub">
                {{ dividendSeriesNote }}
                · 鼠标移到线上看某一天的股息率
              </span>
            </template>
            <span v-else-if="dividendSeriesLoading" class="app-spec__sub"> 读取走势… </span>
            <span v-else class="app-spec__sub">
              {{
                dividendSeries.length === 1
                  ? `库里只有 1 期（${dividendSeries[0]?.date ?? '—'}），还画不出走势`
                  : '走势取不到，数值与日期仍以上面为准'
              }}
            </span>
          </span>
        </div>
        <div class="app-spec__row">
          <span class="app-spec__k">当前持有</span>
          <span class="app-spec__v app-spec__v--num">
            <template v-if="dividendDetail.currentAmount != null">
              {{ money(dividendDetail.currentAmount) }} 元
            </template>
            <template v-else>取不到</template>
            <span v-if="dividendDetail.amountSource" class="app-spec__sub">
              {{ dividendDetail.amountSource }}
            </span>
          </span>
        </div>
        <div class="app-spec__row">
          <span class="app-spec__k">按当前参数</span>
          <span class="app-spec__v">
            {{ dividendDetail.actionLabel ?? '—' }}
            <template v-if="dividendDetail.suggestAmount != null">
              · {{ money(dividendDetail.suggestAmount) }} 元
            </template>
          </span>
        </div>
        <ul v-if="dividendDetail.reasons?.length" class="app-spec__why">
          <li v-for="(reason, index) in dividendDetail.reasons" :key="index">
            {{ reason }}
          </li>
        </ul>
      </div>

      <!-- 股息率缺失时的两条补数入口 -->
      <div v-if="dividendDetail.dividendYield == null" class="app-fix">
        <div class="app-fix__bar">
          <b>这只基金缺股息率</b>
          <span class="app-fix__note">
            {{ fixHint }}
          </span>
        </div>
        <div class="app-fix__acts">
          <AppButton :disabled="refreshing" @click="refreshDividendOf(dividendDetail)">
            {{ refreshing ? '刷新中…' : '立即刷新股息率' }}
          </AppButton>
          <AppButton @click="openManual(dividendDetail)">
            {{ manualOpen ? '收起手工录入' : '手工录入' }}
          </AppButton>
          <span v-if="manualBlocked" class="app-fix__blocked">{{ manualBlocked }}</span>
        </div>

        <div v-if="manualOpen" class="app-manual">
          <label class="app-manual__f">
            <span>数据日期</span>
            <input v-model="manualDraft.dataDate" type="date" class="app-manual__in" />
          </label>
          <label class="app-manual__f">
            <span>股息率 %</span>
            <input
              v-model="manualDraft.dividendYield"
              inputmode="decimal"
              class="app-manual__in app-manual__in--num"
              placeholder="如 4.94"
            />
          </label>
          <label class="app-manual__f">
            <span>指数全称</span>
            <input v-model="manualDraft.indexName" class="app-manual__in" placeholder="可留空" />
          </label>
          <AppButton variant="primary" :disabled="manualSaving" @click="submitManual">
            {{ manualSaving ? '提交中…' : '写入' }}
          </AppButton>
        </div>
        <p class="app-hint">
          数据日期必须填真实日期，不允许默认今天：一份三周前抄来的数字若标成今天，
          加减仓就会依据过期数据下单。
        </p>
      </div>

      <!-- 这只基金自己的股息率阶梯：每档写「这个股息率下该持有多少钱」 -->
      <div class="app-ladder">
        <div class="app-ladder__head">
          <div>
            <b>股息率阶梯</b>
            <span class="app-ladder__tip">
              每档写「这个股息率下我该持有多少钱」。股息率越高越便宜，持有越多；
              最低一档就是永远不卖的保底底仓。
            </span>
          </div>
          <div class="app-ladder__acts">
            <AppButton :disabled="dividendDraft.ladder.length >= 12" @click="addRung">
              {{ dividendDraft.ladder.length ? '加一档' : '开始填第一档' }}
            </AppButton>
            <AppButton
              v-if="dividendDraft.ladder.length"
              :disabled="dividendDraft.ladder.length <= 2"
              @click="removeRung"
            >
              删最低一档
            </AppButton>
          </div>
        </div>

        <!-- 未配置时不预填任何数字，避免把系统的猜测当成使用者的决定 -->
        <div v-if="!dividendDraft.ladder.length" class="app-ladder__empty">
          这只基金还没有股息率阶梯。
          <span class="app-ladder__empty-tip">
            系统不会替你猜阈值——当前股息率
            {{
              dividendDetail.dividendYield != null
                ? plain(dividendDetail.dividendYield, 4) + '%'
                : '未知'
            }}
            只能说明「今天贵不贵」，判断不了「该在多少买」。点「开始填第一档」自己定。
          </span>
        </div>

        <div v-else class="app-ladder__grid">
          <div v-for="(rung, index) in dividendDraft.ladder" :key="index" class="app-ladder__row">
            <span class="app-ladder__no">
              {{
                index === 0
                  ? '最高'
                  : index === dividendDraft.ladder.length - 1
                    ? '保底'
                    : index + 1
              }}
            </span>
            <label class="app-ladder__f">
              <span>股息率</span>
              <input
                v-model="rung.yield"
                inputmode="decimal"
                class="app-ladder__in"
                placeholder="5.50"
              />
              <span class="app-ladder__u">%</span>
            </label>
            <span class="app-ladder__arw">→</span>
            <label class="app-ladder__f">
              <span>应持有</span>
              <input
                v-model="rung.amount"
                inputmode="decimal"
                class="app-ladder__in app-ladder__in--wide"
                placeholder="80000"
              />
              <span class="app-ladder__u">元</span>
            </label>
            <button
              v-if="dividendDraft.ladder.length > 2"
              type="button"
              class="app-ladder__del"
              @click="removeRungAt(index)"
            >
              删除
            </button>
          </div>
        </div>

        <div v-if="ladderPreview.length" class="app-ladder__preview">
          <span class="app-ladder__pv">
            仓位上限 {{ money(ladderPreview[0]?.amount) }} 元 · 保底
            {{ money(ladderPreview[ladderPreview.length - 1]?.amount) }} 元
          </span>
          <span class="app-ladder__pv">
            当前股息率
            {{
              dividendDetail.dividendYield != null
                ? plain(dividendDetail.dividendYield, 4) + '%'
                : '未知'
            }}
            <template v-if="hitPreview"> → 应持有 {{ money(hitPreview.amount) }} 元 </template>
          </span>
        </div>

        <ul v-if="ladderErrors.length" class="app-ladder__err">
          <li v-for="(issue, index) in ladderErrors" :key="index">{{ issue }}</li>
        </ul>
      </div>

      <div class="app-actions">
        <AppButton variant="primary" :disabled="dividendSaving" @click="saveDividendRow">
          {{ dividendSaving ? '保存中…' : '保存这只的阶梯' }}
        </AppButton>
        <AppButton
          :disabled="!dividendDetail.paramUsable && !hasDividendParam"
          @click="clearDividendRow"
        >
          清除这只的配置
        </AppButton>
        <span v-if="dividendSavedNote" class="app-actions__picked">
          {{ dividendSavedNote }}
        </span>
      </div>

      <p class="app-hint">
        同一指数的不同基金（如 A/C 类，或跟踪同一指数但管理不同的两只）各自持有各自的一套阶梯：
        改这只不影响那只，金额也不是合计口径。
      </p>
    </template>
  </AppGroup>
</template>

<script setup lang="ts">
/** 红利设置面板：按标的维护监控对象、股息率补数、阶梯草稿与保存状态 */
import { computed, onMounted, reactive, ref, watch } from 'vue'
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { ElMessage } from '@/ui/message'
import {
  watch as dividendWatchApi,
  savePlan as saveDividendPlanApi,
  removePlan as removeDividendPlanApi,
} from '@/api/dividendAdviceController'
import {
  list as listDividendSeriesApi,
  refresh as refreshDividendApi,
  manual as saveDividendManualApi,
} from '@/api/indexDividendController'
import { money, plain } from '@/utils/format'
import DividendTrendChart from './DividendTrendChart.vue'
import { GROUP_ICONS, toText, type SettingCheck } from './settingShared'
import type { DividendTrendPoint } from '@/services/dividendChart'

/** 当前是否显示红利分组 */
defineProps<{ active: boolean }>()

/** 红利监控对象，直接用生成层的类型 */
type DividendWatch = API.DividendWatchVO

/** 阶梯一档的草稿，数值都按字符串存以复用输入框 */
interface RungDraft {
  /** 股息率门槛，百分点 */
  yield: string
  /** 该档应持有金额，元 */
  amount: string
}

/** 一只基金的红利阶梯草稿，按股息率降序 */
interface DividendDraft {
  ladder: RungDraft[]
}

/** 手工录入股息率的草稿 */
interface ManualDraft {
  dataDate: string
  dividendYield: string
  indexName: string
}

/** 红利监控对象 */
const dividendWatch = ref<DividendWatch[]>([])

/** 当前选中的红利基金 */
const selectedDividend = ref('')

/** 选中基金的完整信息，含股息率与它自己的参数 */
const dividendDetail = ref<DividendWatch | null>(null)

/** 红利阶梯草稿，按股息率降序 */
const dividendDraft = reactive<DividendDraft>({ ladder: [] })

/** 阶梯的校验问题，逐条显示在阶梯下方 */
const ladderErrors = ref<string[]>([])

/** 红利保存中 */
const dividendSaving = ref(false)

/** 红利保存成功提示 */
const dividendSavedNote = ref('')

/** 股息率刷新中 */
const refreshing = ref(false)

/** 手工录入面板是否展开 */
const manualOpen = ref(false)

/** 手工录入草稿 */
const manualDraft = reactive<ManualDraft>({ dataDate: '', dividendYield: '', indexName: '' })

/** 手工录入提交中 */
const manualSaving = ref(false)

/** 手工录入的阻断说明，如未登记跟踪指数 */
const manualBlocked = ref('')

/** 选中基金跟踪指数的股息率序列，按日期升序，从库里最早一期开始 */
const dividendSeries = ref<DividendTrendPoint[]>([])

/** 股息率序列读取中 */
const dividendSeriesLoading = ref(false)

/** 当前在途的序列请求令牌，切标的后丢弃旧结果 */
let dividendSeriesToken = 0

/** 红利的阻断项，用于分组右上角状态 */
const dividendBlocked = computed(() => dividendWatch.value.filter((row) => row.usable === false))

/** 能正常参与建议的红利基金数 */
const usableCount = computed(() => dividendWatch.value.filter((row) => row.usable !== false).length)

/** 侧栏显示的红利监控对象数量 */
const watchCount = computed(() => dividendWatch.value.length)

/** 选中基金是否已有保存过的参数 */
const hasDividendParam = computed(() => Boolean(dividendDetail.value?.paramUsable))

/** 缺股息率时的说明，把「刷新」与「手工」两条路说清 */
const fixHint = computed(() => {
  const detail = dividendDetail.value
  if (!detail) {
    return ''
  }
  if (!detail.indexCode) {
    return '这只基金没有登记跟踪指数，先到持仓页把指数补上，否则取不到任何股息率'
  }
  return `股息率来自跟踪指数 ${detail.indexCode}。先试自动抓取，抓不到（国证系列常见）时用手工录入，数据日期必须如实填写`
})

/** 走势首末期与区间，画了线必须同时给出它覆盖的日期范围 */
const dividendSeriesNote = computed(() => {
  const series = dividendSeries.value
  const first = series[0]
  const last = series[series.length - 1]
  if (!first || !last) {
    return ''
  }
  const values = series.map((point) => point.yieldValue)
  const low = Math.min(...values)
  const high = Math.max(...values)
  if (low === high) {
    return `${series.length} 期 · ${first.date} 起 · 全段一致 ${plain(low, 4)}%`
  }
  const change = last.yieldValue - first.yieldValue
  return `${series.length} 期 · ${first.date} 起 · 区间 ${plain(low, 4)}% ~ ${plain(high, 4)}%，较首期 ${
    change > 0 ? '+' : ''
  }${plain(change, 4)} 个百分点`
})

/** 成对读出阶梯草稿的数值，非法值给 0 便于逐项判断 */
const parsedLadder = computed(() =>
  dividendDraft.ladder.map((row) => ({
    // 空串不能当 0：否则空行会被判成「股息率 0」，单调性校验全部失真
    yield: Number(row.yield),
    amount: Number(row.amount),
    filled: row.yield.trim() !== '' && row.amount.trim() !== '',
  })),
)

/** 按股息率降序排好的阶梯，用于预览 */
const ladderPreview = computed(() =>
  parsedLadder.value
    .filter((row) => row.filled && Number.isFinite(row.yield) && Number.isFinite(row.amount))
    .map((row) => ({ yield: row.yield, amount: row.amount }))
    .sort((left, right) => right.yield - left.yield),
)

/** 当前股息率命中的那一档，用于告诉使用者「现在该持多少」 */
const hitPreview = computed(() => {
  const rows = ladderPreview.value
  const yieldValue = dividendDetail.value?.dividendYield
  if (!rows.length || yieldValue == null) {
    return null
  }
  return rows.find((row) => yieldValue >= row.yield) ?? rows[rows.length - 1] ?? null
})

/** 红利分组的校验清单，页面右侧逐项显示 */
const checks = computed<SettingCheck[]>(() => {
  const list: SettingCheck[] = []
  const rows = parsedLadder.value
  const filled = rows.filter((row) => row.filled)
  list.push({
    label: '至少两档且都已填',
    pass: filled.length >= 2 && filled.length === rows.length,
  })
  list.push({
    label: '股息率逐档递减',
    pass:
      filled.length >= 2 && filled.every((row, i) => i === 0 || row.yield < filled[i - 1]!.yield),
  })
  list.push({
    label: '金额随股息率递减',
    pass:
      filled.length >= 2 && filled.every((row, i) => i === 0 || row.amount < filled[i - 1]!.amount),
  })
  list.push({ label: '最低档即保底，金额为正', pass: (filled.at(-1)?.amount ?? 0) > 0 })
  return list
})

/**
 * 红利监控对象的状态标签文字
 *
 * @param row 监控对象
 * @returns 标签文字
 */
function dividendTagText(row: DividendWatch): string {
  if (row.paramUsable === false) {
    return hasRowParam(row) ? '参数不全' : '未配置'
  }
  if (row.dividendYield == null) {
    return '缺股息率'
  }
  if (row.stale) {
    return '数据过期'
  }
  return row.actionLabel ?? '正常'
}

/**
 * 红利监控对象的状态标签样式
 *
 * @param row 监控对象
 * @returns 样式类
 */
function dividendTagClass(row: DividendWatch): string {
  if (row.paramUsable === false) {
    return 'app-pick__tag--warn'
  }
  if (row.dividendYield == null || row.stale) {
    return 'app-pick__tag--warn'
  }
  return 'app-pick__tag--ok'
}

/**
 * 判断这只基金是否存过阶梯，用于区分「未配置」与「配了但有问题」
 *
 * @param row 监控对象
 * @returns 存过阶梯返回 true
 */
function hasRowParam(row: DividendWatch): boolean {
  return Boolean(row.ladder?.length)
}

/**
 * 拉取红利监控对象，参数按标的各存一套，列表本身就是选择器
 *
 * @returns 无
 */
async function loadWatch(): Promise<void> {
  try {
    const result = await dividendWatchApi()
    dividendWatch.value = result.data ?? []
    // 选中项被清仓后在列表里消失时，回退到第一只，避免详情区停在已失效的对象上
    const stillThere = dividendWatch.value.some((row) => row.varietyKey === selectedDividend.value)
    if (!stillThere) {
      const first = dividendWatch.value[0]
      selectedDividend.value = first?.varietyKey ?? ''
      if (first) {
        fillDividendDetail(first)
      } else {
        dividendDetail.value = null
      }
    } else {
      const current = dividendWatch.value.find((row) => row.varietyKey === selectedDividend.value)
      if (current) {
        fillDividendDetail(current)
      }
    }
  } catch {
    // 读取失败保留上次的列表与草稿
  }
}

/**
 * 把监控对象映射进红利详情与草稿，已有参数才填，没配过时留空等使用者填
 *
 * @param row 监控对象
 * @returns 无
 */
function fillDividendDetail(row: DividendWatch): void {
  dividendDetail.value = row
  ladderErrors.value = []
  dividendSavedNote.value = ''
  manualOpen.value = false
  manualBlocked.value = ''
  manualDraft.dataDate = ''
  manualDraft.dividendYield = ''
  manualDraft.indexName = row.indexName ?? ''
  const ladder = row.ladder ?? []
  dividendDraft.ladder = ladder.map((rung) => ({
    yield: toText(rung.yield),
    amount: toText(rung.amount),
  }))
  void loadDividendSeries(row.indexCode ?? '')
}

/**
 * 读取跟踪指数的全部股息率期数，按日期升序，供走势从最早一期画起
 *
 * @param indexCode 跟踪指数代码，为空时清空走势
 * @returns 无
 */
async function loadDividendSeries(indexCode: string): Promise<void> {
  const token = ++dividendSeriesToken
  dividendSeries.value = []
  if (!indexCode) {
    dividendSeriesLoading.value = false
    return
  }
  dividendSeriesLoading.value = true
  try {
    const result = await listDividendSeriesApi({ indexCode })
    if (token !== dividendSeriesToken) {
      return
    }
    // 后端按期数策略给序列，这里只负责剔掉缺值并转成升序
    const series: DividendTrendPoint[] = []
    for (const row of result.data?.[0]?.history ?? []) {
      if (!row.dataDate || row.dividendYield == null) {
        continue
      }
      series.push({ date: row.dataDate, yieldValue: Number(row.dividendYield) })
    }
    series.sort((left, right) => left.date.localeCompare(right.date))
    dividendSeries.value = series
  } catch {
    // 走势失败不影响股息率数值本身，静默后由页面提示「走势取不到」
    if (token === dividendSeriesToken) {
      dividendSeries.value = []
    }
  } finally {
    if (token === dividendSeriesToken) {
      dividendSeriesLoading.value = false
    }
  }
}

/**
 * 从一个空的三档骨架开始，不预填任何数字
 *
 * @returns 三档空草稿
 */
function blankLadder(): RungDraft[] {
  return [
    { yield: '', amount: '' },
    { yield: '', amount: '' },
    { yield: '', amount: '' },
  ]
}

/**
 * 追加一档，从最高档往上加；空骨架时先给三行
 *
 * @returns 无
 */
function addRung(): void {
  const rows = dividendDraft.ladder
  if (!rows.length) {
    dividendDraft.ladder = blankLadder()
    return
  }
  const top = rows[0]
  if (!top) {
    return
  }
  rows.unshift({ yield: '', amount: '' })
}

/**
 * 删除最低一档，保底随之上移
 *
 * @returns 无
 */
function removeRung(): void {
  if (dividendDraft.ladder.length > 2) {
    dividendDraft.ladder.pop()
  }
}

/**
 * 删除指定档位
 *
 * @param index 下标
 * @returns 无
 */
function removeRungAt(index: number): void {
  if (dividendDraft.ladder.length > 2) {
    dividendDraft.ladder.splice(index, 1)
  }
}

/**
 * 切换选中的红利基金，detail 直接来自列表，不再额外请求参数接口
 *
 * @param row 监控对象
 * @returns 无
 */
function selectDividend(row: DividendWatch): void {
  selectedDividend.value = row.varietyKey ?? ''
  fillDividendDetail(row)
}

/**
 * 保存当前这只基金的红利参数，校验失败就地标红，不提交到后端
 *
 * @returns 无
 */
async function saveDividendRow(): Promise<void> {
  const target = dividendDetail.value
  if (!target?.varietyKey) {
    return
  }
  ladderErrors.value = []
  const rows = parsedLadder.value
  if (!rows.length) {
    ladderErrors.value.push('还没有任何一档，请先填至少两档')
    return
  }
  if (rows.some((row) => !row.filled)) {
    ladderErrors.value.push('有档位没填完，股息率与应持有金额都要填')
    return
  }
  if (rows.length < 2) {
    ladderErrors.value.push('至少要两档，否则表达不了越跌越买')
  }
  rows.forEach((row, index) => {
    if (!Number.isFinite(row.yield) || row.yield <= 0 || row.yield > 100) {
      ladderErrors.value.push(`第 ${index + 1} 档的股息率应在 0~100 之间`)
    }
    if (!Number.isFinite(row.amount) || row.amount <= 0) {
      ladderErrors.value.push(`第 ${index + 1} 档的应持有金额必须为正数`)
    }
    if (index > 0 && row.yield >= rows[index - 1]!.yield) {
      ladderErrors.value.push(`第 ${index + 1} 档的股息率必须低于上一档`)
    }
    if (index > 0 && row.amount >= rows[index - 1]!.amount) {
      // 阶梯按股息率降序排列，所以越往下金额必须越少；写反了就成了越跌越卖
      ladderErrors.value.push(`第 ${index + 1} 档的应持有金额必须低于上一档（股息率越低持有越少）`)
    }
  })
  if (ladderErrors.value.length > 0) {
    return
  }
  dividendSaving.value = true
  try {
    await saveDividendPlanApi({
      varietyKey: target.varietyKey,
      ladder: rows.map((row) => ({ yield: row.yield, amount: row.amount })),
    })
    dividendSavedNote.value = `已保存 ${target.varietyName ?? target.varietyKey} 的阶梯`
    ElMessage.success('股息率阶梯已保存')
    await loadWatch()
  } catch (error) {
    // 后端的校验文案更具体，原样接到阶梯下方，不只弹一条笼统提示
    const message = error instanceof Error ? error.message : ''
    if (message) {
      ladderErrors.value.push(message)
    }
  } finally {
    dividendSaving.value = false
  }
}

/**
 * 清除当前这只基金的红利参数
 *
 * @returns 无
 */
async function clearDividendRow(): Promise<void> {
  const target = dividendDetail.value
  if (!target?.varietyKey) {
    return
  }
  await removeDividendPlanApi({ varietyKey: target.varietyKey })
  ElMessage.success('已清除这只的红利参数')
  await loadWatch()
}

/**
 * 刷新当前这只基金跟踪指数的股息率
 *
 * @param row 监控对象
 * @returns 无
 */
async function refreshDividendOf(row: DividendWatch): Promise<void> {
  if (!row.indexCode) {
    ElMessage.error('这只基金未登记跟踪指数，先到持仓页补上指数再来刷新')
    return
  }
  refreshing.value = true
  try {
    const result = await refreshDividendApi([row.indexCode])
    const item = result.data?.items?.[0]
    if (item?.saved) {
      ElMessage.success(`已写入 ${row.indexCode} 的股息率，数据日期 ${item.dataDate ?? '—'}`)
    } else {
      // 抓不到时把原因摆出来，并把手工录入入口提到眼前
      manualOpen.value = true
      ElMessage.error(item?.message ?? '自动抓取没有取到数据，请手工录入')
    }
    await loadWatch()
  } finally {
    refreshing.value = false
  }
}

/**
 * 打开或收起手工录入面板，未登记指数时拦下并说明
 *
 * @param row 监控对象
 * @returns 无
 */
function openManual(row: DividendWatch): void {
  if (!row.indexCode) {
    manualBlocked.value = '未登记跟踪指数，手工录入也存不到正确的指数上'
    manualOpen.value = false
    return
  }
  manualBlocked.value = ''
  manualOpen.value = !manualOpen.value
  manualDraft.indexName = row.indexName ?? ''
}

/**
 * 提交手工录入的股息率，数据日期必须由使用者如实填写
 *
 * @returns 无
 */
async function submitManual(): Promise<void> {
  const target = dividendDetail.value
  if (!target?.indexCode) {
    manualBlocked.value = '未登记跟踪指数，无法确定股息率属于哪只指数'
    return
  }
  if (!manualDraft.dataDate) {
    ElMessage.error('必须填写数据日期，否则无法判断是否过期')
    return
  }
  const yieldValue = Number(manualDraft.dividendYield)
  if (!Number.isFinite(yieldValue) || yieldValue <= 0 || yieldValue > 100) {
    ElMessage.error('股息率应在 0~100 的百分点区间内，如 4.94 表示 4.94%')
    return
  }
  manualSaving.value = true
  try {
    await saveDividendManualApi({
      indexCode: target.indexCode,
      dataDate: manualDraft.dataDate,
      dividendYield: yieldValue,
      ...(manualDraft.indexName ? { indexName: manualDraft.indexName } : {}),
    })
    ElMessage.success('股息率已写入')
    manualOpen.value = false
    await loadWatch()
  } finally {
    manualSaving.value = false
  }
}

watch(
  () => dividendDraft.ladder.map((row) => `${row.yield}|${row.amount}`).join(','),
  () => {
    // 改过阶梯就清掉上一次的报错，避免已修好的问题一直挂着
    ladderErrors.value = []
  },
)

onMounted(() => {
  void loadWatch()
})

defineExpose({
  watchCount,
  usableCount,
  checks,
})
</script>

<style scoped>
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

.app-spec__pill {
  margin-left: 6px;
}

/* 走势行单独占一行，图要有宽度才看得出形状 */
.app-spec__row--trend {
  align-items: flex-start;
  padding-top: 2px;
}

.app-spec__row--trend .app-spec__v--trend {
  flex: 1;
  min-width: 0;
}

.app-spec__missing {
  color: var(--warn);
}

.app-spec__why {
  margin: 6px 0 0;
  padding-left: 16px;
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--warn);
}

/* ── 缺股息率时的补数区 ── */
.app-fix {
  margin-top: 10px;
  padding: 12px 14px;
  border: 1px solid var(--acc-line);
  border-radius: 10px;
  background: var(--acc-soft);
}

.app-fix__bar {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 11.5px;
  color: var(--t2);
}

.app-fix__bar b {
  font-weight: 650;
  color: var(--t1);
}

.app-fix__note {
  font-size: 11px;
  line-height: 1.6;
  color: var(--t3);
}

.app-fix__acts {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 9px;
}

.app-fix__blocked {
  font-size: 11px;
  color: var(--acc);
}

.app-manual {
  display: flex;
  align-items: flex-end;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--hair);
}

.app-manual__f {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 10.5px;
  color: var(--t4);
}

.app-manual__in {
  height: 31px;
  padding: 0 9px;
  border: 1px solid var(--hair-2);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font: inherit;
  font-size: 12px;
  outline: none;
}

.app-manual__in--num {
  width: 96px;
  font-variant-numeric: tabular-nums;
}

.app-manual__in:focus {
  border-color: var(--acc);
  box-shadow: 0 0 0 3px var(--acc-glow);
}

/* ── 股息率阶梯 ── */
.app-ladder {
  margin-top: 12px;
  padding: 13px 14px;
  border: 1px solid var(--hair);
  border-radius: 10px;
  background: var(--s2);
}

.app-ladder__head {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 11px;
}

.app-ladder__head b {
  display: block;
  font-size: 12.5px;
  font-weight: 650;
  color: var(--t1);
}

.app-ladder__tip {
  display: block;
  max-width: 560px;
  margin-top: 3px;
  font-size: 10.5px;
  line-height: 1.6;
  color: var(--t4);
}

.app-ladder__acts {
  display: flex;
  flex: none;
  gap: 7px;
  margin-left: auto;
}

.app-ladder__grid {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.app-ladder__empty {
  padding: 14px 12px;
  border: 1px dashed var(--hair-2);
  border-radius: 8px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t3);
}

.app-ladder__empty-tip {
  display: block;
  margin-top: 4px;
  font-size: 10.5px;
  color: var(--t4);
}

.app-ladder__row {
  display: flex;
  align-items: flex-end;
  gap: 9px;
}

.app-ladder__no {
  flex: none;
  width: 34px;
  padding-bottom: 8px;
  font-size: 10px;
  font-weight: 650;
  color: var(--t4);
}

.app-ladder__f {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 10.5px;
  color: var(--t4);
}

.app-ladder__in {
  width: 72px;
  height: 31px;
  padding: 0 8px;
  border: 1px solid var(--hair-2);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font: inherit;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  outline: none;
}

.app-ladder__in--wide {
  width: 104px;
}

.app-ladder__in:focus {
  border-color: var(--acc);
  box-shadow: 0 0 0 3px var(--acc-glow);
}

.app-ladder__u {
  font-size: 10.5px;
  color: var(--t4);
}

.app-ladder__arw {
  padding-bottom: 9px;
  font-size: 10px;
  color: var(--t4);
}

.app-ladder__del {
  margin-bottom: 5px;
  padding: 2px 6px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--t4);
  font: inherit;
  font-size: 10.5px;
  cursor: pointer;
}

.app-ladder__del:hover {
  background: var(--s3);
  color: var(--acc);
}

.app-ladder__preview {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  margin-top: 10px;
  padding-top: 9px;
  border-top: 1px solid var(--hair);
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  color: var(--t3);
}

.app-ladder__pv {
  white-space: nowrap;
}

.app-ladder__err {
  margin: 9px 0 0;
  padding-left: 16px;
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--acc);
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

.app-hint {
  margin: 8px 0 6px;
  padding: 9px 12px;
  border-radius: 8px;
  background: var(--s2);
  font-size: 10.5px;
  line-height: 1.65;
  color: var(--t3);
}

.app-pill {
  display: inline-flex;
  align-items: center;
  height: 19px;
  padding: 0 7px;
  border-radius: 4px;
  background: var(--s3);
  color: var(--t3);
  font-size: 10px;
  font-weight: 650;
  white-space: nowrap;
}

.app-pill--warn {
  background: color-mix(in oklab, var(--warn) 14%, transparent);
  color: var(--warn);
}

.app-listempty {
  padding: 18px 0;
  text-align: center;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t4);
}
</style>
