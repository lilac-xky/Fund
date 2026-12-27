<template>
  <AppGroup
    v-if="active"
    title="邮件与 SMTP"
    code="MAIL"
    meta="这里保存的配置会立即用于发信，覆盖本地的同名配置"
  >
    <template #icon>
      <span v-html="GROUP_ICONS.MAIL" />
    </template>

    <AppField
      label="收件地址"
      description="多个地址用逗号分隔"
      :error="errorOf('MAIL', 'recipients')"
    >
      <AppInput
        :model-value="draft['MAIL.recipients'] ?? ''"
        :numeric="false"
        :invalid="Boolean(errorOf('MAIL', 'recipients'))"
        inputmode="email"
        @update:model-value="(value) => (draft['MAIL.recipients'] = value)"
      />
    </AppField>

    <AppField
      label="SMTP 服务器与端口"
      description="465 走 SSL，587 走 STARTTLS"
      :error="errorOf('MAIL', 'port') ?? errorOf('MAIL', 'host')"
    >
      <AppInput
        :model-value="draft['MAIL.host'] ?? ''"
        :numeric="false"
        :invalid="Boolean(errorOf('MAIL', 'host'))"
        placeholder="smtp.qq.com"
        @update:model-value="(value) => (draft['MAIL.host'] = value)"
      />
      <AppInput
        :model-value="draft['MAIL.port'] ?? ''"
        class="app-port"
        :invalid="Boolean(errorOf('MAIL', 'port'))"
        inputmode="numeric"
        @update:model-value="(value) => (draft['MAIL.port'] = value)"
      />
    </AppField>

    <AppField
      label="账号"
      description="发件邮箱账号，缺省时与收件地址相同"
      :error="errorOf('MAIL', 'username')"
    >
      <AppInput
        :model-value="draft['MAIL.username'] ?? ''"
        :numeric="false"
        inputmode="email"
        @update:model-value="(value) => (draft['MAIL.username'] = value)"
      />
    </AppField>

    <AppField label="授权码" description="输入后点保存写入，任何页面都不会再显示它">
      <div class="app-secret">
        <span class="app-secret__mask">••••••••••••</span>
        <span
          class="app-secret__chip"
          :class="{ 'app-secret__chip--off': !mail.passwordConfigured }"
        >
          {{ mail.passwordConfigured ? '已配置' : '未配置' }}
        </span>
        <button type="button" class="app-secret__btn" @click="focusPassword">更换</button>
      </div>
    </AppField>

    <AppField label="新授权码" description="留空表示不修改">
      <AppInput
        v-model="newPassword"
        type="password"
        :numeric="false"
        placeholder="输入新的授权码"
        data-password-input
      />
      <label class="app-clear">
        <input v-model="clearPassword" type="checkbox" />
        清除已保存
      </label>
    </AppField>
  </AppGroup>
</template>

<script setup lang="ts">
/** 邮件与 SMTP 设置表单：编辑发件配置与授权码，独立维护保存状态和错误 */
import { computed, reactive, ref } from 'vue'
import AppField from '@/ui/AppField.vue'
import AppGroup from '@/ui/AppGroup.vue'
import AppInput from '@/ui/AppInput.vue'
import {
  mailSetting as mailSettingApi,
  saveMailSetting as saveMailApi,
} from '@/api/settingController'
import { GROUP_ICONS, type SettingCheck } from './settingShared'

/** 当前是否显示邮件分组 */
defineProps<{ active: boolean }>()

/** 邮件普通字段的名称集合 */
const MAIL_FIELDS = ['recipients', 'host', 'port', 'username', 'from'] as const

/** 邮件设置，授权码只回布尔值 */
const mail = reactive<API.MailSettingVO & { testable?: boolean }>({})

/** 编辑中的邮件字段，键为「MAIL.字段」 */
const draft = reactive<Record<string, string>>({})

/** 服务端的原始值，用于算脏值 */
const baseline = reactive<Record<string, string>>({})

/** 字段级错误，键为「分组.字段」 */
const errors = reactive<Record<string, string>>({})

/** 无字段名的错误，提到页面顶部展示 */
const topError = ref('')

/** 新授权码，只写不回显，保存后立即清空 */
const newPassword = ref('')

/** 是否要求清除授权码 */
const clearPassword = ref(false)

/** 保存中 */
const saving = ref(false)

/** 键拼装 */
function keyOf(group: string, field: string): string {
  return `${group}.${field}`
}

/** 输入框的错误提示 */
function errorOf(group: string, field: string): string | undefined {
  return errors[keyOf(group, field)]
}

/** 邮件字段是否有改动 */
function mailFieldChanged(): boolean {
  return MAIL_FIELDS.some(
    (field) => (draft[`MAIL.${field}`] ?? '') !== (baseline[`MAIL.${field}`] ?? ''),
  )
}

/** 邮件待保存项数，授权码单独算一项 */
const dirtyCount = computed(() => {
  let count = 0
  MAIL_FIELDS.forEach((field) => {
    const key = `MAIL.${field}`
    if ((draft[key] ?? '') !== (baseline[key] ?? '')) {
      count++
    }
  })
  if (newPassword.value.trim() || clearPassword.value) {
    count++
  }
  return count
})

