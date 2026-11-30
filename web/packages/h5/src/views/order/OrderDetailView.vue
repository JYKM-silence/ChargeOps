<script setup lang="ts">
/** 车主订单状态、实际账单、支付渠道和设备事件。 */

import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { showConfirmDialog, showToast } from 'vant'
import {
  ORDER_STATUS,
  PENDING_PAY_MINUTES,
  PERIOD_COLOR_VAR,
  TONE_VAR,
  canDo,
  describeOrderEvent,
  durationBetween,
  formatCn,
  formatCountdown,
  formatDuration,
  formatKwhLabel,
  formatMoney,
  formatPrice,
  formatTime,
  holdsMoney,
  isActionLocked,
  isNoopEvent,
  isPositive,
  isWalletPayment,
  orderPaymentLabel,
  orderStatusMeta,
  pendingPayRemainMs,
  periodColor,
  segmentsMatchTotal,
  transitionText,
  withActionLock,
  type ChargingOrderDetailVO,
  type ChargingSegmentVO,
  type Decimal,
} from '@chargeops/shared'
import { cancelOrder, checkoutOrder, confirmDemoPayment, getOrder, payOrder, stopCharging } from '@/api/order'
import { useAsyncDataOn } from '@/composables/useAsyncData'
import { useSubmitLock } from '@/composables/useSubmitLock'
import MoneyText from '@/components/MoneyText.vue'
import OrderStatusTag from '@/components/OrderStatusTag.vue'
import PageState from '@/components/PageState.vue'

const route = useRoute()
const router = useRouter()

/**
 * 订单 id（路由参数是 string）。
 * 非数字时**不发请求** —— 打过去只会得到一句「订单不存在」，
 * 而真正的问题是 URL 被手改过，那种请求白跑一趟还会弹一个误导性的 toast。
 */
const orderId = computed(() => {
  const raw = route.params.id
  return Array.isArray(raw) ? (raw[0] ?? '') : (raw ?? '')
})
const idValid = computed(() => /^\d+$/.test(orderId.value))

const {
  data: loadedOrder,
  loading,
  failed,
  reload,
} = useAsyncDataOn<ChargingOrderDetailVO, string>(orderId, (id) =>
  idValid.value ? getOrder(id) : Promise.resolve(null),
)

const order = computed(() => String(loadedOrder.value?.id) === orderId.value ? loadedOrder.value : null)
const status = computed(() => order.value?.status ?? null)
const meta = computed(() => orderStatusMeta(status.value))
/** 大卡配色：浅底（`-weak`）+ 同色深字（`-strong`），不用纯色填充。 */
const heroVars = computed(() => TONE_VAR[meta.value?.tone ?? 'info'])

const wallet = computed(() => isWalletPayment(order.value?.payMethod))
const channel = computed(() => order.value ? orderPaymentLabel(order.value.payMethod, order.value.paymentMode) : '')
const advice = computed(() => {
  const current = order.value
  if (!current) return ''
  switch (current.status) {
    case ORDER_STATUS.CREATED: return '等待站点启动，充电开始前可取消订单。'
    case ORDER_STATUS.CHARGING: return current.simulatedCharging
      ? '正在模拟充电。结束充电后即可查看电量和账单。'
      : '站点正在充电，结束后可在这里查看账单。'
    case ORDER_STATUS.SETTLING: return '充电已结束，账单正在结算。'
    case ORDER_STATUS.PENDING_PAY: return '账单已生成，请核对金额后完成支付。'
    case ORDER_STATUS.PAID: return current.paymentMode === 'demo' ? '模拟支付已完成，未产生真实扣款。' : '支付已完成。'
    case ORDER_STATUS.PAY_FAILED: return wallet.value ? '支付未完成，请确认可用余额后重试。' : '支付未完成，可使用原渠道重新支付。'
    case ORDER_STATUS.REFUNDED: return wallet.value ? '退款已回到钱包余额。' : '退款已处理，请查看渠道记录。'
    case ORDER_STATUS.CANCELLED: return '订单已关闭。'
    case ORDER_STATUS.ABNORMAL: return '订单需由站点核实，处理原因记录在订单动态中。'
    default: return ''
  }
})

// ══════════════════════════════════════════════════════════════════════════
// 待支付倒计时
// ══════════════════════════════════════════════════════════════════════════

/**
 * 每秒跳一次的「现在」。
 * ★ 倒计时必须有一个**每秒变化的数据源**才能驱动重渲染 ——
 *   在模板里调 `Date.now()` 只会算一次，数字永远不动。
 */
const nowMs = ref(Date.now())
let tickTimer: number | null = null
/** 本轮倒计时是否已经触发过自动重拉（否则到点后会每秒发一次请求）。 */
let autoReloaded = false

const isPendingPay = computed(() => status.value === ORDER_STATUS.PENDING_PAY)

