<template>
  <div class="app-order" :class="{ 'app-order--off': !selectedSeqs.includes(row.seq ?? -1) }">
    <label class="app-order__check">
      <input
        type="checkbox"
        :checked="selectedSeqs.includes(row.seq ?? -1)"
        :disabled="!row.selectable"
        @change="toggleRow(row)"
      />
    </label>
    <div class="app-order__main">
      <div class="app-order__top">
        <b class="app-order__name">{{ row.fundName || '（未识别）' }}</b>
        <span class="app-order__action">{{ row.actionLabel }}</span>
        <span v-if="manualRoleOf(row)" class="app-order__role">{{ manualRoleOf(row) }}</span>
        <span class="app-order__amount">{{ row.amount }} 元</span>
        <span v-if="row.autoConfirmed" class="app-order__status">免确认</span>
        <span class="app-order__status">{{ row.status }}</span>
      </div>
      <div class="app-order__meta">
        <span>下单 {{ row.orderDate ?? row.orderTime ?? '—' }}</span>
        <span v-if="row.action === 'CONVERT'">转出净值日 {{ row.transferOutDate ?? '—' }}</span>
        <span v-if="row.action === 'CONVERT'">转入净值日 {{ row.transferInDate ?? '—' }}</span>
        <span v-else>确认日 {{ row.confirmDate ?? '—' }}</span>
        <span v-if="row.fundCode">代码 {{ row.fundCode }}</span>
        <span v-if="row.tradeNo" class="app-order__trade">交易号 {{ row.tradeNo }}</span>
      </div>
      <p v-if="row.reason" class="app-order__reason">{{ row.reason }}</p>
      <!-- 账目风险：卖出金额大于买入、分红再投没记账，这两类必须在导入前处理 -->
      <p v-if="ledgerWarningOf(row)" class="app-order__reason app-order__reason--warn">
        {{ ledgerWarningOf(row) }}
      </p>

      <!-- 手工对应歧义：需要到确认栏选择对应账单或保留原流水 -->
      <p v-if="manualMatchReasonOf(row)" class="app-order__reason app-order__reason--warn">
        {{ manualMatchReasonOf(row) }}
      </p>

      <!-- 识别结果：直接告诉使用者「系统认为这是哪一只」，由他自己决定对不对 -->
      <div v-if="row.varietyName || row.fundCode" class="app-order__pick">
        <span>识别为</span>
        <b>{{ row.varietyName ?? '（未命名）' }}</b>
        <span v-if="row.varietyType">· {{ row.varietyType }}</span>
        <span v-if="row.fundCode">· {{ row.fundCode }}</span>
        <span v-if="row.identityConfirmed" class="app-order__reason">已确认</span>
        <span v-else class="app-order__reason app-order__reason--warn">未确认身份</span>
      </div>

      <ConvertFeeEditor
        v-if="row.action === 'CONVERT'"
        :row="row"
        @change="onFeeChange(row, $event)"
      />

      <!-- 多候选：让使用者自己选，不替猜 A/C 类 -->
      <div v-if="(row.candidates?.length ?? 0) > 1" class="app-order__pick">
        <span>选择基金</span>
        <CandidateFundSelect
          :candidates="row.candidates"
          :model-value="row.fundCode ?? ''"
          variant="row"
          @update:model-value="pickCandidate(row, $event)"
        />
      </div>

      <!-- 身份确认入口在下面的「身份待确认」栏，这里只提示 -->
      <div v-if="row.needsIdentity" class="app-order__pick">
        <span class="app-order__reason">
          该基金的身份还没确认，请到下面的「身份待确认」栏统一确认
        </span>
      </div>

      <!-- 完全没匹配上时，就地手填代码；查到后仍需在本行点确认 -->
      <div v-if="!row.fundCode" class="app-order__pick">
        <template v-if="codeEntrySeq === rowKeyOf(row)">
          <span>手填代码</span>
          <input
            v-model="codeEntry"
            class="app-date"
            placeholder="6 位代码"
            maxlength="6"
            @keyup.enter="resolveCode(row)"
          />
          <AppButton size="sm" :disabled="resolving.has(rowKeyOf(row))" @click="resolveCode(row)">
            {{ resolving.has(rowKeyOf(row)) ? '查询中…' : '查询' }}
          </AppButton>
          <AppButton size="sm" @click="cancelCodeEntry">取消</AppButton>
        </template>
        <template v-else>
          <AppButton size="sm" @click="startCodeEntry(row)">手填代码</AppButton>
        </template>
        <span v-if="codeEntrySeq === rowKeyOf(row) && codeHint" class="app-order__reason">
          {{ codeHint }}
        </span>
      </div>

      <!-- 转换拆成两行：这行管转出的卖出，转入侧由 #IN 那行管，避免买两遍 -->
      <div v-if="row.action === 'CONVERT'" class="app-order__fill">
        <p class="app-order__reason">
          {{
            `转出按 ${transferOutOf(row)} 元记账（账单净额${refundOf(row) > 0 ? ` ${row.amount} 元 + 找零 ${refundOf(row)} 元` : ''}），份额按确认日净值反推；转入侧「${row.targetFundName ?? '转入基金'}」按账单金额买入，两行一起勾选即可`
          }}
        </p>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
