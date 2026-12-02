<script setup lang="ts">
import { ref } from 'vue'
import { formatServerTime, type AssistantTicketDraft } from '@chargeops/shared'
import { confirmTicketDraft } from '@/api/assistant'
import CoIcon from '@/components/CoIcon.vue'

const props = defineProps<{ draft: AssistantTicketDraft }>()
const pending = ref(false)
const ticketNo = ref('')
const error = ref('')

async function confirm(): Promise<void> {
  if (pending.value || ticketNo.value) return
  pending.value = true
  error.value = ''
  try {
    ticketNo.value = await confirmTicketDraft(props.draft.draftId)
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '创建工单失败，请重试'
  } finally {
    pending.value = false
  }
}
</script>

<template>
  <section class="draft" aria-label="工单草稿">
    <header><CoIcon name="ticket" :size="18" /><span>{{ ticketNo ? '工单已创建' : '待确认工单' }}</span></header>
    <h4>{{ draft.title }}</h4>
    <p class="meta">{{ draft.chargerName }} · 桩 #{{ draft.chargerId }}<template v-if="draft.alarmId"> · 告警 #{{ draft.alarmId }}</template></p>
    <p class="content">{{ draft.content }}</p>
    <div v-if="ticketNo" class="actions" role="status">
      <RouterLink :to="{ name: 'maintenance-ticket', query: { ticketNo } }">查看工单 {{ ticketNo }}</RouterLink>
    </div>
    <template v-else>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="actions">
        <el-button type="primary" :loading="pending" @click="confirm">确认创建工单</el-button>
        <small>草稿有效期至 {{ formatServerTime(draft.expiresAt) }}</small>
      </div>
    </template>
  </section>
</template>

<style scoped>
.draft {
  display: grid;
  gap: 9px;
  padding: 15px;
  border: 1px solid #cdddf3;
  border-radius: 12px;
  background: #f6f9ff;
}
.draft header { display: flex; gap: 7px; align-items: center; color: var(--co-primary-strong); font-size: 13px; font-weight: 650; }
h4, p { margin: 0; }
h4 { color: var(--co-text-1); font-size: 15px; overflow-wrap: anywhere; }
.meta, small { font-size: 12px; color: var(--co-text-2); }
.content { white-space: pre-wrap; overflow-wrap: anywhere; color: var(--co-text-1); font-size: 13px; line-height: 1.7; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 9px 12px; }
.actions a { color: var(--co-primary-strong); font-size: 13px; font-weight: 650; }
.error { color: var(--co-danger-strong); font-size: 13px; }
</style>
