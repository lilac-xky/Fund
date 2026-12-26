<template>
  <AppGroup
    title="身份待确认"
    code="IDENTITY"
    :meta="`${pendingIdentities.length} 只基金需要确认身份`"
  >
    <template #icon>
      <span v-html="ICONS.idcard" />
    </template>

    <div class="app-order__reason">
      这些基金在账单里出现了，但还没确认过身份。这里按基金聚合，同一只只列一次；
      确认后回到上面的「待确认」即可勾选导入。
    </div>

    <div class="app-orders">
      <div v-for="item in pendingIdentities" :key="item.key" class="app-order">
        <div class="app-order__main">
          <div class="app-order__top">
            <b class="app-order__name">{{ item.billName }}</b>
            <span class="app-order__action">{{ item.count }} 笔</span>
            <span class="app-order__amount">{{ item.amount }} 元</span>
          </div>
          <div class="app-order__meta">
            <span v-if="item.fundCode">识别为 {{ item.varietyName }} · {{ item.fundCode }}</span>
            <span v-else>账单上没写代码，需要从下面候选里选一只</span>
            <span v-if="item.varietyType">{{ item.varietyType }}</span>
            <span>最早 {{ item.firstDate ?? '—' }}</span>
          </div>

          <!-- 候选代码必须列出来，只给名字没法判断对不对 -->
          <div v-if="item.candidates.length" class="app-order__pick">
            <span>选择代码</span>
            <CandidateFundSelect
              :candidates="item.candidates"
              :model-value="item.fundCode ?? ''"
              variant="identity"
              @update:model-value="pickIdentityCode(item, $event)"
            />
          </div>

          <!-- 手填代码：查询与确认分成两步，先看清查到了什么再确认 -->
          <div class="app-order__pick">
            <template v-if="codeEntrySeq === item.key">
              <span>手填代码</span>
              <input
                v-model="codeEntry"
                class="app-date"
                placeholder="6 位代码"
                maxlength="6"
                @keyup.enter="resolvePendingIdentity(item)"
              />
              <AppButton
                size="sm"
                :disabled="resolving.has(item.key)"
                @click="resolvePendingIdentity(item)"
              >
                {{ resolving.has(item.key) ? '查询中…' : '查询' }}
              </AppButton>
              <AppButton size="sm" @click="cancelCodeEntry">取消</AppButton>
            </template>
            <template v-else-if="item.resolvedHint">
              <!-- 查到了：先把查到的名称摆出来，再让人点确认 -->
              <span class="app-order__reason">
                查到 {{ item.varietyName }} · {{ item.fundCode }}，确认无误请点「确认身份」
              </span>
              <AppButton
                variant="primary"
                size="sm"
                :disabled="registering.has(item.key)"
                @click="confirmPendingIdentity(item)"
              >
                {{ registering.has(item.key) ? '确认中…' : '确认身份' }}
              </AppButton>
              <AppButton size="sm" @click="startCodeEntryForPending(item)">重新查</AppButton>
            </template>
            <template v-else>
              <AppButton
                variant="primary"
                size="sm"
                :disabled="registering.has(item.key) || !item.fundCode"
                @click="confirmPendingIdentity(item)"
              >
                {{ registering.has(item.key) ? '确认中…' : '确认身份' }}
              </AppButton>
              <AppButton size="sm" @click="startCodeEntryForPending(item)"
                >代码不对，手填</AppButton
              >
            </template>
            <span v-if="codeEntrySeq === item.key && codeHint" class="app-order__reason">
              {{ codeHint }}
            </span>
            <span v-else-if="!item.fundCode && !item.resolvedHint" class="app-order__reason"
              >先选一个代码或手填，才能确认</span
            >
          </div>

          <!-- 已确认但仍缺净值时，就地补拉，不必去持仓页绕一圈 -->
          <div v-if="item.fundCode" class="app-order__pick">
            <AppButton
              size="sm"
              :disabled="resolving.has(`nav-${item.key}`)"
              @click="pullNetWorth(item)"
            >
              {{ resolving.has(`nav-${item.key}`) ? '补拉中…' : '补拉净值' }}
            </AppButton>
            <span class="app-order__reason">导入报「缺净值」时点它</span>
          </div>
        </div>
      </div>
    </div>
  </AppGroup>
</template>

<script setup lang="ts">
/** 身份待确认：按基金聚合的候选匹配、手填代码、确认身份与补拉净值 */
import AppButton from '@/ui/AppButton.vue'
import AppGroup from '@/ui/AppGroup.vue'
import CandidateFundSelect from './CandidateFundSelect.vue'
import { ICONS } from './icons'
import type { BillImportState } from '@/composables/screenshot/useBillImport'

const props = defineProps<{
  /** 账单导入状态与操作 */
  bill: BillImportState
}>()

const {
  pendingIdentities,
  codeEntrySeq,
  codeEntry,
  codeHint,
  resolving,
  registering,
  pickIdentityCode,
  resolvePendingIdentity,
  cancelCodeEntry,
  startCodeEntryForPending,
  confirmPendingIdentity,
  pullNetWorth,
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

.app-orders {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 520px;
  overflow-y: auto;
}

.app-order {
  display: flex;
  gap: 8px;
  padding: 9px 11px;
  border: 1px solid var(--hair);
  border-radius: 9px;
  background: var(--s1);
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

.app-order__amount {
  font-variant-numeric: tabular-nums;
  color: var(--t2);
}

.app-order__meta {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 3px;
  font-size: 11px;
  color: var(--t4);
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

  .app-order__meta {
    gap: 4px 10px;
  }

  .app-date {
    flex: 1;
    max-width: none;
    width: auto;
  }

  .app-orders {
    max-height: none;
  }
}
</style>