/**
 * 剩余毫秒。★ 用 shared 的 `pendingPayRemainMs`（按 `settleTime + 15 分钟` 反推）：
 *   后端**没有**返回过期时刻 —— 它的超时是定时任务按 `settle_time < now() - 15min`
 *   扫出来的，所以「过期时刻」在前端只能这么算。
 *   传进去的 `now` 是响应式的，这是它成为 computed 而不是普通函数的原因。
 */
const remainMs = computed(() => {
  const current = order.value
  if (!current || !isPendingPay.value) return null
  return pendingPayRemainMs(current.settleTime, nowMs.value)
})

const countdownText = computed(() => formatCountdown(remainMs.value))
const countdownExpired = computed(() => remainMs.value !== null && remainMs.value <= 0)

function startTick(): void {
  if (tickTimer !== null) return
  nowMs.value = Date.now()
  tickTimer = window.setInterval(() => {
    nowMs.value = Date.now()
  }, 1000)
}

function stopTick(): void {
  if (tickTimer === null) return
  clearInterval(tickTimer)
  tickTimer = null
}

watch(
  () => status.value,
  (next) => {
    // ★ 只有「4 待支付」需要倒计时。离开它（付掉了 / 超时被扫成 6）必须**立刻停表** ——
    //   留着一个每秒跑的空转 interval，用户切走后再回来会看到好几个在跑。
    //   `remainMs` 为 null 说明 `createTime` 解析不出来：倒计时块整个不显示，
    //   这时连表都不用起（页面上没有任何依赖时间的东西）。
    if (next === ORDER_STATUS.PENDING_PAY && remainMs.value !== null) {
      autoReloaded = false
      startTick()
    } else {
      stopTick()
    }
  },
  { immediate: true },
)

watch(countdownExpired, (expired) => {
  // ★★ 到点 ≠ 立刻变状态 ★★
  //   后端定时任务每 5 分钟扫一轮（`chargeops.scheduled.pay-timeout-scan-ms`），
  //   所以本地数字归零之后，订单可能还挂在 4 上最长 5 分钟。
  //   → 到点主动重拉一次详情让状态跟上，但**不轮询**：前端猜不出下一轮扫描什么时候来，
  //     与其按一个编出来的间隔反复请求，不如让用户手动刷新（页面上给了按钮）。
  if (!expired || autoReloaded) return
  autoReloaded = true
  stopTick()
  void reload()
})

onUnmounted(stopTick)

// ══════════════════════════════════════════════════════════════════════════
// 费用明细
// ══════════════════════════════════════════════════════════════════════════

/** 只有 5 已支付 / 7 已退款 的钱才是**真的扣过**的；4/6 时 `payAmount` 只是账面上的值。 */
const isDeducted = computed(() => {
  const code = status.value
  return code === ORDER_STATUS.PAID || code === ORDER_STATUS.REFUNDED
})

const hasBill = computed(() => {
  const total = order.value?.totalAmount
  return total !== null && total !== undefined
})

interface KpiCell {
  key: string
  label: string
  /** 有金额的格子交给 `MoneyText`（千分位 + 空值渲染 `--`）。 */
  amount?: Decimal
  /** 没有金额的格子用文字（例如「冻结中」—— 见下面那条注释）。 */
  text?: string
  hint?: string
}

const kpiCells = computed<KpiCell[]>(() => {
  const current = order.value
  if (!current) return []

  const due = current.payAmount ?? current.totalAmount
  const cells: KpiCell[] = [
    { key: 'total', label: '计费合计', amount: current.totalAmount, hint: '电费与服务费合计' },
    {
      key: 'paid',
      label: isDeducted.value ? (current.paymentMode === 'demo' ? '模拟实付' : '实付金额') : '应付金额',
      amount: due,
      hint: isDeducted.value ? channel.value : '已计入套餐优惠',
    },
  ]
  if (wallet.value) {
    cells.push({
      key: 'frozen',
      label: '钱包预冻结',
      text: holdsMoney(current.status) || current.status === ORDER_STATUS.ABNORMAL ? '待释放' : '已释放',
      hint: '按建单时的预计费用预留',
    })
  } else {
    cells.push({ key: 'channel', label: '支付渠道', text: channel.value, hint: '不冻结钱包余额' })
  }

  if (isPositive(current.refundAmount)) {
    cells.push({ key: 'refund', label: '已退款', amount: current.refundAmount, hint: wallet.value ? '已回到余额' : channel.value })
  }
  if (isPositive(current.discountAmount)) {
    cells.push({ key: 'discount', label: '套餐优惠', amount: current.discountAmount })
  }

  cells.push({
    key: 'energy',
    // ★ 电量不是金额（单位是度），走文字；未结算时为 `--` 而不是 `0.00 度`
    text: current.totalEnergyKwh === null || current.totalEnergyKwh === undefined
      ? '--'
      : formatKwhLabel(current.totalEnergyKwh),
    label: '电量',
    hint: current.startSoc !== null && current.endSoc !== null
      ? `SOC ${current.startSoc}% → ${current.endSoc}%`
      : undefined,
  })

  return cells
})

