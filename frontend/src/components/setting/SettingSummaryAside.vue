<template>
  <AppAsideBlock title="本次改动">
    <template #count>
      <span v-if="changes.length" class="app-count">{{ changes.length }}</span>
    </template>
    <div class="app-diff">
      <div v-if="changes.length === 0" class="app-diff__empty">还没有改动</div>
      <div v-for="(change, index) in changes" :key="index" class="app-diff__row">
        <div class="app-diff__head">
          <span class="app-diff__label">{{ change.label }}</span>
          <span v-if="change.invalid" class="app-diff__bad">校验失败</span>
        </div>
        <div class="app-diff__vals">
          <span class="app-diff__old">{{ change.from }}</span>
          <span class="app-diff__arw">→</span>
          <span class="app-diff__new" :class="{ 'app-diff__new--bad': change.invalid }">
            {{ change.to }}
          </span>
        </div>
      </div>
    </div>
  </AppAsideBlock>

  <AppAsideBlock title="校验清单">
    <template #count>
      <span class="app-count">{{ checks.length }}</span>
    </template>
    <div class="app-checks">
      <div
        v-for="(check, index) in checks"
        :key="index"
        class="app-check"
        :class="{ 'app-check--fail': !check.pass }"
      >
        <svg
          v-if="check.pass"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
          stroke-linejoin="round"
        >
          <path d="m5 12.5 4.5 4.5L19 7" />
        </svg>
        <svg
          v-else
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
          stroke-linecap="round"
        >
          <circle cx="12" cy="12" r="9.2" />
          <path d="M12 7.5v5.2M12 16.3v.2" />
        </svg>
        <span>{{ check.label }}</span>
      </div>
    </div>
  </AppAsideBlock>

  <AppAsideBlock title="邮件通道">
    <template #count>
      <span v-if="mailTestable" class="app-count">可测试</span>
    </template>
    <div class="app-mailbox" :class="{ 'app-mailbox--off': !mailReady }">
      <b>{{ mailReady ? '通道就绪' : '通道未就绪' }}</b>
      {{ mailNote || '尚未配置 SMTP 参数' }}
    </div>
  </AppAsideBlock>
</template>

<script setup lang="ts">
/** 参数设置页右栏：展示本次改动、校验清单与邮件通道状态 */
import AppAsideBlock from '@/layout/AppAsideBlock.vue'
import type { SettingChange, SettingCheck } from './settingShared'

defineProps<{
  changes: SettingChange[]
  checks: SettingCheck[]
  mailReady: boolean
  mailNote: string
  mailTestable: boolean
}>()
</script>

<style scoped>
/* ── 右栏 ── */
.app-count {
  margin-left: auto;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--s3);
  color: var(--t4);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0;
}

.app-diff {
  overflow: hidden;
  border: 1px solid var(--hair);
  border-radius: 11px;
  background: var(--s1);
  box-shadow: var(--group-hi), var(--sh-sm);
}

.app-diff__empty {
  padding: 16px 12px;
  text-align: center;
  font-size: 11.5px;
  color: var(--t4);
}

.app-diff__row {
  padding: 10px 12px;
  border-bottom: 1px solid var(--hair);
  font-size: 11.5px;
}

.app-diff__row:last-child {
  border-bottom: 0;
}

.app-diff__head {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 5px;
  color: var(--t3);
}

.app-diff__label {
  font-weight: 500;
  color: var(--t2);
}

.app-diff__bad {
  padding: 0 5px;
  border-radius: 3px;
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
  color: var(--acc);
  font-size: 10px;
  font-weight: 650;
}

.app-diff__vals {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  font-variant-numeric: tabular-nums;
}

.app-diff__old {
  color: var(--diff-del);
  text-decoration: line-through;
  opacity: 0.8;
}

.app-diff__arw {
  color: var(--t4);
  font-size: 10px;
}

.app-diff__new {
  font-weight: 600;
  color: var(--diff-add);
}

.app-diff__new--bad {
  color: var(--acc);
}

.app-checks {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.app-check {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  padding: 6px 8px;
  border-radius: 6px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--t3);
}

.app-check svg {
  flex: none;
  width: 13px;
  height: 13px;
  margin-top: 1px;
  stroke: var(--dn);
  fill: none;
}

.app-check--fail {
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
  color: var(--acc);
}

.app-check--fail svg {
  stroke: var(--acc);
}

.app-mailbox {
  padding: 12px 14px;
  border-radius: 11px;
  background: var(--dn-soft);
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--t2);
}

.app-mailbox--off {
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
}

.app-mailbox b {
  display: block;
  margin-bottom: 4px;
  font-weight: 650;
  color: var(--t1);
}
</style>
