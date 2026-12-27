<template>
  <div class="app-page">
    <div class="app-atmos">
      <div class="app-atmos__a" />
      <div class="app-atmos__b" />
    </div>

    <AppTopBar active="strategy">
      <template #status>
        {{ mailReady ? '邮件通道就绪' : '邮件通道未就绪' }}
      </template>
    </AppTopBar>

    <AppPulseBar
      :estimable-count="usableCount"
      :total-count="railTotal"
      :market-mood="mailReady ? '通道就绪' : '待配置'"
      :next-note="lastSavedAt ? `最后保存 ${lastSavedAt}` : ''"
    />

    <div class="app-body">
      <AppSideRail
        section-label="策略分组"
        :items="railItems"
        :active="activeGroup"
        footer-label="全部恢复默认"
        :footer-icon="GROUP_ICONS.ALERT"
        @select="scrollTo"
        @footer="resetOne('INDICATOR')"
      />

      <div class="app-stage">
        <main class="app-center">
          <div class="app-center__in">
            <div class="app-head">
              <div class="app-crumb">
                设置 <span class="app-crumb__sl">/</span>
                <b class="app-crumb__b">参数</b>
              </div>
              <div class="app-eyebrow">Settings</div>
              <h1 class="app-h1">参数设置</h1>
              <p class="app-lede">
                红利与网格的参数<b>按标的分开存</b>：先选一只持仓里的基金，看清它跟踪的指数与当前股息率，
                再给这只设它自己的买卖阈值与金额。指标与债券是全局参数，所有标的共用。
              </p>
            </div>

            <div v-if="loading" class="app-loading">正在读取参数…</div>

            <div v-else-if="globalError" class="app-alert">
              <svg
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="2"
                stroke-linecap="round"
              >
                <circle cx="12" cy="12" r="9.2" />
                <path d="M12 7.5v5.2M12 16.3v.2" />
              </svg>
              <span>{{ globalError }}</span>
            </div>

            <DividendSettingPanel ref="dividendPanelRef" :active="activeGroup === 'DIVIDEND'" />
            <GridSettingPanel ref="gridPanelRef" :active="activeGroup === 'GRID'" />
            <SettingGlobalForm ref="globalFormRef" :group="activeGroup" />
            <SettingMailForm ref="mailFormRef" :active="activeGroup === 'MAIL'" />

            <div class="app-notice">
              <svg
                viewBox="0 0 24 24"
                fill="none"
                stroke="currentColor"
                stroke-width="1.7"
                stroke-linecap="round"
                stroke-linejoin="round"
              >
                <circle cx="12" cy="12" r="9.2" />
                <path d="M12 11v5.4M12 7.6v.2" />
              </svg>
              <div class="app-notice__tx">
                <b>生效范围</b>
                　红利与网格按标的保存，改动只影响这一只；指标与警示参数影响午盘页的指标状态与提醒；邮件参数在下一个收件时点生效。改动在保存成功后开始使用，不回填当日已发出的邮件。
                <span v-if="effectiveNote" class="app-notice__note">{{ effectiveNote }}</span>
              </div>
            </div>
          </div>
        </main>

        <aside class="app-aside">
          <SettingSummaryAside
            :changes="changes"
            :checks="checks"
            :mail-ready="mailReady"
            :mail-note="mailNote"
            :mail-testable="mailTestable"
          />
        </aside>
      </div>
    </div>

    <AppSaveBar
      v-if="showSaveBar"
      :error-count="errorCount"
      :first-error="firstError"
      :dirty-count="dirtyCount"
      :last-saved-at="lastSavedAt"
      :saving="saving"
      primary-label="保存全部"
      kbd-hint="⌘S"
      @save="saveAll"
      @discard="discardAll"
    />

    <MessageHost />
  </div>
</template>

<script setup lang="ts">
/** 参数设置页：负责页面布局、策略分组导航，以及通用参数与邮件的跨组保存协调 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import AppPulseBar from '@/layout/AppPulseBar.vue'
import AppSaveBar from '@/layout/AppSaveBar.vue'
import AppSideRail from '@/layout/AppSideRail.vue'
import AppTopBar from '@/layout/AppTopBar.vue'
import MessageHost from '@/ui/MessageHost.vue'
import DividendSettingPanel from '@/components/setting/DividendSettingPanel.vue'
import GridSettingPanel from '@/components/setting/GridSettingPanel.vue'
import SettingGlobalForm from '@/components/setting/SettingGlobalForm.vue'
import SettingMailForm from '@/components/setting/SettingMailForm.vue'
import SettingSummaryAside from '@/components/setting/SettingSummaryAside.vue'
import {
  GROUP_ICONS,
  type DividendPanelExpose,
  type GlobalFormExpose,
  type GridPanelExpose,
  type MailFormExpose,
  type SettingChange,
  type SettingCheck,
} from '@/components/setting/settingShared'
import { reset as resetApi } from '@/api/settingController'

/** 当前激活的侧栏分组 */
const activeGroup = ref('DIVIDEND')