/** 电费 / 服务费两行。★ 两者相加就是应付金额，分开列是为了让「服务费」可见。 */
const feeRows = computed(() => {
  const current = order.value
  if (!current || !hasBill.value) return []
  return [
    { key: 'energyFee', label: '电费', value: current.energyFee },
    { key: 'serviceFee', label: '服务费', value: current.serviceFee },
  ]
})

/** 电表读数：`1234.5000 → 1256.7000 度`。两端缺一个就整行不显示。 */
const meterText = computed(() => {
  const current = order.value
  if (!current) return ''
  if (current.startMeterKwh === null || current.endMeterKwh === null) return ''
  return `${formatKwhLabel(current.startMeterKwh)} → ${formatKwhLabel(current.endMeterKwh)}`
})

// ══════════════════════════════════════════════════════════════════════════
// 分段计费
// ══════════════════════════════════════════════════════════════════════════

const segments = computed<ChargingSegmentVO[]>(() => order.value?.segments ?? [])

/**
 * 一段的时长（毫秒）。
 * ★ 优先用后端给的 `durationSeconds`；缺了才用起止时间算 —— 而算的时候
 *   必须走 `durationBetween`（它内部用 `parseServerTime`），
 *   直接 `new Date("2026-01-01 10:00:00")` 在 Safari 上是 `Invalid Date`。
 */
function segmentMs(segment: ChargingSegmentVO): number {
  if (segment.durationSeconds > 0) return segment.durationSeconds * 1000
  return durationBetween(segment.startTime, segment.endTime) ?? 0
}

/**
 * 按时长占比的堆叠条。
 *
 * ★ 宽度用**时长**算，不用金额也不用电量：这条横轴表达的是「这单在时间上跨了几个时段」，
 *   用金额算的话，一段尖峰的短时间会显得很长，读者会以为那是「充了很久」。
 */
const barBlocks = computed(() => {
  const list = segments.value
  const totalMs = list.reduce((sum, s) => sum + segmentMs(s), 0)
  if (totalMs <= 0) return []
  return list.map((s) => {
    const ratio = segmentMs(s) / totalMs
    return {
      seq: s.seq,
      width: `${(ratio * 100).toFixed(2)}%`,
      background: periodColor(s.periodType),
      title: `${s.periodTypeLabel} ${Math.round(ratio * 100)}%`,
    }
  })
})

interface SegmentRow {
  seq: number
  periodLabel: string
  /** 时段色（尖峰平谷那一组，`--co-period-*`，与状态色是两套，不能混用）。 */
  style: { background: string; color: string }
  range: string
  duration: string
  energy: string
  price: string
  amount: Decimal
}

/** 时段 chip 的「浅底 + 同色深字」。未知时段回落中性灰，不要落到尖峰的红色上。 */
function periodStyle(periodType: number): { background: string; color: string } {
  const vars = PERIOD_COLOR_VAR[periodType]
  return {
    background: vars?.weak ?? 'var(--co-bg-2)',
    color: vars?.strong ?? 'var(--co-text-2)',
  }
}

const segmentRows = computed<SegmentRow[]>(() =>
  segments.value.map((s) => ({
    seq: s.seq,
    periodLabel: s.periodTypeLabel,
    style: periodStyle(s.periodType),
    range: `${formatTime(s.startTime) ?? '--'}–${formatTime(s.endTime) ?? '--'}`,
    duration: formatDuration(segmentMs(s)),
    energy: formatKwhLabel(s.energyKwh),
    price: `${formatPrice(s.energyPrice)} + ${formatPrice(s.servicePrice)}`,
    amount: s.amount,
  })),
)

/**
 * 开发期自检：**Σ分段金额 是否等于订单总额**。
 *
 * ★ 后端承诺这个等式恒成立（`BigDecimal` 只在最后取整一次）。
 *   不相等说明要么数据造错了、要么后端口径变了 —— 两者都该在开发期立刻炸出来，
 *   而不是等用户截图来问「为什么加起来差一分」。
 *   **只在 DEV 下算**：生产环境不做这个无用功（`import.meta.env.DEV` 是编译期常量）。
 */
const segmentSumMismatch = computed(() => {
  if (!import.meta.env.DEV) return false
  const current = order.value
  const list = current?.segments
  if (!current || !list || list.length === 0 || !hasBill.value) return false
  return !segmentsMatchTotal(
    list.map((s) => s.amount),
    current.totalAmount as Decimal,
  )
})

// ══════════════════════════════════════════════════════════════════════════
// 事件时间线
// ══════════════════════════════════════════════════════════════════════════

