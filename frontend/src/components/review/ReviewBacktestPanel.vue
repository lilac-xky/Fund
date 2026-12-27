<template>
  <AppGroup title="因子回测" code="BACKTEST" :meta="btMeta" :meta-ok="!btOver">
    <template #icon>
      <span v-html="REVIEW_ICONS.backtest" />
    </template>

    <div class="app-daybar app-daybar--flat">
      <label class="app-daybar__lab" for="bt-start">回测区间</label>
      <input id="bt-start" v-model="btStart" type="date" class="app-input app-date" />
      <span class="app-daybar__sep">至</span>
      <input v-model="btEnd" type="date" class="app-input app-date" />
      <AppButton size="sm" :disabled="btLoading" @click="onBacktest">
        {{ btLoading ? '重放中…' : '开始回测' }}
      </AppButton>
      <span class="app-daybar__meta"> 只重放指数直取、黄金、债券三条代理分支，混合型不参与 </span>
    </div>

    <div class="app-btparams">
      <div class="app-btparams__row">
        <span class="app-btparams__k">指数 β 窗口</span>
        <input
          v-model="btBetaWindow"
          type="number"
          min="0"
          :placeholder="btDefaults.indexBetaWindow"
          class="app-input app-input--num app-btparams__v"
        />
        <span class="app-btparams__u">交易日 · 0 表示关闭 β 校正</span>
      </div>
      <div class="app-btparams__row">
        <span class="app-btparams__k">黄金 β 窗口</span>
        <input
          v-model="btGoldWindow"
          type="number"
          min="0"
          :placeholder="btDefaults.goldWindow"
          class="app-input app-input--num app-btparams__v"
        />
        <span class="app-btparams__u">交易日</span>
      </div>
      <div class="app-btparams__row">
        <span class="app-btparams__k">债券窗口</span>
        <input
          v-model="btBondWindow"
          type="number"
          min="0"
          :placeholder="btDefaults.bondWindow"
          class="app-input app-input--num app-btparams__v"
        />
        <span class="app-btparams__u">交易日</span>
      </div>
      <div class="app-btparams__row">
        <span class="app-btparams__k">股票阈值</span>
        <input
          v-model="btStockThreshold"
          type="number"
          step="0.01"
          min="0"
          :placeholder="btDefaults.stockErrorThreshold"
          class="app-input app-input--num app-btparams__v"
        />
        <span class="app-btparams__u">个百分点</span>
      </div>
      <div class="app-btparams__row">
        <span class="app-btparams__k">债券阈值</span>
        <input
          v-model="btBondThreshold"
          type="number"
          step="0.01"
          min="0"
          :placeholder="btDefaults.bondErrorThreshold"
          class="app-input app-input--num app-btparams__v"
        />
        <span class="app-btparams__u">个百分点</span>
      </div>
      <span class="app-btparams__hint">
        留空即沿用当前生效配置（灰字为默认值），改动只影响本次回测
      </span>
    </div>

    <div v-if="!btResult" class="app-listempty">
      选好区间点「开始回测」，用当前参数把这段历史逐日重放一遍，
      就能看到改了参数之后误差会变成什么样。
    </div>

    <template v-else>
      <div class="app-summary app-summary--bt">
        <div class="app-summary__cell">
          <div class="app-summary__k">样本</div>
          <div class="app-summary__v">{{ btResult.sampleCount ?? 0 }}<span> 条</span></div>
        </div>
        <div class="app-summary__cell">
          <div class="app-summary__k">交易日</div>
          <div class="app-summary__v">{{ btResult.tradeDateCount ?? 0 }}</div>
        </div>
        <div class="app-summary__cell">
          <div class="app-summary__k">MAE</div>
          <div class="app-summary__v">{{ plain(btResult.mae) }}</div>
        </div>
        <div class="app-summary__cell">
          <div class="app-summary__k">中位误差</div>
          <div class="app-summary__v">{{ plain(btResult.medianAbsError) }}</div>
        </div>
        <div class="app-summary__cell">
          <div class="app-summary__k">P90</div>
          <div class="app-summary__v">{{ plain(btResult.p90AbsError) }}</div>
        </div>
        <div class="app-summary__cell">
          <div class="app-summary__k">超阈占比</div>
          <div class="app-summary__v" :class="{ 'app-summary__v--bad': btOver }">
            {{ btRatioText(btResult.overThresholdRatio) }}
          </div>
        </div>
      </div>

      <div v-if="btResult.summaries?.length" class="app-table app-table--bt">
        <div class="app-table__head">
          <span class="col-name">基金</span>
          <span class="col-num">样本</span>
          <span class="col-num">MAE</span>
          <span class="col-num">中位</span>
          <span class="col-num">P90</span>
          <span class="col-num">偏差</span>
          <span class="col-num">超阈</span>
        </div>
        <div
          v-for="row in btResult.summaries"
          :key="row.varietyKey"
          class="app-table__row"
          :class="{ 'app-table__row--bad': btRowBad(row) }"
        >
          <div class="col-name">
            <b class="app-name">{{ row.varietyName ?? row.varietyKey }}</b>
            <span class="app-code">{{ row.varietyCode }} · {{ row.categoryLabel }}</span>
          </div>
          <div class="col-num">{{ row.sampleCount ?? 0 }}</div>
          <div class="col-num">{{ plain(row.mae) }}</div>
          <div class="col-num">{{ plain(row.medianAbsError) }}</div>
          <div class="col-num">{{ plain(row.p90AbsError) }}</div>
          <div class="col-num" :class="toneClass(row.bias)">{{ signedPercent(row.bias) }}</div>
          <div class="col-num" :class="btRowBad(row) ? 'app-error' : ''">
            {{ row.overThresholdCount ?? 0 }}
          </div>
        </div>
      </div>

      <div v-if="btResult.params" class="app-btparams app-btparams--echo">
        <span class="app-btparams__echo">本次生效参数</span>
        <span>β {{ btResult.params.indexBetaWindow ?? '—' }}</span>
        <span>黄金 {{ btResult.params.goldWindow ?? '—' }}</span>
        <span>债券 {{ btResult.params.bondWindow ?? '—' }}</span>
        <span>股票阈值 {{ plain(btResult.params.stockErrorThreshold) }}</span>
        <span>债券阈值 {{ plain(btResult.params.bondErrorThreshold) }}</span>
      </div>

      <ul v-if="btResult.notes?.length" class="app-rules app-rules--bt">
        <li v-for="(note, index) in btResult.notes" :key="index">{{ note }}</li>
      </ul>

      <p class="app-disclaimer">
        回测逐日重放，每一天只用该日之前的数据，不含前视偏差。但回测用收盘价估算， 而每天 14:45
        的邮件用的是当时盘中价，最后 15 分钟的行情它还看不到——
        所以这里的结果会比生产偏乐观，适合用来比较不同参数的好坏，不等于生产能打到的精度。
      </p>
    </template>
  </AppGroup>
