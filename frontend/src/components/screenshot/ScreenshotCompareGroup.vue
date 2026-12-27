<template>
  <AppGroup
    v-if="current"
    title="并排核对"
    code="CHECK"
    :meta="`${check?.rows?.length ?? 0} 只待比对`"
  >
    <template #icon>
      <span v-html="ICONS.compare" />
    </template>

    <div v-if="checking" class="app-loading">正在读取核对数据…</div>
    <AppAlert v-else-if="checkError" kind="error">{{ checkError }}</AppAlert>

    <div v-else class="app-compare">
      <div class="app-compare__left">
        <p class="app-compare__cap">截图</p>
        <a
          v-if="rawUrl && !imageError"
          class="app-compare__img app-compare__img--link"
          :href="rawUrl"
          target="_blank"
          rel="noopener"
          title="点击查看原图"
        >
          <img
            class="app-compare__pic"
            :src="rawUrl"
            :alt="current.fileName ?? '持仓截图'"
            @error="onImageError"
          />
        </a>
        <div v-else class="app-compare__img">
          <span>{{ imageError ? '图片读取失败' : '未选择截图' }}</span>
          <span v-if="imageError" class="app-compare__tip">
            刷新列表再试；仍失败请确认文件还在 data/screenshot 下
          </span>
        </div>
      </div>

      <div class="app-compare__right">
        <p class="app-compare__cap">已录入</p>
        <table class="app-table">
          <thead>
            <tr>
              <th>代码 / 名称</th>
              <th class="app-table__num">份额</th>
              <th class="app-table__num">成本价</th>
              <th class="app-table__num">市值</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in check?.rows ?? []" :key="row.varietyKey">
              <td>
                <b>{{ row.varietyCode }}</b>
                <span class="app-table__name">{{ row.varietyName }}</span>
                <div v-if="row.hints?.length" class="app-table__hint">
                  {{ row.hints.join(' · ') }}
                </div>
              </td>
              <td class="app-table__num">{{ plain(row.shares, 4) }}</td>
              <td class="app-table__num">{{ plain(row.avgCostPrice, 4) }}</td>
              <td class="app-table__num">{{ plain(row.marketValue, 4) }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="check?.notice" class="app-compare__notice">{{ check.notice }}</p>
      </div>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 并排核对：左侧原图、右侧已录入份额与成本，并给出读取失败的兜底 */
import AppAlert from '@/ui/AppAlert.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { plain } from '@/utils/format'
import { ICONS } from './icons'
import type { ScreenshotCheckState } from '@/composables/screenshot/useScreenshotCheck'

const props = defineProps<{
  /** 截图核对状态与操作 */
  checker: ScreenshotCheckState
}>()

const { checking, checkError, rawUrl, imageError, current, check, onImageError } = props.checker
</script>

<style scoped>
.app-compare {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.2fr);
  gap: 14px;
}

.app-compare__cap {
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--t3);
}

.app-compare__img {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 220px;
  padding: 16px;
  border: 1px dashed var(--hair);
  border-radius: 10px;
  background: var(--group-bg);
  font-size: 12px;
  color: var(--t3);
  text-align: center;
}

.app-compare__img--link {
  padding: 6px;
  border-style: solid;
  background: var(--s1);
  cursor: zoom-in;
}

.app-compare__pic {
  display: block;
  width: 100%;
  max-height: 520px;
  border-radius: 6px;
  object-fit: contain;
}

.app-compare__tip {
  font-size: 11.5px;
  color: var(--t4);
}

.app-compare__notice {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.75;
  color: var(--t3);
}

.app-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}

.app-table th {
  padding: 6px;
  background: var(--group-bg);
  text-align: left;
  font-weight: 500;
  color: var(--t3);
}

.app-table td {
  padding: 6px;
  border-bottom: 1px solid var(--hair);
  color: var(--t2);
  vertical-align: top;
}

.app-table__num {
  text-align: right;
  white-space: nowrap;
}

.app-table__name {
  display: block;
  font-size: 11.5px;
  color: var(--t3);
}

.app-table__hint {
  margin-top: 2px;
  font-size: 11px;
  color: var(--t4);
}

@media (max-width: 900px) {
  .app-compare {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* 手机上表格比屏幕宽，横向滚动而不是撑破页面 */
@media (max-width: 720px) {
  .app-compare__right {
    overflow-x: auto;
  }

  .app-table {
    min-width: 420px;
  }
}
</style>