interface TimelineRow {
  key: string
  title: string
  description: string
  dot: string
  /** 状态迁移 chip（`待支付 → 支付失败`）。★ `fromStatus`/`toStatus` 是裸数字，
   *  中文由 `transitionText` 内部用状态字典翻译；取不到时是 null（首条事件没有来源状态）。 */
  transition: string | null
  source: string
  time: string
  /** 「重复上报已忽略」这类「什么都没发生」的记录，视觉上要退到后面。 */
  noop: boolean
}

const timeline = computed<TimelineRow[]>(() =>
  (order.value?.events ?? []).map((ev, index) => {
    const described = describeOrderEvent(ev)
    return {
      key: `${index}-${ev.eventType}-${ev.createTime}`,
      title: described.title,
      // ★ 优先是后端写的 `detail`（那一刻的原始原因），兜底才是我们自己拼的短语
      description: described.description,
      // ★ 不写 `as Tone`：`orderEventTone()` 的返回类型与 `Tone` 是同一个联合，
      //   不收窄反而更安全 —— 以后谁把事件色调扩成新值，这里会**编译失败**，
      //   而不是运行时取到 `undefined.base` 把整页炸掉。
      dot: TONE_VAR[described.tone].base,
      transition: transitionText(ev.fromStatus, ev.toStatus),
      source: ev.sourceLabel,
      time: formatCn(ev.createTime) ?? '',
      noop: isNoopEvent(ev.eventType),
    }
  }),
)

// ══════════════════════════════════════════════════════════════════════════
// 底部操作
// ══════════════════════════════════════════════════════════════════════════

const canPay = computed(() => canDo('pay', status.value, 'member'))
const canCancel = computed(() => canDo('cancel', status.value, 'member'))
const canStop = computed(() => order.value?.simulatedCharging &&
  (status.value === ORDER_STATUS.CHARGING || status.value === ORDER_STATUS.SETTLING))
const canRecharge = computed(() => wallet.value && status.value === ORDER_STATUS.PAY_FAILED)
const livePending = computed(() => order.value?.paymentMode === 'live' && canPay.value)
const hasBarAction = computed(() => canPay.value || canCancel.value || canStop.value)
const payLabel = computed(() => {
  if (order.value?.paymentMode === 'demo') return '去模拟支付'
  if (status.value === ORDER_STATUS.PAY_FAILED) return '重新支付'
  return wallet.value ? '余额支付' : `去${channel.value}`
})

// 操作仍互斥；停充后的付款属于另一笔请求，应允许立即点击。
const { pending: acting, run } = useSubmitLock({ throttleMs: 0 })
const refreshing = ref(false)
async function onRefresh(): Promise<void> {
  try {
    await reload()
  } finally {
    refreshing.value = false
  }
}

// 官方收银台的返回地址和前端按钮都不能确认收款。浏览器从缓存恢复时也要重新查单。
function refreshOnReturn(): void {
  if (document.visibilityState === 'visible' && livePending.value) void reload()
}
onMounted(() => {
  window.addEventListener('pageshow', refreshOnReturn)
  document.addEventListener('visibilitychange', refreshOnReturn)
})
onUnmounted(() => {
  window.removeEventListener('pageshow', refreshOnReturn)
  document.removeEventListener('visibilitychange', refreshOnReturn)
})

async function confirmAction(title: string, message: string, confirmButtonText: string): Promise<boolean> {
  try {
    await showConfirmDialog({ title, message, confirmButtonText, messageAlign: 'left' })
    return true
  } catch {
    return false
  }
}

async function act(action: (current: ChargingOrderDetailVO) => Promise<void>): Promise<void> {
  const current = order.value
  if (!current) return
  const outcome = await run(async () => {
    try {
      await action(current)
    } finally {
      if (String(current.id) === orderId.value) await reload()
    }
  })
  if (outcome.status === 'failed' && isActionLocked(outcome.error)) showToast('操作正在处理中，请稍候再试')
}

async function doPay(): Promise<void> {
  await act(async (current) => {
    if (!canPay.value) return
    const id = current.id
    if (isWalletPayment(current.payMethod)) {
      const amount = current.payAmount ?? current.totalAmount
      if (amount == null) { showToast('账单金额尚未生成，请刷新订单'); return }
      const confirmed = await confirmAction('余额支付', `将从钱包支付 ¥${formatMoney(amount)}，并释放本单预冻结金额。`, '确认支付')
      if (confirmed && String(id) === orderId.value) await withActionLock(`order-pay:${id}`, () => payOrder(id))
      return
    }
    const checkout = await withActionLock(`checkout:${id}`, () => checkoutOrder(id), 600)
    if (String(id) !== orderId.value) return
    if (!checkout || checkout.method !== current.payMethod) {
      showToast('未能取得本单的收银台，请刷新后重试')
      return
    }
    if (checkout.mode === 'settled') return
    if (current.paymentMode && checkout.mode !== current.paymentMode) {
      showToast('支付渠道信息有变化，请刷新后重试')
      return
    }
    if (checkout.mode === 'demo') {
      const name = orderPaymentLabel(checkout.method, 'demo')
      const confirmed = await confirmAction(name,
        `订单 ${current.orderNo}\n模拟支付金额 ¥${formatMoney(checkout.amount)}\n确认后记录模拟支付结果，不会从微信、支付宝或钱包扣款。`,
        '确认模拟支付')
      if (confirmed && String(id) === orderId.value) {
        await withActionLock(`demo-payment:${id}`, () => confirmDemoPayment(id))
      }
      return
    }
    if (checkout.mode === 'live' && checkout.redirectUrl) {
      try {
        const url = new URL(checkout.redirectUrl)
        if (url.protocol === 'https:' && !url.username && !url.password) {
          window.location.assign(url.href)
          return
        }
      } catch { /* 渠道没有返回有效的收银台地址。 */ }
    }
    showToast('官方收银台暂不可用，请稍后重试')
  })
}

