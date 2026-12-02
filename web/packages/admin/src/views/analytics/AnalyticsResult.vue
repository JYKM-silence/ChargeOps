<script setup lang="ts">
import { computed, useId } from 'vue'
import { PAY_METHOD, type AnalyticsMetric, type AnalyticsReport, type AnalyticsRow } from '@chargeops/shared'
import { formatMetric, GROUPING_LABELS, METRICS, PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from './presentation'

const props = defineProps<{ report: AnalyticsReport }>()
const emit = defineEmits<{ openDetails: [target: AnalyticsDetailTarget] }>()

const resultId = useId()
const groupColumn = computed(() => ({ TOTAL: '范围', STATION: '站点', DAY: '日期' })[props.report.query.groupBy])

function openDetails(row: AnalyticsRow, metric: AnalyticsMetric): void {
  emit('openDetails', {
    query: props.report.query,
    metric,
    label: row.label,
    stationId: row.stationId ?? undefined,
    day: row.day ?? undefined,
  })
}
</script>

<template>
  <section class="result-panel" :aria-labelledby="resultId">
    <header class="result-heading">
      <div>
        <h3 :id="resultId">经营问数结果</h3>
      </div>
      <p v-if="report.rows.length" class="result-help" role="status">
        共 {{ report.rows.length }} 行 · 点击数值查看订单
      </p>
    </header>

    <dl class="resolved-filters">
      <div class="date-filter">
        <dt>统计日期（北京时间）</dt>
        <dd class="co-num">{{ report.query.from }} 至 {{ report.query.to }}</dd>
      </div>
      <div><dt>支付口径</dt><dd>{{ PAYMENT_SCOPE_LABELS[report.query.paymentScope] }}</dd></div>
      <div><dt>分组</dt><dd>{{ GROUPING_LABELS[report.query.groupBy] }}</dd></div>
      <div v-if="report.query.stationId != null">
        <dt>站点</dt><dd>{{ report.stationName || '站点 #' + report.query.stationId }}</dd>
      </div>
      <div v-if="report.query.payMethod != null">
        <dt>支付方式</dt><dd>{{ PAY_METHOD.label(report.query.payMethod) }}</dd>
      </div>
      <div v-if="report.query.sortBy">
        <dt>排序</dt><dd>{{ METRICS[report.query.sortBy].label }}{{ report.query.ascending ? '升序' : '降序' }}</dd>
      </div>
    </dl>

    <div v-if="report.rows.length" class="result-scroll">
      <table :aria-labelledby="resultId" class="result-table">
        <thead>
          <tr>
            <th scope="col">{{ groupColumn }}</th>
            <th v-for="metric in report.query.metrics" :key="metric" scope="col" class="number"
              :title="'按' + METRICS[metric].event + '统计'">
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
    <p v-else class="feedback" role="status">未找到符合条件的订单，可以调整日期、站点或支付口径后再查。</p>
  </section>
</template>

<style scoped>
.result-panel {
  container-type: inline-size;
  min-width: 0;
  padding: 16px;
  border: 1px solid var(--co-border);
  border-radius: 12px;
  background: var(--co-bg-card);
}

.feedback {
  margin: 0;
  color: var(--co-text-2);
  font-size: 13px;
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
.result-panel button:focus-visible { outline: 2px solid var(--co-primary); outline-offset: 1px; }

@container (max-width: 540px) {
  .resolved-filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .date-filter { grid-column: 1 / -1; }
  .result-table :is(th, td) { padding-inline: 8px; }
}
</style>