</template>

<script setup lang="ts">
/** 因子回测：配置区间与参数、重放历史并呈现汇总与逐只样本 */
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import { useReviewBacktest } from '@/composables/review/useReviewBacktest'
import { plain, signedPercent, toneClass } from '@/utils/format'
import { REVIEW_ICONS } from './reviewIcons'

const props = defineProps<{
  /** 复盘交易日，用作回测区间默认值与日期同步 */
  tradeDate: string
}>()

const {
  btStart,
  btEnd,
  btLoading,
  btResult,
  btBetaWindow,
  btGoldWindow,
  btBondWindow,
  btStockThreshold,
  btBondThreshold,
  btDefaults,
  btMeta,
  btOver,
  btRowBad,
  btRatioText,
  onBacktest,
} = useReviewBacktest(() => props.tradeDate)
</script>

<style scoped src="./reviewShared.css"></style>

<style scoped>
.app-daybar--flat {
  border-bottom: 0;
  padding-bottom: 4px;
}

.app-btparams {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 18px;
  padding: 4px 0 12px;
  border-bottom: 1px solid var(--hair);
}

.app-btparams__row {
  display: flex;
  align-items: center;
  gap: 7px;
}

.app-btparams__k {
  font-size: 11.5px;
  color: var(--t3);
}

.app-btparams__v {
  width: 86px;
  text-align: right;
}

.app-btparams__u {
  font-size: 10.5px;
  color: var(--t4);
}

.app-btparams__hint {
  flex-basis: 100%;
  margin-top: 2px;
  font-size: 10.5px;
  color: var(--t4);
}

.app-btparams--echo {
  align-items: center;
  gap: 14px;
  padding: 10px 0 2px;
  border-bottom: 0;
  font-size: 10.5px;
  font-variant-numeric: tabular-nums;
  color: var(--t4);
}

.app-btparams__echo {
  font-weight: 650;
  letter-spacing: 0.04em;
  text-transform: uppercase;
  color: var(--t3);
}

.app-summary--bt {
  margin-top: 12px;
}

.app-table--bt .col-num {
  width: 62px;
}

.app-rules--bt {
  padding: 8px 0 0 15px;
  font-size: 10.5px;
  color: var(--t4);
}
</style>