async function doStop(): Promise<void> {
  await act(async (current) => {
    if (!canStop.value) return
    const confirmed = current.status === ORDER_STATUS.SETTLING ||
      await confirmAction('结束模拟充电', '将停止模拟设备，按本次电量和站点电价生成账单。', '结束并查看账单')
    if (confirmed && String(current.id) === orderId.value) {
      await withActionLock(`order-stop:${current.id}`, () => stopCharging(current.id))
    }
  })
}

async function doCancel(): Promise<void> {
  await act(async (current) => {
    if (!canCancel.value) return
    const message = isWalletPayment(current.payMethod)
      ? '取消后释放充电枪和钱包预冻结金额。'
      : '取消后释放充电枪，本次订单不产生费用。'
    const confirmed = await confirmAction('取消订单', message, '确认取消')
    if (confirmed && String(current.id) === orderId.value) {
      await withActionLock(`order-cancel:${current.id}`, () => cancelOrder(current.id))
    }
  })
}

function gotoRecharge(): void {
  void router.push({ name: 'wallet' })
}

function gotoOrders(): void {
  void router.replace({ name: 'orders' })
}

function goBack(): void {
  // ★ 从分享链接 / 刷新直接进详情页时没有上一页，`back()` 会原地不动（看起来像按钮坏了）
  if (window.history.state?.back) router.back()
  else gotoOrders()
}
</script>