/** 错误条数 */
const errorCount = computed(() => Object.keys(errors).length)

/** 第一条错误文案 */
const firstError = computed(() => Object.values(errors)[0] ?? '')

/** 校验清单：邮件相关分组只看授权码是否已配置 */
const checks = computed<SettingCheck[]>(() => [
  { label: 'SMTP 授权码已配置', pass: Boolean(mail.passwordConfigured) },
])

/** 读取邮件设置，失败时保留上次成功的结果 */
async function loadSetting(): Promise<void> {
  topError.value = ''
  const mailResult = await mailSettingApi()
  const mailSetting = mailResult.data ?? {}
  Object.assign(mail, mailSetting)
  MAIL_FIELDS.forEach((field) => {
    const key = `MAIL.${field}`
    draft[key] = mailSetting[field] ?? ''
    baseline[key] = mailSetting[field] ?? ''
  })
}

/** 组装邮件保存入参 */
function buildMailPayload(): API.MailSettingSaveRequest {
  return {
    recipients: draft['MAIL.recipients'],
    host: draft['MAIL.host'],
    port: draft['MAIL.port'],
    username: draft['MAIL.username'],
    from: draft['MAIL.from'],
    ...(newPassword.value.trim() ? { password: newPassword.value.trim() } : {}),
    ...(clearPassword.value ? { clearPassword: true } : {}),
  }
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

/** 保存邮件设置，成功返回 true；写入成功后刷新授权码状态并清空密码输入 */
async function save(): Promise<boolean> {
  Object.keys(errors).forEach((key) => delete errors[key])
  if (!mailFieldChanged() && !newPassword.value.trim() && !clearPassword.value) {
    return true
  }
  saving.value = true
  const submitted: Record<string, string> = {}
  MAIL_FIELDS.forEach((field) => {
    const key = `MAIL.${field}`
    submitted[key] = draft[key] ?? ''
  })
  const submittedPassword = newPassword.value.trim()
  const submittedClearPassword = clearPassword.value
  try {
    const mailSaveResult = await saveMailApi(buildMailPayload())
    const mailResult = mailSaveResult.data ?? {}
    if (mailResult.ok) {
      const refreshedResult = await mailSettingApi()
      Object.assign(mail, refreshedResult.data ?? {})
      MAIL_FIELDS.forEach((field) => {
        const key = `MAIL.${field}`
        baseline[key] = submitted[key] ?? ''
      })
      if (newPassword.value.trim() === submittedPassword) {
        newPassword.value = ''
      }
      if (clearPassword.value === submittedClearPassword) {
        clearPassword.value = false
      }
      return true
    }
    collectErrors(mailResult.errors ?? [])
    return false
  } finally {
    saving.value = false
  }
}

/** 放弃邮件修改，回到基线并清掉授权码输入和错误 */
function discard(): void {
  MAIL_FIELDS.forEach((field) => {
    const key = `MAIL.${field}`
    if (baseline[key] !== undefined) {
      draft[key] = baseline[key]
    }
  })
  newPassword.value = ''
  clearPassword.value = false
  Object.keys(errors).forEach((key) => delete errors[key])
}

/** 点「更换」时聚焦授权码输入框 */
function focusPassword(): void {
  clearPassword.value = false
  const element = document.querySelector<HTMLInputElement>('input[data-password-input]')
  element?.focus()
}

defineExpose({
  saving,
  dirtyCount,
  errorCount,
  firstError,
  topError,
  mail,
  checks,
  loadSetting,
  save,
  discard,
})
</script>

<style scoped>
.app-port {
  max-width: 92px;
}

.app-secret {
  display: flex;
  align-items: center;
  flex: 1;
  gap: 8px;
  height: 36px;
  padding: 0 6px 0 12px;
  border: 1px solid var(--hair-2);
  border-radius: 8px;
  background: var(--s2);
}

.app-secret__mask {
  flex: 1;
  font-size: 12.5px;
  letter-spacing: 0.26em;
  color: var(--t4);
}

.app-secret__chip {
  flex: none;
  padding: 1.5px 7px;
  border-radius: 4px;
  background: var(--dn-soft);
  box-shadow: inset 0 0 0 1px var(--dn-soft);
  color: var(--dn);
  font-size: 10px;
  font-weight: 700;
}

.app-secret__chip--off {
  background: var(--acc-soft);
  box-shadow: inset 0 0 0 1px var(--acc-line);
  color: var(--acc);
}

.app-secret__btn {
  flex: none;
  height: 27px;
  padding: 0 10px;
  border: 1px solid var(--hair-2);
  border-radius: 6px;
  background: var(--btn-bg);
  box-shadow: var(--sh-sm);
  color: var(--t2);
  font: inherit;
  font-size: 11.5px;
  cursor: pointer;
  transition: 0.15s;
}

.app-secret__btn:hover {
  border-color: var(--hair-3);
  background: var(--btn-hover-bg);
  color: var(--t1);
}

.app-clear {
  display: flex;
  align-items: center;
  flex: none;
  gap: 6px;
  font-size: 11px;
  color: var(--t4);
  cursor: pointer;
  white-space: nowrap;
}

.app-clear input {
  accent-color: var(--acc);
}
</style>