/** 页面加载中 */
const loading = ref(true)

/** 参数读取失败，展示在页面顶部 */
const loadError = ref('')

/** 最后保存时间 */
const lastSavedAt = ref('')

/** 正在执行保存全部 */
const savingAll = ref(false)

/** 通用参数表单引用 */
const globalFormRef = ref<GlobalFormExpose | null>(null)

/** 邮件表单引用 */
const mailFormRef = ref<MailFormExpose | null>(null)

/** 红利面板引用 */
const dividendPanelRef = ref<DividendPanelExpose | null>(null)

/** 网格面板引用 */
const gridPanelRef = ref<GridPanelExpose | null>(null)

/** 通用参数是否正在保存 */
const globalSaving = computed(() => globalFormRef.value?.saving ?? false)

/** 邮件是否正在保存 */
const mailSaving = computed(() => mailFormRef.value?.saving ?? false)

/** 保存条是否处于保存中 */
const saving = computed(() => savingAll.value || globalSaving.value || mailSaving.value)

/** 全局参数与邮件的待保存改动数 */
const dirtyCount = computed(
  () => (globalFormRef.value?.dirtyCount ?? 0) + (mailFormRef.value?.dirtyCount ?? 0),
)

/** 全局参数与邮件的字段级错误条数 */
const errorCount = computed(
  () => (globalFormRef.value?.errorCount ?? 0) + (mailFormRef.value?.errorCount ?? 0),
)

/** 第一条字段级错误，全局参数优先 */
const firstError = computed(
  () => globalFormRef.value?.firstError || mailFormRef.value?.firstError || '',
)

/** 页面顶部错误：读取失败优先，其次是字段无名的保存错误 */
const globalError = computed(
  () => loadError.value || globalFormRef.value?.topError || mailFormRef.value?.topError || '',
)

/** 右栏改动对照，仅列全局参数 */
const changes = computed<SettingChange[]>(() => globalFormRef.value?.changes ?? [])

/** 右栏校验清单跟随当前分组 */
const checks = computed<SettingCheck[]>(() => {
  if (activeGroup.value === 'DIVIDEND') {
    return dividendPanelRef.value?.checks ?? []
  }
  if (activeGroup.value === 'GRID') {
    return gridPanelRef.value?.checks ?? []
  }
  return mailFormRef.value?.checks ?? []
})

/** 生效说明，来自参数总览 */
const effectiveNote = computed(() => globalFormRef.value?.effectiveNote ?? '')

/** 邮件通道是否就绪 */
const mailReady = computed(() => mailFormRef.value?.mail.ready ?? false)

/** 邮件通道状态说明 */
const mailNote = computed(() => mailFormRef.value?.mail.note ?? '')

/** 邮件通道是否可测试 */
const mailTestable = computed(() => mailFormRef.value?.mail.testable ?? false)

/** 能正常参与建议的红利基金数 */
const usableCount = computed(() => dividendPanelRef.value?.usableCount ?? 0)

/** 侧栏顶部总数：红利与网格的监控对象数 */
const railTotal = computed(
  () => (dividendPanelRef.value?.watchCount ?? 0) + (gridPanelRef.value?.watchCount ?? 0),
)

/** 当前分组是否显示底部保存条 */
const showSaveBar = computed(() =>
  ['BOND', 'INDICATOR', 'ALERT', 'MAIL'].includes(activeGroup.value),
)

/** 侧栏锚点，数量按分组实际持仓数给 */
const railItems = computed(() => [
  {
    key: 'DIVIDEND',
    label: '红利策略',
    icon: GROUP_ICONS.DIVIDEND!,
    count: dividendPanelRef.value?.watchCount ?? 0,
  },
  {
    key: 'GRID',
    label: '网格策略',
    icon: GROUP_ICONS.GRID!,
    count: gridPanelRef.value?.watchCount ?? 0,
  },
  { key: 'BOND', label: '债券监控', icon: GROUP_ICONS.BOND!, count: 6 },
  { key: 'INDICATOR', label: '技术指标', icon: GROUP_ICONS.INDICATOR!, count: 10 },
  { key: 'ALERT', label: '警示参数', icon: GROUP_ICONS.ALERT!, count: 3 },
  { key: 'MAIL', label: '邮件与 SMTP', icon: GROUP_ICONS.MAIL!, count: 5 },
])

/** 按顺序读取参数总览与邮件设置，失败时展示统一提示并保留上次结果 */
async function loadSettings(): Promise<void> {
  loading.value = true
  loadError.value = ''
  try {
    if (!globalFormRef.value || !mailFormRef.value) {
      return
    }
    await globalFormRef.value.loadOverview()
    await mailFormRef.value.loadSetting()
  } catch {
    // 出错时保留上次成功结果，不白屏
    loadError.value = '读取参数失败，页面显示的是上次成功的结果'
  } finally {
    loading.value = false
  }
}