<template>
  <div class="detail" :class="{ 'with-bar': hasBarAction }">
    <van-nav-bar fixed placeholder title="订单详情" left-arrow @click-left="goBack">
      <template #right>
        <button type="button" class="nav-action" @click="onRefresh">刷新</button>
      </template>
    </van-nav-bar>

    <PageState v-if="loading && !order" kind="loading" />
    <PageState
      v-else-if="!order"
      kind="error"
      title="订单打不开"
      :description="
        failed ? '可能是网络不通，也可能这笔订单不属于当前账号。' : '这个订单号不存在，或者链接被改过。'
      "
      @retry="reload"
    >
      <van-button size="small" round plain type="primary" @click="gotoOrders">返回订单列表</van-button>
    </PageState>

    <van-pull-refresh v-else v-model="refreshing" @refresh="onRefresh">
      <!-- ① 状态大卡 -->
      <section class="hero" :style="{ background: heroVars.weak }">
        <div class="hero-top">
          <!-- ★ 这层白底是必要的：大卡背景就是**同色调的浅底**，
               标签自己也是同色浅底 —— 直接放上去，标签的形状会消失成一片纯文字。 -->
          <span class="tag-chip"><OrderStatusTag :status="order.status" /></span>
          <span class="hero-no co-ellipsis">{{ order.orderNo }}</span>
        </div>

        <p class="hero-advice" :style="{ color: heroVars.strong }">{{ advice }}</p>
        <p class="hero-hint">
          <span v-if="order.simulatedCharging">模拟设备 · </span>{{ channel }}
          <span v-if="order.paymentMode === 'demo'"> · 不产生真实扣款</span>
        </p>
        <p v-if="livePending" class="hero-hint">已在官方收银台付款？<button type="button" class="nav-action" @click="onRefresh">刷新收款状态</button></p>
        <p v-if="failed" class="hero-hint" role="status">订单刷新失败，当前显示上次查询结果。</p>

        <!-- 倒计时：只有「4 待支付」有。remainMs 为 null 说明 createTime 解析不出来，
             那时宁可不显示，也不要显示一个恒为 00:00 的假倒计时。 -->
        <div v-if="isPendingPay && remainMs !== null" class="cd">
          <template v-if="!countdownExpired">
            <div class="cd-row">
              <span class="cd-label">支付剩余时间</span>
              <b class="cd-value co-num" :style="{ color: heroVars.strong }">{{ countdownText }}</b>
            </div>
            <p class="cd-note">
              超过 {{ PENDING_PAY_MINUTES }} 分钟未支付会被标记为「支付失败」（不会自动扣款）。
            </p>
          </template>

          <!-- ★★ 到点 ≠ 已超时 ★★ 定时任务每 5 分钟扫一轮
               （`chargeops.scheduled.pay-timeout-scan-ms`），所以文案只说「预计」，
               并且把「为什么刷新了还是待支付」解释清楚 —— 否则用户会以为页面坏了。 -->
          <template v-else>
            <p class="cd-note">
              预计已超过 {{ PENDING_PAY_MINUTES }} 分钟支付时限。系统每 5 分钟扫描一轮，
              所以状态可能还会停留在「待支付」一会儿，这是正常的。
            </p>
            <van-button size="mini" round plain type="primary" @click="onRefresh">
              刷新状态
            </van-button>
          </template>
        </div>
      </section>

      <!-- ② 费用明细 -->
      <section class="panel co-card">
        <h2 class="panel-title">费用明细</h2>

        <p v-if="!hasBill" class="panel-note">
          账单尚未生成：充电结束时会按实际电量与当时的电价结算，生成后这里会显示金额。
        </p>

        <div class="kpi">
          <div v-for="cell in kpiCells" :key="cell.key" class="kpi-cell">
            <span class="kpi-label">{{ cell.label }}</span>
            <MoneyText v-if="cell.amount !== undefined" :value="cell.amount" size="md" strong />
            <b v-else class="kpi-text">{{ cell.text }}</b>
            <span v-if="cell.hint" class="kpi-hint">{{ cell.hint }}</span>
          </div>
        </div>

        <dl v-if="feeRows.length > 0" class="fee-rows">
          <div v-for="row in feeRows" :key="row.key" class="fee-row">
            <dt>{{ row.label }}</dt>
            <dd><MoneyText :value="row.value" size="sm" /></dd>
          </div>
        </dl>
      </section>

      <!-- ③ 分段计费 -->
      <section v-if="segmentRows.length > 0" class="panel co-card">
        <div class="panel-head">
          <h2 class="panel-title">分段计费</h2>
          <span class="panel-sub">共 {{ segmentRows.length }} 段</span>
        </div>

        <!-- 按时长占比的堆叠条：一眼看出这单跨了几个时段 -->
        <div v-if="barBlocks.length > 0" class="bar" role="img" aria-label="各时段时长占比">
          <span
            v-for="block in barBlocks"
            :key="block.seq"
            class="bar-block"
            :style="{ width: block.width, background: block.background }"
            :title="block.title"
          />
        </div>

        <!-- ★ 图与说明一起控制显隐：`barBlocks` 为空说明所有分段的时长都是 0
             （起止时间解析不出来），这时画一条全灰的空条会让人以为「数据丢了」。 -->
        <p v-if="barBlocks.length > 0" class="panel-note">
          单价 = 电费 + 服务费（元/度），时长占比决定上面色块的宽度。
        </p>

        <!-- ★ 只在开发期出现的断言 —— 后端承诺 Σ分段金额 == 订单总额 -->
        <p v-if="segmentSumMismatch" class="dev-warn">
          [DEV] Σ分段金额 ≠ 订单总额。后端承诺「只在最后取整一次」，两者不等说明分段数据或总额有问题。
        </p>

        <ul class="segments">
          <li v-for="row in segmentRows" :key="row.seq" class="segment">
            <div class="seg-head">
              <span class="seg-chip" :style="row.style">{{ row.periodLabel }}</span>
              <span class="seg-range co-num">{{ row.range }}</span>
              <span class="seg-duration co-num">{{ row.duration }}</span>
            </div>
            <div class="seg-body">
              <span class="seg-detail">
                {{ row.energy }} · 单价 <i class="co-num">{{ row.price }}</i>
              </span>
              <MoneyText :value="row.amount" size="sm" strong />
            </div>
          </li>
        </ul>
      </section>

      <!-- ④ 事件时间线 -->
      <section v-if="timeline.length > 0" class="panel co-card">
        <h2 class="panel-title">订单动态</h2>
        <p class="panel-note">
          按时间从早到晚。「为什么变成现在这个状态」只能在这里找到答案。
        </p>

        <ol class="timeline">
          <li v-for="item in timeline" :key="item.key" class="tl-item" :class="{ noop: item.noop }">
            <span class="tl-dot" :style="{ background: item.dot }" />
            <div class="tl-body">
              <div class="tl-head">
                <b class="tl-title">{{ item.title }}</b>
                <span class="tl-time co-num">{{ item.time }}</span>
              </div>
              <!-- ★ 状态码在事件里是**裸数字**，chip 里显示的是翻译后的中文 -->
              <span v-if="item.transition" class="tl-chip">{{ item.transition }}</span>
              <p class="tl-desc">{{ item.description }}</p>
              <p class="tl-source">{{ item.source }}</p>
            </div>
          </li>
        </ol>
      </section>

      <!-- ⑤ 订单信息 -->
      <van-cell-group inset class="info">
        <van-cell title="订单号" :value="order.orderNo" />
        <van-cell title="站点" :value="`#${order.stationId}`" />
        <van-cell title="充电枪" :value="`#${order.connectorId}`" />
        <!-- ★ 车牌为空时给 `-` 而不是「未绑定车辆」：订单里的车牌是**建单那一刻的快照**，
             为空只能说明这单没记车牌，推不出「账号里没绑车」这个结论。 -->
        <van-cell title="车牌" :value="order.plateNo || '-'" />
        <van-cell title="创建时间" :value="formatCn(order.createTime) ?? '-'" />
        <van-cell v-if="order.startTime" title="开始充电" :value="formatCn(order.startTime) ?? '-'" />
        <van-cell v-if="order.endTime" title="结束充电" :value="formatCn(order.endTime) ?? '-'" />
        <van-cell
          v-if="order.durationSeconds"
          title="充电时长"
          :value="formatDuration(order.durationSeconds * 1000)"
        />
        <van-cell v-if="meterText" title="电表读数" :value="meterText" />
        <van-cell
          v-if="order.stopReasonLabel"
          title="结束原因"
          :value="order.stopReasonLabel"
        />
        <!-- ★ 支付方式在建单时就定了，这里只是**只读展示**，不是选择器 -->
        <van-cell title="支付方式" :value="channel" />
        <van-cell v-if="order.settleTime" title="结算时间" :value="formatCn(order.settleTime) ?? '-'" />
        <van-cell v-if="order.payTime" title="支付时间" :value="formatCn(order.payTime) ?? '-'" />
        <van-cell v-if="order.refundTime" title="退款时间" :value="formatCn(order.refundTime) ?? '-'" />
      </van-cell-group>
    </van-pull-refresh>

    <!-- 底部固定操作栏。★ 没有任何可执行动作时**整条 bar 不渲染**，
         不留一个灰按钮在那里被反复戳。 -->
    <div v-if="order && hasBarAction" class="action-bar">
      <van-button
        v-if="canCancel"
        class="bar-btn"
        round
        plain
        type="danger"
        :loading="acting"
        @click="doCancel"
      >
        取消订单
      </van-button>
      <van-button v-if="canStop" class="bar-btn" round type="primary" :loading="acting" @click="doStop">
        {{ status === ORDER_STATUS.SETTLING ? '重试结算' : '结束充电' }}
      </van-button>
      <van-button v-if="canRecharge" class="bar-btn" round plain type="primary" :disabled="acting" @click="gotoRecharge">
        去充值
      </van-button>
      <van-button
        v-if="canPay"
        class="bar-btn"
        round
        type="primary"
        :loading="acting"
        @click="doPay"
      >
        {{ payLabel }}
      </van-button>
    </div>
  </div>