/** 待确认账单行：识别信息、候选选择、手续费、手填代码与转换说明 */
import AppButton from '@/ui/AppButton.vue'
import CandidateFundSelect from './CandidateFundSelect.vue'
import ConvertFeeEditor from './ConvertFeeEditor.vue'
import {
  ledgerWarningOf,
  manualMatchReasonOf,
  onFeeChange,
  refundOf,
  rowKeyOf,
  transferOutOf,
} from '@/composables/screenshot/billRules'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 一条待确认账单 */
  row: API.AlipayImportRow
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const {
  selectedSeqs,
  toggleRow,
  codeEntrySeq,
  codeEntry,
  codeHint,
  resolving,
  resolveCode,
  cancelCodeEntry,
  startCodeEntry,
  pickCandidate,
  manualRoleOf,
} = props.bill
</script>

<style scoped>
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
  width: 138px;
}

.app-order {
  display: flex;
  gap: 8px;
  padding: 9px 11px;
  border: 1px solid var(--hair);
  border-radius: 9px;
  background: var(--s1);
}

/* 未勾选的行压暗，一眼看出这次会提交哪些 */
.app-order--off {
  opacity: 0.55;
}

.app-order__check {
  flex: none;
  padding-top: 2px;
}

.app-order__main {
  flex: 1;
  min-width: 0;
}

.app-order__top {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  font-size: 12.5px;
}

.app-order__name {
  font-weight: 650;
  color: var(--t1);
}

.app-order__action {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--acc-soft);
  color: var(--acc);
  font-size: 10.5px;
}

.app-order__role {
  padding: 1px 6px;
  border-radius: 4px;
  border: 1px solid var(--hair-2);
  color: var(--t2);
  font-size: 10.5px;
}

.app-order__amount {
  font-variant-numeric: tabular-nums;
  color: var(--t2);
}

.app-order__status {
  margin-left: auto;
  font-size: 11px;
  color: var(--t3);
}

.app-order__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 3px;
  font-size: 11px;
  color: var(--t4);
}

.app-order__trade {
  font-variant-numeric: tabular-nums;
}

.app-order__reason {
  margin: 5px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--t3);
}

.app-order__pick {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--t3);
}

@media (max-width: 720px) {
  .app-order {
    padding: 8px 9px;
  }

  .app-order__status {
    margin-left: 0;
  }

  .app-order__meta {
    gap: 4px 10px;
  }

  .app-date {
    flex: 1;
    max-width: none;
    width: auto;
  }
}
</style>