/** 同时保存通用参数与邮件，任一失败都保留未保存的草稿 */
async function saveAll(): Promise<void> {
  const globalForm = globalFormRef.value
  const mailForm = mailFormRef.value
  if (!globalForm || !mailForm || saving.value) {
    return
  }
  const dirtyBefore = dirtyCount.value
  savingAll.value = true
  try {
    const results = await Promise.allSettled([globalForm.save(), mailForm.save()])
    const allOk = results.every((item) => item.status === 'fulfilled' && item.value)
    if (!allOk || dirtyBefore === 0) {
      return
    }
    lastSavedAt.value = new Date().toLocaleString('zh-CN', { hour12: false })
  } finally {
    savingAll.value = false
  }
}

/** 放弃通用参数与邮件的修改 */
function discardAll(): void {
  globalFormRef.value?.discard()
  mailFormRef.value?.discard()
}

/** 恢复单个全局分组默认值，成功后重新读取参数 */
async function resetOne(group: string): Promise<void> {
  const result = await resetApi({ group })
  if (result.data?.ok) {
    await globalFormRef.value?.reloadGroup(group)
  }
}

/** 键盘快捷键，Cmd/Ctrl + S 触发保存 */
function onKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 's') {
    event.preventDefault()
    void saveAll()
  }
}

/** 切换分组，左栏点击即整页切换而不是页内滚动 */
function scrollTo(group: string): void {
  activeGroup.value = group
}

onMounted(() => {
  void loadSettings()
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.app-page {
  min-height: 100vh;
  background: var(--canvas);
  transition: background 0.3s;
}

.app-atmos {
  position: fixed;
  inset: 0;
  z-index: 0;
  overflow: hidden;
  pointer-events: none;
}

.app-atmos__a,
.app-atmos__b {
  position: absolute;
  filter: blur(22px);
}

.app-atmos__a {
  top: -320px;
  left: -128px;
  width: 960px;
  height: 540px;
  background: radial-gradient(ellipse at center, var(--atmos-a), transparent 72%);
}

.app-atmos__b {
  top: -300px;
  right: -200px;
  width: 840px;
  height: 520px;
  background: radial-gradient(ellipse at center, var(--atmos-b), transparent 72%);
}

.app-body {
  position: relative;
  z-index: 2;
  padding-top: calc(var(--topbar) + var(--pulse));
  padding-left: var(--rail);
  transition: padding-left 0.24s cubic-bezier(0.4, 0, 0.2, 1);
}

.app-stage {
  display: grid;
  grid-template-columns: minmax(0, 1fr) var(--aside);
  align-items: start;
}

.app-center {
  min-width: 0;
  padding: 26px 26px 118px;
}

.app-center__in {
  max-width: var(--content);
  margin: 0 auto;
}

.app-aside {
  align-self: stretch;
  min-height: calc(100vh - var(--topbar) - var(--pulse));
  padding: 26px 18px 118px;
  border-left: 1px solid var(--hair);
  background: var(--aside-bg);
  transition: background 0.3s;
}

@media (max-width: 1180px) {
  .app-stage {
    grid-template-columns: minmax(0, 1fr);
  }

  .app-aside {
    display: none;
  }

  .app-center__in {
    max-width: 860px;
  }
}

@media (max-width: 860px) {
  .app-body {
    padding-top: var(--topbar);
    padding-left: 0;
  }

  .app-center {
    padding: 20px 16px 110px;
  }
}

/* ── 页面头部 ── */
.app-head {
  margin-bottom: 24px;
}

.app-crumb {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 14px;
  font-size: 12px;
  color: var(--t4);
}

.app-crumb__sl {
  opacity: 0.55;
}

.app-crumb__b {
  font-weight: 500;
  color: var(--t3);
}

.app-eyebrow {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 5px;
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
  color: var(--acc);
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.07em;
  text-transform: uppercase;
}

.app-h1 {
  margin-top: 11px;
  font-size: 28px;
  font-weight: 600;
  line-height: 1.18;
  letter-spacing: -0.033em;
}

.app-lede {
  max-width: 640px;
  margin-top: 9px;
  font-size: 12.5px;
  line-height: 1.7;
  color: var(--t3);
}

.app-loading {
  padding: 64px 0;
  text-align: center;
  font-size: 12.5px;
  color: var(--t4);
}

.app-alert {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 16px;
  padding: 12px 16px;
  border: 1px solid var(--acc-line);
  border-radius: 10px;
  background: var(--acc-soft);
  color: var(--acc);
  font-size: 12px;
}

.app-alert svg {
  flex: none;
  width: 14px;
  height: 14px;
  margin-top: 1px;
}

/* ── 生效说明 ── */
.app-notice {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-top: 12px;
  padding: 15px 16px;
  border-radius: 11px;
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
}

.app-notice svg {
  flex: none;
  width: 14px;
  height: 14px;
  margin-top: 1px;
  color: var(--acc);
}

.app-notice__tx {
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t2);
}

.app-notice__tx b {
  font-weight: 650;
  color: var(--t1);
}

.app-notice__note {
  display: block;
  margin-top: 4px;
  color: var(--t4);
}
</style>
