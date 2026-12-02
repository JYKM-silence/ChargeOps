<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, useId } from 'vue'
import { ApiError, PAY_METHOD, type AnalyticsMetric, type AnalyticsPaymentScope, type AnalyticsReport, type AnalyticsRow } from '@chargeops/shared'
import { askAnalytics } from '@/api/analytics'
import CoIcon from '@/components/CoIcon.vue'
import { formatMetric, GROUPING_LABELS, METRICS, PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from './presentation'

const emit = defineEmits<{ openDetails: [target: AnalyticsDetailTarget] }>()

type QueryState =
  | { status: 'idle' | 'pending' }
  | { status: 'ready'; question: string; report: AnalyticsReport }
  | { status: 'clarification' | 'error'; message: string }

const examples = [
  '近 7 天各站实收金额，从高到低',
  '本月每天充电量和订单量',
  '近 30 天退款金额',
]

const titleId = useId()
const resultId = useId()
const input = ref<HTMLInputElement>()
const question = ref('')
const paymentScope = ref<AnalyticsPaymentScope>('REAL')
const state = shallowRef<QueryState>({ status: 'idle' })
let request: AbortController | undefined

const pending = computed(() => state.value.status === 'pending')
const groupColumn = computed(() => {
  const grouping = state.value.status === 'ready' ? state.value.report.query.groupBy : 'TOTAL'
  if (grouping === 'STATION') return '站点'
  if (grouping === 'DAY') return '日期'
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
  state.value = { status: 'pending' }

  try {
    const result = await askAnalytics(value, paymentScope.value, controller.signal)
    if (controller.signal.aborted) return
    state.value = result.report
      ? { status: 'ready', question: value, report: result.report }
      : { status: 'clarification', message: result.clarification || '请补充查询指标或时间范围。' }
  } catch (cause) {
    if (controller.signal.aborted) return
    const message = cause instanceof ApiError && cause.kind === 'timeout'
      ? '经营问数响应超时，请稍后重试。'
      : cause instanceof Error ? cause.message : '经营问数暂时不可用，请稍后重试。'
    state.value = { status: 'error', message }
  } finally {
    if (request === controller) request = undefined
  }
}

function openDetails(row: AnalyticsRow, metric: AnalyticsMetric): void {
  if (state.value.status !== 'ready') return
  emit('openDetails', {
    query: state.value.report.query,
    metric,
    label: row.label,
    stationId: row.stationId ?? undefined,
    day: row.day ?? undefined,
  })
}

onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="analytics" :aria-labelledby="titleId">
    <div class="query-panel">
      <div class="query-heading">
        <span class="query-icon" aria-hidden="true"><CoIcon name="search" :size="22" /></span>
        <div>
          <h2 :id="titleId">充电经营问数</h2>
          <p>按站点或日期查询订单量、充电量、实收金额和退款金额。</p>
        </div>
      </div>
      <form class="query-form" :aria-busy="pending" @submit.prevent="submit">
        <label class="question-field">
          <span>经营问题</span>
          <input ref="input" v-model="question" type="text" autocomplete="off" maxlength="300"
            placeholder="例如：近 7 天各站实收金额，从高到低" :readonly="pending" />
        </label>
        <label>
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
        <span class="examples-label">试试这些问题</span>
        <button v-for="example in examples" :key="example" type="button" :disabled="pending"
          @click="useExample(example)">{{ example }}</button>
      </div>
    </div>

    <p v-if="state.status === 'pending'" class="feedback" role="status">正在查询经营数据…</p>
    <p v-else-if="state.status === 'clarification'" class="feedback" role="status">{{ state.message }}</p>
    <div v-else-if="state.status === 'error'" class="feedback error" role="alert">
      <span>{{ state.message }}</span>
      <button type="button" class="retry" :disabled="!question.trim()" @click="submit">重试</button>
    </div>
    <section v-else-if="state.status === 'ready'" class="result-panel" :aria-labelledby="resultId">
      <header class="result-heading">
        <div>
          <h3 :id="resultId">经营问数结果</h3>
          <p class="answered-question">{{ state.question }}</p>
        </div>
        <p v-if="state.report.rows.length" class="result-help" role="status">
          共 {{ state.report.rows.length }} 行 · 点击数值查看订单
        </p>
      </header>

      <dl class="resolved-filters">
        <div class="date-filter">
          <dt>统计日期（北京时间）</dt>
          <dd class="co-num">{{ state.report.query.from }} 至 {{ state.report.query.to }}</dd>
        </div>
        <div><dt>支付口径</dt><dd>{{ PAYMENT_SCOPE_LABELS[state.report.query.paymentScope] }}</dd></div>
        <div><dt>分组</dt><dd>{{ GROUPING_LABELS[state.report.query.groupBy] }}</dd></div>
        <div v-if="state.report.query.stationId != null">
          <dt>站点</dt><dd>{{ state.report.stationName || '站点 #' + state.report.query.stationId }}</dd>
        </div>
        <div v-if="state.report.query.payMethod != null">
          <dt>支付方式</dt><dd>{{ PAY_METHOD.label(state.report.query.payMethod) }}</dd>
        </div>
        <div v-if="state.report.query.sortBy">
          <dt>排序</dt><dd>{{ METRICS[state.report.query.sortBy].label }}{{ state.report.query.ascending ? '升序' : '降序' }}</dd>
        </div>
      </dl>

      <div v-if="state.report.rows.length" class="result-scroll">
        <table :aria-labelledby="resultId" class="result-table">
          <thead>
            <tr>
              <th scope="col">{{ groupColumn }}</th>
              <th v-for="metric in state.report.query.metrics" :key="metric" scope="col" class="number"
                :title="'按' + METRICS[metric].event + '统计'">
                {{ METRICS[metric].label }}（{{ METRICS[metric].unit }}）
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in state.report.rows" :key="row.stationId ?? row.day ?? row.label">
              <th scope="row">{{ row.label }}</th>
              <td v-for="metric in state.report.query.metrics" :key="metric" class="number">
                <button v-if="row.values[metric] != null" class="value-button co-num" type="button"
                  :aria-label="'查看' + row.label + '的' + METRICS[metric].label + '明细，' + formatMetric(metric, row.values[metric]!)"
                  @click="openDetails(row, metric)">{{ formatMetric(metric, row.values[metric]!) }}</button>
                <span v-else>—</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else class="feedback" role="status">未找到符合条件的订单，可以调整日期、站点或支付口径后再查。</p>
    </section>
  </section>
</template>

<style scoped>
.analytics {
  min-width: 0;
  display: grid;
  gap: 14px;
  color: var(--co-text-1);
}

.query-panel,
.result-panel {
  min-width: 0;
  padding: 22px 24px;
  border: 1px solid var(--co-border);
  border-radius: 14px;
  background: var(--co-bg-card);
}

.query-panel {
  border-color: #dbe6f6;
  background: linear-gradient(120deg, #f3f7ff 0%, var(--co-bg-card) 52%);
}

.query-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-block-end: 20px;
}

.query-icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  flex: 0 0 auto;
  border-radius: 11px;
  color: var(--co-primary-strong);
  background: var(--co-primary-weak);
}

.query-heading h2,
.result-heading h3 {
  margin: 0;
  font-size: 18px;
  line-height: 1.35;
}

.query-heading p,
.answered-question {
  margin: 4px 0 0;
  color: var(--co-text-2);
  font-size: 13px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.query-form {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(135px, 170px) auto;
  align-items: end;
  gap: 12px;
}

.query-form label {
  display: grid;
  min-width: 0;
  gap: 6px;
  color: var(--co-text-2);
  font-size: 13px;
  font-weight: 600;
}

.query-form :is(input, select) {
  box-sizing: border-box;
  min-width: 0;
  width: 100%;
  min-height: 42px;
  padding-inline: 10px;
  border: 1px solid var(--el-border-color);
  border-radius: 8px;
  background: var(--co-bg-card);
  color: var(--co-text-1);
  font: inherit;
  font-weight: 400;
}

.query-form input::placeholder { color: var(--co-text-3); }
.query-form :is(input[readonly], select:disabled) { background: var(--co-bg-3); }
.submit { height: 42px; min-width: 82px; }

.examples {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-block-start: 13px;
}

.examples-label {
  margin-inline-end: 3px;
  color: var(--co-text-2);
  font-size: 12px;
}

.examples button {
  padding: 6px 10px;
  border: 1px solid #dbe6f6;
  border-radius: 8px;
  background: var(--co-bg-card);
  color: var(--co-primary-strong);
  font: inherit;
  font-size: 12px;
  line-height: 1.45;
  text-align: left;
  cursor: pointer;
}

.examples button:hover:enabled { background: var(--co-primary-weak); }
.examples button:disabled,
.retry:disabled { opacity: .65; cursor: default; }

.feedback {
  margin: 0;
  padding: 12px 14px;
  border-radius: 9px;
  background: var(--co-bg-3);
  color: var(--co-text-2);
  font-size: 13px;
  line-height: 1.55;
}

.feedback.error {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 10px;
  color: var(--co-danger-strong);
  background: var(--co-danger-weak);
}

.result-heading {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: flex-start;
  gap: 7px 16px;
}

.result-heading > div { min-width: 0; }
.result-heading h3 { font-size: 16px; }

.result-help {
  margin: 4px 0 0;
  color: var(--co-text-2);
  font-size: 12px;
}

.resolved-filters {
  display: grid;
  grid-template-columns: minmax(200px, 1.65fr) repeat(auto-fit, minmax(120px, 1fr));
  gap: 11px 18px;
  margin: 15px 0;
  padding: 11px 14px;
  border-radius: 9px;
  background: var(--co-bg-3);
  font-size: 12px;
  line-height: 1.5;
}

.resolved-filters div { min-width: 0; }
.resolved-filters dt { color: var(--co-text-3); }
.resolved-filters dd {
  margin: 3px 0 0;
  color: var(--co-text-1);
  font-weight: 600;
  overflow-wrap: anywhere;
}

.result-scroll {
  overflow-x: auto;
  border: 1px solid var(--co-border);
  border-radius: 9px;
}

.result-table {
  border-collapse: collapse;
  width: 100%;
  font-size: 13px;
}

.result-table th,
.result-table td {
  padding: 10px 14px;
  border-bottom: 1px solid var(--co-border-light);
  text-align: left;
}

.result-table th { color: var(--co-text-2); font-weight: 600; }
.result-table thead th { background: var(--co-bg-3); white-space: nowrap; }
.result-table tbody tr:hover { background: #f6f9ff; }
.result-table tbody tr:last-child :is(th, td) { border-bottom: 0; }
.result-table .number { text-align: right; white-space: nowrap; }

.retry,
.value-button {
  padding: 4px 7px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--co-primary-strong);
  font: inherit;
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 3px;
}

.value-button { font-weight: 600; }
.value-button:hover { background: var(--co-primary-weak); }
.analytics :is(button, input, select):focus-visible { outline: 2px solid var(--co-primary); outline-offset: 1px; }

@container (max-width: 660px) {
  .query-panel,
  .result-panel { padding: 16px; }

  .query-form {
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 10px;
  }

  .question-field { grid-column: 1 / -1; }
  .examples-label { flex-basis: 100%; }

  .resolved-filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .date-filter { grid-column: 1 / -1; }
  .result-table :is(th, td) { padding-inline: 10px; }
}
</style>
