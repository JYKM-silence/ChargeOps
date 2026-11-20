<script setup lang="ts">
import { ref } from 'vue'
import { formatServerTime } from '@chargeops/shared'
import type { AiTicketDraftVO } from '@chargeops/shared'
import { confirmTicketDraft } from '@/api/aiOps'

const props = defineProps<{ draft: AiTicketDraftVO }>()
const confirming = ref(false)
const ticketNo = ref<string | null>(null)
const failed = ref(false)

async function confirm(): Promise<void> {
  if (confirming.value || ticketNo.value) return
  confirming.value = true
  try {
    ticketNo.value = await confirmTicketDraft(props.draft.draftId)
    failed.value = ticketNo.value === null
  } catch {
    failed.value = true
  } finally {
    confirming.value = false
  }
}
</script>

<template>
  <section class="ticket-draft" aria-label="工单草稿">
    <h4>{{ ticketNo ? '工单已创建' : '待确认的工单草稿' }}</h4>
    <p><strong>{{ draft.title }}</strong></p>
    <p class="draft-meta">
      充电桩 {{ draft.chargerName }}（ID {{ draft.chargerId }}）
      <span v-if="draft.alarmId !== null"> · 告警 ID {{ draft.alarmId }}</span>
    </p>
    <p class="draft-content">{{ draft.content }}</p>
    <div v-if="ticketNo" class="draft-footer" role="status">
      <span>工单号 {{ ticketNo }}</span>
      <RouterLink :to="{ name: 'maintenance-ticket' }">查看运维工单</RouterLink>
    </div>
    <div v-else class="draft-footer">
      <span class="draft-meta">有效期至 {{ formatServerTime(draft.expiresAt) }}</span>
      <el-button size="small" type="primary" :loading="confirming" @click="confirm">
        {{ failed ? '重试确认' : '确认创建工单' }}
      </el-button>
    </div>
  </section>
</template>

<style scoped>
.ticket-draft {
  margin-top: 12px;
  padding: 10px 12px;
  border: 1px solid var(--co-border-light);
  border-radius: var(--co-radius-sm);
  background: var(--co-bg-2);
}

.ticket-draft h4,
.ticket-draft p {
  margin: 0 0 5px;
}

.draft-meta {
  color: var(--co-text-3);
  font-size: 12px;
}

.draft-content {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.draft-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.draft-footer a {
  color: var(--co-primary);
}
</style>