</template>

<style scoped>
.detail {
  min-height: 100vh;
  background: var(--co-bg-page);
}

/* 底部 bar 是 fixed 的，内容要自己让出它的高度 + iPhone 的小黑条 */
.detail.with-bar {
  padding-bottom: calc(74px + env(safe-area-inset-bottom));
}

.nav-action {
  border: 0;
  background: transparent;
  cursor: pointer;
  font-size: 13px;
  color: var(--co-primary);
  /* ★ 触摸反馈走 `:active`：H5 上没有 hover，只写 hover 等于没有反馈 */
  transition: opacity var(--co-duration-fast) var(--co-ease);
}

.nav-action:active {
  opacity: 0.55;
}

/* ── ① 状态大卡 ─────────────────────────────────────────────────────── */

.hero {
  padding: 16px 14px;
  border-radius: 0 0 var(--co-radius-lg) var(--co-radius-lg);
}

.hero-top {
  display: flex;
  align-items: center;
  gap: 8px;
}

.tag-chip {
  display: inline-flex;
  padding: 2px;
  border-radius: var(--co-radius-sm);
  background: var(--co-bg-card);
}

.hero-no {
  font-size: 12px;
  color: var(--co-text-2);
  -webkit-user-select: text;
  user-select: text;
}

.hero-advice {
  margin: 10px 0 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.45;
}

.hero-hint {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--co-text-2);
}

.cd {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: var(--co-radius-md);
  /* ★ 倒计时块用半透明白铺一层，而不是再挑一个颜色 ——
     大卡的底色已经由状态 tone 决定了，这里的角色只是「一块更清楚的信息」。 */
  background: rgba(255, 255, 255, 0.72);
}

.cd-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.cd-label {
  font-size: 12.5px;
  color: var(--co-text-2);
}

.cd-value {
  font-size: 22px;
  font-weight: 600;
  letter-spacing: 0.5px;
}

.cd-note {
  margin: 8px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--co-text-2);
}

/* ── 面板通用 ───────────────────────────────────────────────────────── */

.panel {
  margin: 10px 12px 0;
  padding: 14px;
}

.panel-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.panel-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--co-text-1);
}

.panel-sub {
  font-size: 11.5px;
  color: var(--co-text-3);
}

