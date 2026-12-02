<script setup lang="ts">
import { formatServerTime, type AssistantReply } from '@chargeops/shared'
import AnalyticsResult from '../analytics/AnalyticsResult.vue'
import type { AnalyticsDetailTarget } from '../analytics/presentation'
import AssistantTicketDraft from './AssistantTicketDraft.vue'

defineProps<{ reply: AssistantReply }>()
const emit = defineEmits<{ openDetails: [target: AnalyticsDetailTarget] }>()
</script>

<template>
  <AnalyticsResult v-for="(report, index) in reply.reports" :key="index" :report="report"
    @open-details="emit('openDetails', $event)" />

  <section v-for="(result, index) in reply.devices" :key="index" class="evidence">
    <header><h4>{{ result.title }}</h4><small>共 {{ result.total }} 台</small></header>
    <ul v-if="result.rows.length" class="records">
      <li v-for="device in result.rows" :key="device.id" class="record">
        <div class="record-title"><strong>{{ device.name }}</strong><span>{{ device.status ?? '未知状态' }}</span></div>
        <p>{{ device.stationName ?? '站点 #' + device.stationId }} · 桩 #{{ device.id }} · {{ device.deviceNo }}</p>
        <p>最后心跳 {{ device.lastHeartbeat ? formatServerTime(device.lastHeartbeat) : '无记录' }}</p>
        <p v-if="device.guns.length">{{ device.guns.map(gun => `枪 ${gun.no} ${gun.status}`).join(' · ') }}</p>
        <ul v-if="device.alarms.length" class="alarms">
          <li v-for="alarm in device.alarms" :key="alarm.id">
            <strong>{{ alarm.code }}</strong> · 告警 #{{ alarm.id }} · {{ alarm.recovered ? '已恢复' : '未恢复' }}
            <time v-if="alarm.at">{{ formatServerTime(alarm.at) }}</time>
          </li>
        </ul>
      </li>
    </ul>
    <p v-else>没有匹配的设备。</p>
    <RouterLink v-if="result.total > result.rows.length" to="/charger">打开充电桩管理</RouterLink>
  </section>

  <section v-for="(result, index) in reply.tickets" :key="index" class="evidence">
    <header><h4>{{ result.title }}</h4><small>共 {{ result.total }} 条</small></header>
    <ul v-if="result.rows.length" class="records">
      <li v-for="ticket in result.rows" :key="ticket.ticketNo" class="record">
        <div class="record-title"><strong>{{ ticket.title }}</strong><span>{{ ticket.status ?? '未知状态' }}</span></div>
        <p>{{ ticket.chargerName ?? '未关联设备' }} · {{ formatServerTime(ticket.createdAt) }}</p>
        <RouterLink :to="{ name: 'maintenance-ticket', query: { ticketNo: ticket.ticketNo } }">{{ ticket.ticketNo }}</RouterLink>
      </li>
    </ul>
    <p v-else>没有匹配的工单。</p>
    <RouterLink v-if="result.total > result.rows.length" to="/maintenance-ticket">打开工单台账</RouterLink>
  </section>

  <details v-for="item in reply.references" :key="item.title" class="reference">
    <summary>{{ item.title }}<span>{{ item.source }}</span></summary>
    <p>{{ item.excerpt }}</p>
  </details>

  <AssistantTicketDraft v-if="reply.ticketDraft" :draft="reply.ticketDraft" />
</template>

<style scoped>
.evidence, .reference { min-width: 0; padding: 14px; border: 1px solid var(--co-border); border-radius: 12px; background: var(--co-bg-card); }
header, .record-title { display: flex; align-items: baseline; justify-content: space-between; flex-wrap: wrap; gap: 5px 12px; }
h4, p { margin: 0; }
h4 { font-size: 14px; }
small, .record p, .reference span, .alarms time { color: var(--co-text-2); }
.evidence p { font-size: 12px; overflow-wrap: anywhere; }
.evidence > p { margin-top: 10px; }
.records, .alarms { margin: 0; padding: 0; list-style: none; }
.record { display: grid; gap: 5px; padding: 10px 0; border-bottom: 1px solid var(--co-border-light); }
.record:last-child { border-bottom: 0; padding-bottom: 0; }
.record-title { font-size: 13px; overflow-wrap: anywhere; }
.record-title span { color: var(--co-text-2); }
.alarms { display: grid; gap: 5px; margin-top: 3px; font-size: 12px; }
.alarms li { padding: 6px 8px; background: var(--co-bg-3); border-radius: 7px; }
.alarms time { margin-inline-start: 8px; display: inline-block; }
a { width: fit-content; color: var(--co-primary-strong); font-size: 12px; overflow-wrap: anywhere; }
.evidence > a { display: inline-block; margin-top: 10px; }
.reference summary { color: var(--co-text-1); font-size: 13px; font-weight: 650; cursor: pointer; }
.reference span { margin-inline-start: 8px; font-size: 12px; font-weight: 400; }
.reference p { margin-top: 8px; color: var(--co-text-2); font-size: 13px; line-height: 1.65; white-space: pre-wrap; }
</style>
