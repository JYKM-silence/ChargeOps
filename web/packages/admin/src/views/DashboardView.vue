<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  DASHBOARD_CONCURRENCY, ORDER_STATUS_LIST, TONE_VAR,
  defaultOrderRange, formatRelative, formatServerTime,
  type AdminOrderVO, type AnalyticsMetric,
} from '@chargeops/shared'
import { fetchAnalyticsOverview } from '@/api/analytics'
import { fetchRecentOrders, fetchTotal, mapLimit, type CountKey } from '@/api/dashboard'
import { pageOrders } from '@/api/order'
import CoIcon from '@/components/CoIcon.vue'
import type { IconName } from '@/components/icons'
import EmptyState from '@/components/EmptyState.vue'
import OrderStatusTag from '@/components/OrderStatusTag.vue'
import MoneyText from '@/components/MoneyText.vue'
import AnalyticsDetails from './analytics/AnalyticsDetails.vue'
import { formatMetric, METRICS, PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from './analytics/presentation'

const router = useRouter()
const range = defaultOrderRange()

interface AsyncCard<T> {
  state: 'loading' | 'done' | 'error'
  value: T | null
  error: string
  load: () => Promise<void>
}

function asyncCard<T>(fetchValue: () => Promise<T>): AsyncCard<T> {
  const card = reactive({
    state: 'loading',
    value: null,
    error: '',
    async load() {
      card.state = 'loading'
      card.error = ''
      try {
        card.value = await fetchValue()
        card.state = 'done'
      } catch (error) {
        card.value = null
        card.state = 'error'
        card.error = error instanceof Error ? error.message : '请检查网络后重试'
      }
    },
  }) as AsyncCard<T>
  return card
}

const overview = asyncCard(fetchAnalyticsOverview)
const overviewMetrics: AnalyticsMetric[] = ['ORDER_COUNT', 'ENERGY_KWH', 'RECEIVED', 'REFUNDED']
const detailTarget = ref<AnalyticsDetailTarget | null>(null)

function overviewValue(metric: AnalyticsMetric): string {
  if (!overview.value) return '—'
  return formatMetric(metric, overview.value.rows[0]?.values[metric] ?? '0')
}

function openOverviewDetails(metric: AnalyticsMetric): void {
  if (!overview.value) return
  detailTarget.value = { query: overview.value.query, metric, label: '近 7 天合计' }
}

const resources: { key: CountKey; label: string; icon: IconName; to: string }[] = [
  { key: 'station', label: '充电站', icon: 'station', to: '/station' },
  { key: 'charger', label: '充电桩', icon: 'charger', to: '/charger' },
  { key: 'connector', label: '充电枪', icon: 'connector', to: '/connector' },
  { key: 'member', label: '注册车主', icon: 'member', to: '/member' },
]
const resourceCards = resources.map(resource => ({
  ...resource, card: asyncCard(() => fetchTotal(resource.key)),
}))

const recent = asyncCard(() => fetchRecentOrders(range))
const statusCards = ORDER_STATUS_LIST.map(status => ({
  ...status,
  card: asyncCard(async () => {
    const data = recent.value
    if (data && data.records.length === data.total) {
      return data.records.filter(order => order.status === status.code).length
    }
    const result = await pageOrders({
      status: status.code, pageNum: 1, pageSize: 1,
      createTimeFrom: range.begin, createTimeTo: range.end,
    })
    return result.total
  }),
}))
const maxStatusCount = computed(() => Math.max(1, ...statusCards.map(item => item.card.value ?? 0)))

async function loadRecentAndStatus(): Promise<void> {
  await recent.load()
  await mapLimit(2, statusCards, ({ card }) => card.load())
}

onMounted(() => {
  const tasks = [overview.load, ...resourceCards.map(({ card }) => card.load)]
  void Promise.all([
    mapLimit(DASHBOARD_CONCURRENCY - 2, tasks, load => load()),
    loadRecentAndStatus(),
  ])
})

function openOrder(row: AdminOrderVO): void {
  void router.push('/order/' + row.id)
}
</script>

<template>
  <div class="dashboard">
    <section class="overview" aria-labelledby="overview-title">
      <div class="overview-copy">
        <p class="period co-num">
          <CoIcon name="clock" :size="15" />
          <template v-if="overview.value">{{ overview.value.query.from }} 至 {{ overview.value.query.to }}（北京时间）</template>
          <template v-else>北京时间</template>
        </p>
        <h2 id="overview-title">近 7 天运营概览</h2>
        <dl class="metrics co-num" :aria-busy="overview.state === 'loading'">
          <div v-for="metric in overviewMetrics" :key="metric">
            <dt :title="'按' + METRICS[metric].event + '统计'">{{ METRICS[metric].label }}</dt>
            <dd>
              <button v-if="overview.value" type="button" class="overview-value"
                :aria-label="'查看近 7 天' + METRICS[metric].label + '明细，' + overviewValue(metric) + METRICS[metric].unit"
                @click="openOverviewDetails(metric)">{{ overviewValue(metric) }}<small>{{ METRICS[metric].unit }}</small></button>
              <span v-else>—</span>
            </dd>
          </div>
        </dl>
        <p v-if="overview.state === 'error'" class="scope error" role="status">
          运营概览加载失败
          <button type="button" class="text-button" :title="overview.error" @click="overview.load">重试</button>
        </p>
        <p v-else class="scope" role="status">
          <template v-if="overview.value">
            <span>{{ PAYMENT_SCOPE_LABELS[overview.value.query.paymentScope] }}</span>
            <span> · 含余额与正式支付渠道</span>
          </template>
          <template v-else>正在加载运营概览…</template>
        </p>
      </div>
    </section>

    <RouterLink class="assistant-link" to="/assistant">
      <span class="assistant-link-icon"><CoIcon name="search" :size="21" /></span>
      <span><strong>AI 管理助手</strong><small>查询经营数据、诊断设备和跟进工单</small></span>
      <CoIcon name="chevron-right" :size="18" class="assistant-link-arrow" />
    </RouterLink>
    <AnalyticsDetails :target="detailTarget" @close="detailTarget = null" />

    <section class="resources" aria-label="运营资源总数">
      <article v-for="item in resourceCards" :key="item.key" class="resource">
        <router-link :to="item.to" class="resource-link">
          <span class="resource-icon"><CoIcon :name="item.icon" :size="22" /></span>
          <span class="resource-data">
            <span class="resource-label">{{ item.label }}</span>
            <strong class="co-num">{{ item.card.value?.toLocaleString('zh-CN') ?? '—' }}</strong>
          </span>
          <CoIcon class="chevron" name="chevron-right" :size="15" />
        </router-link>
        <button v-if="item.card.state === 'error'" type="button" class="resource-retry text-button"
          :title="item.card.error" @click="item.card.load">总数加载失败，重试</button>
      </article>
    </section>

    <div class="activity">
      <section class="panel orders" aria-labelledby="recent-title">
        <div class="panel-heading">
          <h2 id="recent-title">最近订单</h2>
          <router-link class="panel-link" to="/order">全部订单 <CoIcon name="chevron-right" :size="14" /></router-link>
        </div>
        <EmptyState v-if="recent.state === 'error'" kind="error" title="订单加载失败"
          :description="recent.error" @retry="recent.load" />
        <el-table v-else v-loading="recent.state === 'loading'" :data="recent.value?.records ?? []" row-key="id"
          empty-text="近 7 天暂无订单" @row-dblclick="openOrder">
          <el-table-column label="订单号" min-width="168">
            <template #default="{ row }"><router-link class="order-link co-num" :to="`/order/${row.id}`">{{ row.orderNo }}</router-link></template>
          </el-table-column>
          <el-table-column label="状态" width="139">
            <template #default="{ row }"><OrderStatusTag :status="row.status" size="sm" /></template>
          </el-table-column>
          <el-table-column label="车主" width="118">
            <template #default="{ row }"><span class="co-num">{{ row.memberPhone || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="应付（元）" width="96" align="right">
            <template #default="{ row }"><MoneyText :value="row.payAmount" size="sm" /></template>
          </el-table-column>
          <el-table-column label="建单时间" min-width="106" align="right">
            <template #default="{ row }"><span class="co-num" :title="formatServerTime(row.createTime) ?? ''">{{ formatRelative(row.createTime) }}</span></template>
          </el-table-column>
        </el-table>
      </section>

      <section class="panel distribution" aria-labelledby="status-title">
        <div class="panel-heading">
          <h2 id="status-title">订单状态分布</h2>
          <span class="period-label">近 7 天建单 · 全部支付口径</span>
        </div>
        <ul class="bars">
          <li v-for="item in statusCards" :key="item.code">
            <span class="bar-label">{{ item.label }}</span>
            <span class="bar-track" aria-hidden="true">
              <span v-if="item.card.value !== null" class="bar-fill"
                :style="{ width: (item.card.value / maxStatusCount) * 100 + '%', background: TONE_VAR[item.tone].base }" />
            </span>
            <button v-if="item.card.state === 'error'" type="button" class="text-button"
              :aria-label="`重新加载${item.label}订单数`" :title="item.card.error" @click="item.card.load">重试</button>
            <strong v-else class="co-num bar-count">{{ item.card.value ?? '—' }}</strong>
          </li>
        </ul>
      </section>
    </div>
  </div>
</template>

<style scoped>
.assistant-link {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  padding: 14px 18px;
  border: 1px solid var(--co-border);
  border-radius: 12px;
  background: var(--co-bg-card);
  color: var(--co-text-1);
  text-decoration: none;
}
.assistant-link:hover { border-color: var(--co-primary); }
.assistant-link-icon {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 9px;
  background: var(--co-primary-weak);
  color: var(--co-primary-strong);
}
.assistant-link strong, .assistant-link small { display: block; }
.assistant-link small { margin-top: 4px; color: var(--co-text-2); }
.assistant-link-arrow { margin-inline-start: auto; color: var(--co-primary-strong); }
.dashboard {
  container-type: inline-size;
  display: grid;
  gap: 18px;
  max-width: 1640px;
  margin: 0 auto;
  color: var(--co-text-1);
}

.overview {
  position: relative;
  isolation: isolate;
  overflow: hidden;
  padding: 23px 28px;
  border: 1px solid #dce7f4;
  border-radius: 16px;
  background: #edf4fc;
}

.overview::before {
  content: '';
  position: absolute;
  z-index: -1;
  inset: 0 0 0 47%;
  background: linear-gradient(90deg, #edf4fc 0%, rgb(237 244 252 / 75%) 12%, transparent 47%),
    url('@chargeops/shared/assets/charging-station.webp') 65% 52% / cover no-repeat;
}

.overview-copy { max-width: 74%; }
.period, .panel-link, .text-button { color: var(--co-primary-strong); }
.period, .panel-link {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  font-weight: 600;
}
.period { margin: 0; }
.overview h2 {
  margin: 6px 0 18px;
  font-size: clamp(23px, 2.4vw, 34px);
  letter-spacing: -.035em;
  line-height: 1.2;
}
.metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 10px clamp(18px, 2.4vw, 42px);
  margin: 0;
}
.metrics dt, .resource-label, .period-label, .scope {
  color: #53657a;
  font-size: 13px;
}
.metrics dd {
  margin: 3px 0 0;
  font-size: clamp(22px, 2.1vw, 32px);
  font-weight: 650;
  line-height: 1.15;
  letter-spacing: -.035em;
}
.metrics dd small { padding: 0 3px; font-size: .49em; font-weight: 550; }
.overview-value { padding: 0; border: 0; background: none; color: inherit; font: inherit; letter-spacing: inherit; cursor: pointer; text-align: left; }
.overview-value:hover, .order-link:hover, .panel-link:hover { text-decoration: underline; }
.scope { margin: 14px 0 0; font-size: 12px; line-height: 1.55; }
.error { color: var(--co-danger-strong); }

.resources { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; }
.resource, .panel {
  min-width: 0;
  border: 1px solid #e1e7ef;
  border-radius: 13px;
  background: var(--co-bg-card);
}
.resource:focus-within, .resource:hover { border-color: #9dbcf4; }
.resource-link {
  display: flex;
  align-items: center;
  gap: 13px;
  padding: 17px 18px;
  border-radius: inherit;
  color: inherit;
  text-decoration: none;
}
.resource-icon {
  display: grid;
  flex: 0 0 43px;
  height: 43px;
  place-items: center;
  border-radius: 12px;
  background: var(--co-primary-weak);
  color: var(--co-primary-strong);
}
.resource-data { display: grid; gap: 2px; min-width: 0; }
.resource-data strong { font-size: 24px; line-height: 1.15; }
.chevron { margin-left: auto; color: #66788d; flex-shrink: 0; }
.resource-retry { margin: -6px 0 8px 17px; }

.activity { display: grid; grid-template-columns: minmax(0, 1.85fr) minmax(280px, 1fr); gap: 16px; align-items: start; }
.panel { overflow: hidden; padding-bottom: 9px; }
.panel-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 18px 20px; }
.panel-heading h2 { margin: 0; font-size: 18px; letter-spacing: -.025em; }
.panel-link, .order-link { text-decoration: none; }
.panel-link { gap: 3px; }
.order-link, .text-button { color: var(--co-primary-strong); }
.text-button { padding: 2px 0; font: inherit; border: 0; background: none; cursor: pointer; }
.scope .text-button { margin-left: 6px; }
.orders :deep(.el-table) { font-size: 13px; }
.orders :deep(.el-table .cell) { white-space: nowrap; }
.orders :deep(.el-table__cell:first-child .cell) { padding-left: 20px; }
.orders :deep(.el-table__cell:last-child .cell) { padding-right: 16px; }
.bars { list-style: none; margin: 0; padding: 0 20px 8px; }
.bars li { display: grid; grid-template-columns: 94px minmax(25px, 1fr) minmax(30px, auto); align-items: center; gap: 10px; min-height: 34px; }
.bar-label { color: var(--co-text-2); font-size: 13px; }
.bar-track { height: 6px; overflow: hidden; border-radius: 8px; background: #edf1f6; }
.bar-fill { display: block; height: 100%; border-radius: inherit; }
.bar-count, .bars .text-button { text-align: right; font-size: 13px; }
.dashboard :is(a, button):focus-visible { outline: 2px solid var(--co-primary); outline-offset: -2px; }

@container (max-width: 980px) {
  .activity { grid-template-columns: minmax(0, 1fr); }
  .bars { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); column-gap: 28px; }
}
@container (max-width: 700px) {
  .resources { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
  .overview { padding: 20px; }
  .overview-copy { max-width: 80%; }
  .overview::before { left: 61%; opacity: .65; }
}
@container (max-width: 520px) {
  .overview-copy { max-width: none; }
  .overview::before { inset: 0 0 auto 60%; height: 80px; opacity: .55; mask-image: linear-gradient(#000 35%, transparent); }
  .metrics { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
  .resource-link { gap: 8px; padding: 12px; }
  .resource-icon { flex-basis: 32px; height: 32px; border-radius: 9px; }
  .resource-data strong { font-size: 21px; }
  .chevron { display: none; }
  .panel-heading { padding: 15px; }
  .bars { display: block; padding-inline: 15px; }
}
</style>
