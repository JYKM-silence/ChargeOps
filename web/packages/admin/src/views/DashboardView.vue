<script setup lang="ts">
import { computed, onMounted, reactive } from 'vue'
import { useRouter } from 'vue-router'
import {
  DASHBOARD_CONCURRENCY, DASHBOARD_SAMPLE_LIMIT, MAX_PAGE_SIZE, ORDER_STATUS_LIST, TONE_VAR,
  defaultOrderRange, formatMoney, formatRelative, formatServerTime, type AdminOrderVO,
} from '@chargeops/shared'
import { aggregateSample, fetchOrderSample, fetchTotal, mapLimit, type CountKey } from '@/api/dashboard'
import { pageOrders } from '@/api/order'
import CoIcon from '@/components/CoIcon.vue'
import type { IconName } from '@/components/icons'
import EmptyState from '@/components/EmptyState.vue'
import OrderStatusTag from '@/components/OrderStatusTag.vue'
import MoneyText from '@/components/MoneyText.vue'

const router = useRouter()
const range = defaultOrderRange()
const period = `${range.begin.slice(0, 10).replaceAll('-', '.')} — ${range.end.slice(5, 10).replace('-', '.')}`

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

const resources: { key: CountKey; label: string; icon: IconName; to: string }[] = [
  { key: 'station', label: '充电站', icon: 'station', to: '/station' },
  { key: 'charger', label: '充电桩', icon: 'charger', to: '/charger' },
  { key: 'connector', label: '充电枪', icon: 'connector', to: '/connector' },
  { key: 'member', label: '注册车主', icon: 'member', to: '/member' },
]
const resourceCards = resources.map(resource => ({
  ...resource, card: asyncCard(() => fetchTotal(resource.key)),
}))

const sample = asyncCard(() => fetchOrderSample(range))
const stats = computed(() => sample.value && aggregateSample(sample.value.rows))
const recentOrders = computed(() => sample.value?.rows.slice(0, 8) ?? [])

// 单页覆盖全量时，所有状态都来自同一次响应。跨页或缺页时仍按状态获取服务端总数。
const singlePageCounts = computed(() => {
  const data = sample.value
  if (!data?.complete || data.totalInRange > MAX_PAGE_SIZE || !stats.value) return null
  return new Map(stats.value.statusCounts.map(status => [status.code, status.count]))
})

const statusCards = ORDER_STATUS_LIST.map(status => ({
  ...status,
  card: asyncCard(async () => {
    const count = singlePageCounts.value?.get(status.code)
    if (count !== undefined) return count
    const result = await pageOrders({
      status: status.code, pageNum: 1, pageSize: 1,
      createTimeFrom: range.begin, createTimeTo: range.end,
    })
    return result.total
  }),
}))
const maxStatusCount = computed(() => Math.max(1, ...statusCards.map(item => item.card.value ?? 0)))

const coverage = computed(() => {
  const data = sample.value
  if (!data) return ''
  if (data.complete) return `已统计全部 ${data.rows.length} 单`
  const parts = [`金额与电量样本 ${data.rows.length} / ${data.totalInRange} 单`]
  if (data.truncated) parts.push(`采样上限 ${DASHBOARD_SAMPLE_LIMIT} 单`)
  if (data.failedPages) parts.push(`${data.failedPages} 页加载失败`)
  return parts.join(' · ')
})

async function loadDashboard(): Promise<void> {
  await mapLimit(DASHBOARD_CONCURRENCY, resourceCards, item => item.card.load())
  // 样本翻页也有并发上限，各批依次执行，避免叠加请求。
  await sample.load()
  await mapLimit(DASHBOARD_CONCURRENCY, statusCards, item => item.card.load())
}
onMounted(loadDashboard)

function openOrder(row: AdminOrderVO): void {
  void router.push(`/order/${row.id}`)
}
</script>

<template>
  <div class="dashboard">
    <section class="overview" aria-labelledby="overview-title">
      <div class="overview-copy">
        <p class="period co-num"><CoIcon name="clock" :size="15" />{{ period }}</p>
        <h2 id="overview-title">近 7 天运营概览</h2>
        <dl class="metrics co-num" :aria-busy="sample.state === 'loading'">
          <div>
            <dt>订单量</dt>
            <dd><router-link to="/order">{{ sample.value?.totalInRange ?? '—' }}<small>单</small></router-link></dd>
          </div>
          <div>
            <dt>已支付金额</dt>
            <dd><small>¥</small>{{ stats ? formatMoney(stats.paidAmount) : '—' }}</dd>
          </div>
          <div>
            <dt>充电量</dt>
            <dd>{{ stats ? formatMoney(stats.energyKwh) : '—' }}<small>kWh</small></dd>
          </div>
        </dl>
        <p v-if="sample.state === 'error'" class="scope error" role="status">
          订单数据加载失败
          <button type="button" class="text-button" @click="sample.load">重试</button>
        </p>
        <p v-else class="scope">
          {{ coverage || '正在统计订单…' }}<template v-if="coverage"> · 金额仅含当前已支付的钱包和商户订单</template>
          <button v-if="sample.value?.failedPages" type="button" class="text-button" @click="sample.load">重新加载</button>
        </p>
      </div>
    </section>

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
        <EmptyState v-if="sample.state === 'error'" kind="error" title="订单加载失败"
          :description="sample.error" @retry="sample.load" />
        <el-table v-else v-loading="sample.state === 'loading'" :data="recentOrders" row-key="id"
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
        <p v-if="sample.value && !sample.value.complete" class="table-note">显示已加载样本中最近的 {{ recentOrders.length }} 单</p>
      </section>

      <section class="panel distribution" aria-labelledby="status-title">
        <div class="panel-heading">
          <h2 id="status-title">订单状态分布</h2>
          <span class="period-label">近 7 天 · 单</span>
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

.overview-copy { max-width: 63%; }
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
.metrics dt, .resource-label, .period-label, .scope, .table-note {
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
.metrics a { color: inherit; text-decoration: none; }
.metrics a:hover, .order-link:hover, .panel-link:hover { text-decoration: underline; }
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
.table-note { margin: 8px 20px 0; }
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
  .metrics { gap: 12px 18px; }
  .resource-link { gap: 8px; padding: 12px; }
  .resource-icon { flex-basis: 32px; height: 32px; border-radius: 9px; }
  .resource-data strong { font-size: 21px; }
  .chevron { display: none; }
  .panel-heading { padding: 15px; }
  .bars { display: block; padding-inline: 15px; }
}
</style>