.panel-note {
  margin: 8px 0 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--co-text-3);
}

/* ── ② 费用明细 ─────────────────────────────────────────────────────── */

.kpi {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px 10px;
  margin-top: 12px;
}

.kpi-cell {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.kpi-label {
  font-size: 11.5px;
  color: var(--co-text-3);
}

.kpi-text {
  font-size: 15px;
  font-weight: 600;
  color: var(--co-text-1);
}

.kpi-hint {
  font-size: 11px;
  line-height: 1.5;
  color: var(--co-text-4);
}

.fee-rows {
  margin: 14px 0 0;
  padding-top: 10px;
  border-top: 1px solid var(--co-border-light);
}

.fee-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 3px 0;
}

.fee-row dt {
  font-size: 12.5px;
  color: var(--co-text-2);
}

.fee-row dd {
  margin: 0;
}

/* ── ③ 分段计费 ─────────────────────────────────────────────────────── */

.bar {
  display: flex;
  height: 10px;
  margin-top: 12px;
  border-radius: 999px;
  overflow: hidden;
  /* ★ 给条一个底色：某段宽度接近 0（比如只有几秒）时，那一格的色块几乎看不见，
     有底色至少不会让整条看起来断掉。 */
  background: var(--co-bg-3);
}

.bar-block {
  height: 100%;
}

.dev-warn {
  margin: 10px 0 0;
  padding: 8px 10px;
  border-radius: var(--co-radius-sm);
  background: var(--co-danger-weak);
  color: var(--co-danger-strong);
  font-size: 11.5px;
  line-height: 1.6;
}

.segments {
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
}

.segment {
  padding: 10px 0;
  border-top: 1px solid var(--co-border-light);
}

.segment:first-child {
  border-top: none;
  padding-top: 0;
}

.seg-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.seg-chip {
  flex: none;
  padding: 1px 6px;
  border-radius: var(--co-radius-sm);
  font-size: 11.5px;
  line-height: 1.6;
}

.seg-range {
  font-size: 12.5px;
  color: var(--co-text-2);
}

.seg-duration {
  margin-left: auto;
  font-size: 12px;
  color: var(--co-text-3);
}

.seg-body {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  margin-top: 6px;
}

.seg-detail {
  font-size: 12px;
  color: var(--co-text-3);
}

.seg-detail i {
  font-style: normal;
  color: var(--co-text-2);
}

/* ── ④ 事件时间线 ───────────────────────────────────────────────────── */

.timeline {
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
}

.tl-item {
  position: relative;
  display: flex;
  gap: 10px;
  padding-bottom: 14px;
}

.tl-item:last-child {
  padding-bottom: 0;
}

/* 竖线：从圆点往下连到下一条。最后一条不画，否则时间轴会垂出去一截 */
.tl-item::before {
  content: '';
  position: absolute;
  left: 3.5px;
  top: 14px;
  bottom: 0;
  width: 1px;
  background: var(--co-border);
}

.tl-item:last-child::before {
  display: none;
}

.tl-dot {
  flex: none;
  width: 8px;
  height: 8px;
  margin-top: 5px;
  border-radius: 50%;
  /* ★ 用一圈卡片底色的外阴影把竖线「切断」，比给线写 z-index 稳 */
  box-shadow: 0 0 0 2px var(--co-bg-card);
}

.tl-body {
  min-width: 0;
  flex: 1;
}

.tl-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.tl-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--co-text-1);
}

.tl-time {
  font-size: 11.5px;
  color: var(--co-text-3);
}

.tl-chip {
  display: inline-block;
  margin-top: 4px;
  padding: 1px 6px;
  border-radius: var(--co-radius-sm);
  background: var(--co-bg-3);
  color: var(--co-text-2);
  font-size: 11.5px;
  line-height: 1.6;
}

.tl-desc {
  margin: 5px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--co-text-2);
  word-break: break-all;
}

.tl-source {
  margin: 3px 0 0;
  font-size: 11px;
  color: var(--co-text-4);
}

/* ★ 「重复上报已忽略」这类事件表示**什么都没发生**，它的存在反而是好事。
   降饱和让它在时间轴上后退，而不是和真正的状态流转抢注意力。 */
.noop {
  opacity: 0.62;
}

/* ── ⑤ 订单信息 ─────────────────────────────────────────────────────── */

.info {
  margin-top: 10px;
  margin-bottom: 12px;
}

/* ── 底部操作栏 ─────────────────────────────────────────────────────── */

.action-bar {
  box-sizing: border-box;
  max-width: 640px;
  margin-inline: auto;
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 10;
  display: flex;
  gap: 10px;
  padding: 10px 12px;
  padding-bottom: calc(10px + env(safe-area-inset-bottom));
  background: var(--co-bg-card);
  border-top: 1px solid var(--co-border-light);
  box-shadow: var(--co-shadow-md);
}

.bar-btn {
  flex: 1;
}
</style>
