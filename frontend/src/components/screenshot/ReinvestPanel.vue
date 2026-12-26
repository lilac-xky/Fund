<template>
  <AppGroup
    title="补录红利再投"
    code="REINVEST"
    meta="账单不记红利再投，按支付宝的「份额确认」补一批"
  >
    <template #icon>
      <span v-html="ICONS.reinvest" />
    </template>

    <div class="app-importbar">
      <label class="app-check">
        <span>基金</span>
        <select v-model="reinvestForm.varietyKey" class="app-select">
          <option value="">请选择已注册的基金</option>
          <option v-for="item in varietyOptions" :key="item.varietyKey" :value="item.varietyKey">
            {{ item.varietyName }}（{{ item.varietyCode }}）
          </option>
        </select>
      </label>
      <label class="app-check">
        <span>份额</span>
        <AppInput
          :model-value="reinvestForm.shares"
          :numeric="true"
          inputmode="decimal"
          placeholder="1.78"
          @update:model-value="reinvestForm.shares = $event"
        />
      </label>
      <label class="app-check">
        <span>除息日</span>
        <input
          :value="reinvestForm.date"
          type="date"
          class="app-date"
          @input="reinvestForm.date = ($event.target as HTMLInputElement).value"
        />
      </label>
      <AppButton
        variant="primary"
        :disabled="reinvesting || !reinvestForm.varietyKey || !(Number(reinvestForm.shares) > 0)"
        @click="onReinvest"
      >
        {{ reinvesting ? '补录中…' : '补录这一笔' }}
      </AppButton>
    </div>
    <p v-if="reinvestNote" class="app-order__reason">{{ reinvestNote }}</p>
    <p v-else class="app-hint">
      红利再投是「份额确认」，账单交易记录里不会出现。按支付宝里的份额与确认日补一笔买入即可，
      成本价取除息日净值，分红收益由系统按除息记录自动推算，这里只补份额。
    </p>
  </AppGroup>
</template>

<script setup lang="ts">
/** 补录红利再投：账单不记份额确认，按支付宝流水手工补一批买入 */
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import { ICONS } from './icons'
import { useReinvest } from '@/composables/screenshot/useReinvest'

const { reinvestForm, reinvesting, reinvestNote, varietyOptions, onReinvest } = useReinvest()
</script>

<style scoped>
.app-importbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;
}

/* 筛选与补录行里的标签块，带上控件边框 */
.app-check {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--t3);
}

.app-select,
.app-date {
  min-width: 0;
  height: 28px;
  padding: 0 8px;
  border: 1px solid var(--hair);
  border-radius: 7px;
  background: var(--inp-bg);
  color: var(--t1);
  font-size: 12px;
  font-family: inherit;
}

.app-select {
  max-width: 220px;
}

.app-date {
  width: 138px;
}

.app-order__reason {
  margin: 5px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--t3);
}

@media (max-width: 720px) {
  .app-importbar {
    gap: 8px;
  }

  .app-check {
    flex: 1 1 100%;
  }

  .app-select,
  .app-date {
    flex: 1;
    max-width: none;
    width: auto;
  }
}
</style>
