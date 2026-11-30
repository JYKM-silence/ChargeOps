<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { formatServerTime, orderPaymentLabel, type AnalyticsDetailRow, type PageResult } from '@chargeops/shared'
import { fetchAnalyticsDetails } from '@/api/analytics'
import EmptyState from '@/components/EmptyState.vue'
import { formatMetric, METRICS, PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from './presentation'

const props = defineProps<{ target: AnalyticsDetailTarget | null }>()
const emit = defineEmits<{ close: [] }>()
const visible = computed({
  get: () => props.target !== null,
  set: (value) => { if (!value) emit('close') },
})

const pageSize = 10
const pageNum = ref(1)
const page = ref<PageResult<AnalyticsDetailRow> | null>(null)
const pending = ref(false)
const error = ref('')
let controller: AbortController | undefined
const totalPages = computed(() => Math.max(1, Math.ceil((page.value?.total ?? 0) / pageSize)))

async function loadPage(nextPage = pageNum.value): Promise<void> {
  const target = props.target
  if (!target) return
  controller?.abort()
  const request = new AbortController()
  controller = request
  const { query, metric, stationId, day } = target
  pending.value = true
  error.value = ''
  try {
    const result = await fetchAnalyticsDetails({
      query, metric, stationId, day, pageNum: nextPage, pageSize,
    }, request.signal)
    if (request.signal.aborted) return
    const lastPage = Math.max(1, Math.ceil(result.total / pageSize))
    if (nextPage > lastPage) {
      await loadPage(lastPage)
      return
    }
    pageNum.value = nextPage
    page.value = result
  } catch (cause) {
    if (request.signal.aborted) return
    error.value = cause instanceof Error ? cause.message : '请稍后重试'
  } finally {
    if (!request.signal.aborted) pending.value = false
  }
}

watch(() => props.target, (target) => {
  controller?.abort()
  page.value = null
  pending.value = false
  error.value = ''
  pageNum.value = 1
  if (target) void loadPage()
})
onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <el-dialog v-model="visible" title="匹配订单明细" width="min(920px, calc(100vw - 24px))"
    append-to-body destroy-on-close>
    <div v-if="target" class="detail-body" :aria-busy="pending">
      <p class="detail-context">
        <strong>{{ METRICS[target.metric].label }} · {{ target.label }}</strong>
        <span>{{ PAYMENT_SCOPE_LABELS[target.query.paymentScope] }} · {{ target.day || (target.query.from + ' 至 ' + target.query.to) }}</span>
      </p>
      <EmptyState v-if="error" kind="error" title="订单明细加载失败" :description="error"
        @retry="loadPage()" />
      <template v-else>
        <p v-if="pending" class="detail-status" role="status">正在加载订单明细…</p>
        <p v-else-if="!page?.total" class="detail-status" role="status">此指标下没有匹配订单</p>
        <div v-if="page?.records.length" class="detail-table-scroll">
          <table class="detail-table" aria-label="匹配订单">
            <thead>
              <tr>
                <th scope="col">订单号</th>
                <th scope="col">站点</th>
                <th scope="col">{{ METRICS[target.metric].event }}</th>
                <th scope="col">支付方式</th>
                <th scope="col" class="number">{{ METRICS[target.metric].label }}（{{ METRICS[target.metric].unit }}）</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in page.records" :key="row.id">
                <td><router-link class="order-link co-num" :to="{ name: 'order-detail', params: { id: row.id } }"
                  @click="emit('close')">{{ row.orderNo }}</router-link></td>
                <td>{{ row.stationName }}</td>
                <td class="co-num">{{ formatServerTime(row.businessTime) ?? row.businessTime }}</td>
                <td>{{ row.payMethod == null && row.paymentMode == null ? '—' : orderPaymentLabel(row.payMethod, row.paymentMode) }}</td>
                <td class="number co-num">{{ formatMetric(target.metric, row.value) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <nav v-if="page?.total" class="detail-pagination" aria-label="订单明细分页">
          <span class="co-num">共 {{ page.total }} 单 · 第 {{ pageNum }} / {{ totalPages }} 页</span>
          <div v-if="totalPages > 1" class="page-buttons">
            <el-button size="small" :disabled="pending || pageNum <= 1" @click="loadPage(pageNum - 1)">上一页</el-button>
            <el-button size="small" :disabled="pending || pageNum >= totalPages" @click="loadPage(pageNum + 1)">下一页</el-button>
          </div>
        </nav>
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.detail-body { min-width: 0; }
.detail-context {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 5px 14px;
  margin: 0 0 14px;
  line-height: 1.55;
}
.detail-context strong { color: var(--co-text-1); }
.detail-context span, .detail-status, .detail-pagination { color: var(--co-text-3); }
.detail-table-scroll { overflow: auto; }
.detail-table { width: 100%; border-collapse: collapse; }
.detail-table th, .detail-table td {
  padding: 10px 12px;
  text-align: left;
  white-space: nowrap;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.detail-table th { color: var(--co-text-2); background: var(--co-bg-3); font-weight: 600; }
.detail-table .number { text-align: right; }
.order-link { color: var(--co-primary-strong); }
.detail-pagination {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 12px;
}
.page-buttons { display: flex; flex-wrap: wrap; gap: 6px; }
.page-buttons :deep(.el-button + .el-button) { margin-left: 0; }
</style>
