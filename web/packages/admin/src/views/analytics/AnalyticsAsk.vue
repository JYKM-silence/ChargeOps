<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ApiError, PAY_METHOD, type AnalyticsMetric, type AnalyticsPaymentScope, type AnalyticsReport, type AnalyticsRow } from '@chargeops/shared'
import { askAnalytics } from '@/api/analytics'
import CoIcon from '@/components/CoIcon.vue'
import { formatMetric, GROUPING_LABELS, METRICS, PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from './presentation'

const emit = defineEmits<{ openDetails: [target: AnalyticsDetailTarget] }>()
const examples = [
  '近 7 天各站实收金额，从高到低',
  '本月每天充电量和订单量',
  '近 30 天退款金额',
]
const input = ref<HTMLInputElement>()
const question = ref('')
const paymentScope = ref<AnalyticsPaymentScope>('REAL')
const report = ref<AnalyticsReport | null>(null)
const pending = ref(false)
const clarification = ref('')
const error = ref('')
const answeredQuestion = ref('')
let request: AbortController | undefined

const groupedBy = computed(() => report.value ? GROUPING_LABELS[report.value.query.groupBy] : '')
const groupColumn = computed(() => {
  if (report.value?.query.groupBy === 'STATION') return '站点'
  if (report.value?.query.groupBy === 'DAY') return '日期'
  return '范围'
})

function useExample(example: string): void {
  question.value = example
  input.value?.focus()
}

async function submit(): Promise<void> {
  const value = question.value.trim()
  if (!value || pending.value) return
  const controller = new AbortController()
  request = controller
  pending.value = true
  report.value = null
  clarification.value = ''
  error.value = ''
  try {
    const result = await askAnalytics(value, paymentScope.value, controller.signal)
    if (controller.signal.aborted) return
    answeredQuestion.value = value
    report.value = result.report
    if (!result.report) clarification.value = result.clarification || '请补充查询指标或时间范围后重试。'
  } catch (cause) {
    if (controller.signal.aborted) return
    if (cause instanceof ApiError && cause.kind === 'timeout') {
      error.value = '经营问数响应超时，请稍后重试。'
    } else {
      error.value = cause instanceof Error ? cause.message : '经营问数暂时不可用，请稍后重试。'
    }
  } finally {
    if (!controller.signal.aborted) pending.value = false
  }
}

function openDetails(row: AnalyticsRow, metric: AnalyticsMetric): void {
  if (!report.value) return
  emit('openDetails', {
    query: report.value.query,
    metric,
    label: row.label,
    stationId: row.stationId ?? undefined,
    day: row.day ?? undefined,
  })
}

onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="analytics" aria-labelledby="analytics-title">
    <div class="analytics-heading">
      <span class="analytics-icon"><CoIcon name="search" :size="21" /></span>
      <div>
        <h2 id="analytics-title">充电经营问数</h2>
        <p>查询订单量、充电量、实收金额和退款金额</p>
      </div>
    </div>
    <form class="analytics-form" @submit.prevent="submit">
      <label class="question-field">
        <span>输入经营问题</span>
        <input ref="input" v-model="question" type="text" autocomplete="off" maxlength="300"
          placeholder="例如：近 7 天各站实收金额，从高到低" :disabled="pending" />
      </label>
      <label class="scope-field">
        <span>支付口径</span>
        <select v-model="paymentScope" :disabled="pending">
          <option v-for="(label, scope) in PAYMENT_SCOPE_LABELS" :key="scope" :value="scope">{{ label }}</option>
        </select>
      </label>
      <el-button class="submit" type="primary" native-type="submit" :loading="pending" :disabled="!question.trim()">
        查询
      </el-button>
    </form>
    <div class="examples" aria-label="问题示例">
      <button v-for="example in examples" :key="example" type="button" :disabled="pending"
        @click="useExample(example)">{{ example }}</button>
    </div>

    <div v-if="pending" class="feedback" role="status">正在查询经营数据…</div>
    <div v-else-if="clarification" class="feedback" role="status">{{ clarification }}</div>
    <div v-else-if="error" class="feedback error" role="alert">
      <span>{{ error }}</span>
      <button type="button" class="retry" @click="submit">重试</button>
    </div>
    <div v-else-if="report" class="results">
      <h3 id="analytics-result-title">经营问数结果</h3>
      <p class="answered-question">{{ answeredQuestion }}</p>
      <dl class="resolved-filters">
        <div><dt>统计日期</dt><dd class="co-num">{{ report.query.from }} 至 {{ report.query.to }}（北京时间）</dd></div>
        <div><dt>站点</dt><dd>{{ report.stationName || (report.query.stationId == null ? '全部站点' : '站点 #' + report.query.stationId) }}</dd></div>
        <div><dt>支付方式</dt><dd>{{ report.query.payMethod == null ? '全部方式' : PAY_METHOD.label(report.query.payMethod) }}</dd></div>
        <div><dt>支付口径</dt><dd>{{ PAYMENT_SCOPE_LABELS[report.query.paymentScope] }}</dd></div>
        <div><dt>分组</dt><dd>{{ groupedBy }}</dd></div>
        <div v-if="report.query.sortBy"><dt>排序</dt><dd>{{ METRICS[report.query.sortBy].label }}{{ report.query.ascending ? '升序' : '降序' }}</dd></div>
      </dl>
      <template v-if="report.rows.length">
        <p class="result-help" role="status">共 {{ report.rows.length }} 行。点击数值查看匹配订单。</p>
        <div class="result-scroll">
          <table aria-labelledby="analytics-result-title" class="result-table">
            <thead>
              <tr>
                <th scope="col">{{ groupColumn }}</th>
                <th v-for="metric in report.query.metrics" :key="metric" scope="col" class="number" :title="'按' + METRICS[metric].event + '统计'">
                  {{ METRICS[metric].label }}（{{ METRICS[metric].unit }}）
                </th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in report.rows" :key="row.stationId ?? row.day ?? row.label">
                <th scope="row">{{ row.label }}</th>
                <td v-for="metric in report.query.metrics" :key="metric" class="number">
                  <button v-if="row.values[metric] != null" class="value-button co-num" type="button"
                    :aria-label="'查看' + row.label + '的' + METRICS[metric].label + '明细，' + formatMetric(metric, row.values[metric]!)"
                    @click="openDetails(row, metric)">{{ formatMetric(metric, row.values[metric]!) }}</button>
                  <span v-else>—</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <p v-else class="result-help" role="status">未找到符合条件的订单，可以调整日期、站点或支付口径后再查。</p>
    </div>
  </section>
</template>

<style scoped>
.analytics {
  min-width: 0;
  padding: 20px;
  border: 1px solid #e1e7ef;
  border-radius: 13px;
  background: var(--co-bg-card);
}
.analytics-heading { display: flex; align-items: center; gap: 12px; margin-bottom: 17px; }
.analytics-icon {
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  border-radius: 11px;
  color: var(--co-primary-strong);
  background: var(--co-primary-weak);
}
.analytics h2, .analytics h3 { margin: 0; color: var(--co-text-1); }
.analytics h2 { font-size: 18px; }
.analytics h3 { font-size: 15px; }
.analytics-heading p { margin: 4px 0 0; color: var(--co-text-3); font-size: 13px; }
.analytics-form { display: flex; flex-wrap: wrap; align-items: end; gap: 9px; }
.analytics-form label { display: grid; gap: 6px; min-width: 0; color: var(--co-text-2); font-size: 13px; }
.question-field { flex: 1 1 275px; }
.scope-field { flex: 0 1 auto; }
.analytics-form :is(input, select) {
  min-width: 0;
  height: 36px;
  padding: 0 10px;
  border: 1px solid var(--el-border-color);
  border-radius: 7px;
  background: var(--co-bg-card);
  color: var(--co-text-1);
  font: inherit;
}
.analytics-form input::placeholder { color: var(--co-text-3); }
.analytics-form input:disabled, .analytics-form select:disabled { background: var(--co-bg-3); }
.submit { height: 36px; min-width: 75px; }
.examples { display: flex; flex-wrap: wrap; gap: 7px; margin-top: 12px; }
.examples button {
  padding: 5px 9px;
  border: 1px solid #dce7f4;
  border-radius: 7px;
  background: #f7faff;
  color: var(--co-primary-strong);
  font: inherit;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
}
.examples button:hover:enabled { background: var(--co-primary-weak); }
.examples button:disabled { opacity: .65; cursor: default; }
.feedback {
  margin-top: 14px;
  padding: 10px 12px;
  border-radius: 7px;
  background: var(--co-bg-3);
  color: var(--co-text-2);
  font-size: 13px;
  line-height: 1.5;
}
.feedback.error { color: var(--co-danger-strong); background: var(--co-danger-weak); }
.retry, .value-button {
  padding: 2px 4px;
  border: none;
  border-radius: 4px;
  background: none;
  color: var(--co-primary-strong);
  font: inherit;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 2px;
}
.retry { margin-left: 6px; }
.results { margin-top: 16px; padding-top: 15px; border-top: 1px solid #e1e7ef; }
.answered-question { margin: 6px 0 10px; color: var(--co-text-2); font-size: 13px; overflow-wrap: anywhere; }
.resolved-filters {
  display: flex;
  flex-wrap: wrap;
  gap: 5px 14px;
  margin: 0;
  font-size: 12px;
}
.resolved-filters div { display: flex; flex-wrap: wrap; gap: 4px; }
.resolved-filters dt { color: var(--co-text-3); }
.resolved-filters dd { margin: 0; color: var(--co-text-1); font-weight: 550; overflow-wrap: anywhere; }
.result-help { margin: 12px 0 0; color: var(--co-text-3); font-size: 12px; }
.result-scroll { overflow: auto; margin-top: 8px; }
.result-table { border-collapse: collapse; width: 100%; font-size: 13px; }
.result-table th, .result-table td {
  padding: 9px 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  text-align: left;
}
.result-table th { color: var(--co-text-2); font-weight: 600; }
.result-table thead th { background: var(--co-bg-3); white-space: nowrap; }
.result-table .number { text-align: right; white-space: nowrap; }
.analytics :is(button, input, select):focus-visible { outline: 2px solid var(--co-primary); outline-offset: 1px; }
@container (max-width: 520px) {
  .analytics { padding: 15px; }
  .scope-field { flex: 1 1 140px; }
}
</style>
