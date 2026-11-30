<script setup lang="ts">
/**
 * 车主端首页 —— 打开 App 的第一屏，也是**充电入口**。
 *
 * 找站搜索在首屏。待处理订单默认展示一笔，优先待支付，其余预览可展开查看。
 *
 * ★★ 为什么对「充电中」和「待支付」各发一次查询，而不是拉一页自己筛 ★★
 *   `pageOrders` **只有 `status` 一个筛选条件**（没有时间范围、没有站点）。
 *   如果只拉「最新 5 条」再自己筛，会出现一个很难解释的现象：
 *   车主昨天开的单还在充电中，但今天已经产生了 6 笔已支付的短单 ——
 *   那笔充电中的单**不在最新 5 条里**，首页显示「没有进行中的充电」，而车正在充。
 *   按状态查就不会漏：两次都是 `status` 等值查询（后端有 `idx_order_status_create`），
 *   比「拉一大页再筛」更便宜，也更准。
 *
 * ★ 两个状态之外为什么没有别的：
 *   · `3 充电结束待结算` —— 结算由后端推进，车主没有任何可做的动作，
 *     它只是屏幕上会自己消失的一行（还会和「待支付」抢占注意力）；
 *   · `6 支付失败` —— 它确实还能重新支付，但入口在订单列表/详情页
 *     （那里有金额明细和二次确认），首页只负责「正在发生的事」和「马上就要到期的事」。
 */

import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import {
  ORDER_STATUS,
  formatCountdown,
  formatKwhLabel,
  formatRelative,
  orderPaymentLabel,
  pendingPayRemainMs,
  resolveAssetUrl,
  type ChargingOrderVO,
  type MemberStationVO,
} from '@chargeops/shared'
import { openHoursText, pageStations } from '@/api/station'
import { pageOrders } from '@/api/order'
import { getWallet } from '@/api/wallet'
import { useSessionStore } from '@/stores/session'
import { useAsyncData } from '@/composables/useAsyncData'
import { usePagedList } from '@/composables/usePagedList'
import MoneyText from '@/components/MoneyText.vue'
import OrderStatusTag from '@/components/OrderStatusTag.vue'
import PageState from '@/components/PageState.vue'

const router = useRouter()
const session = useSessionStore()

/**
 * 每种状态最多预览三笔，其余可从「全部订单」进入。
 *
 * ★ 3 而不是 10：首页不是订单列表。超过 3 条说明车主有一堆单子没处理，
 *   这时候该看的是「全部订单」，而不是在首页无限往下堆。
 */
const ONGOING_PAGE_SIZE = 3

// ══════════════════════════════════════════════════════════════════════════
// 钱包
// ══════════════════════════════════════════════════════════════════════════

const walletQuery = useAsyncData(getWallet)

/**
 * ★ 用 `computed` 转一层，而不是在模板里写 `walletQuery.data.value.balance`。
 *   `useAsyncData` 返回的是「装着 ref 的普通对象」，模板**只解包顶层绑定** ——
 *   嵌套的 `walletQuery.data` 在模板里仍然是一个 ref 对象，
 *   写 `.value` 能跑，但和页面里其它读法不一致，很容易被下一个人改错。
 */
const balance = computed(() => walletQuery.data.value?.balance ?? null)
const frozen = computed(() => walletQuery.data.value?.frozenAmount ?? null)
/** ★ 只用来决定钱包卡右侧显示「充值 / 明细」还是「加载失败」—— 失败不该把整张卡变空。 */
const walletFailed = computed(() => walletQuery.failed.value)

// ══════════════════════════════════════════════════════════════════════════
// 进行中订单（充电中 + 待支付）
// ══════════════════════════════════════════════════════════════════════════

const chargingQuery = useAsyncData(() =>
  pageOrders({ pageNum: 1, pageSize: ONGOING_PAGE_SIZE, status: ORDER_STATUS.CHARGING }),
)
const pendingQuery = useAsyncData(() =>
  pageOrders({ pageNum: 1, pageSize: ONGOING_PAGE_SIZE, status: ORDER_STATUS.PENDING_PAY }),
)

/**
 * 合并两个查询的结果，**待支付排在前面**。
 *
 * ★ 顺序的理由是「有没有截止时间」：待支付有 15 分钟窗口
 *   （超时会被定时任务扫成「支付失败」），充电中只是正在发生、没有 deadline。
 *   有 deadline 的排在前面是唯一能让人不误事的排法。
 */
const ongoingOrders = computed<ChargingOrderVO[]>(() => [
  ...(pendingQuery.data.value?.records ?? []),
  ...(chargingQuery.data.value?.records ?? []),
])

const ordersExpanded = ref(false)
const visibleOrders = computed(() =>
  ordersExpanded.value ? ongoingOrders.value : ongoingOrders.value.slice(0, 1),
)
const orderLoadError = computed(() => {
  if (chargingQuery.failed.value && pendingQuery.failed.value) return '订单加载失败'
  if (pendingQuery.failed.value) return '待支付订单加载失败'
  if (chargingQuery.failed.value) return '充电中订单加载失败'
  return ''
})

async function reloadOngoing(): Promise<void> {
  await Promise.all([pendingQuery.reload(), chargingQuery.reload()])
}

// ── 待支付倒计时 ────────────────────────────────────────────────────────────

const nowMs = ref(Date.now())
let tickTimer: number | undefined

/**
 * 倒计时只在**真的有待支付订单**时推进。
 *
 * ★ 不加这个判断的话，首页每秒都会有一个 `ref` 变化 —— 整页（含站点列表的
 *   v-for）跟着重渲染一次。数字上不贵，但这是**白烧的电**：没有待支付订单时
 *   没有任何人在看这个秒数。
 */
onMounted(() => {
  tickTimer = window.setInterval(() => {
    if (pendingQuery.data.value?.records?.length) nowMs.value = Date.now()
  }, 1000)
})

onUnmounted(() => {
  if (tickTimer !== undefined) window.clearInterval(tickTimer)
})

/**
 * 待支付剩余时间文案。
 *
 * ★ 后端**没有**返回过期时间：它的超时是定时任务按 `settle_time < now - 15min`
 *   扫出来的（5 分钟一轮），所以「过期时刻」只能由结算时间推算。
 *   → 文案必须是「预计支付窗口结束」而不是「已超时」：本地到点**不等于**状态已变，
 *     最长可能晚 5 分钟才被扫到。说「已超时」会让人以为系统坏了。
 */
function countdownText(order: ChargingOrderVO): string {
  const ms = pendingPayRemainMs(order.settleTime, nowMs.value)
  if (ms === null) return ''
  if (ms <= 0) return '预计已过支付窗口，请尽快支付'
  return `预计剩余 ${formatCountdown(ms)}`
}

/**
 * 倒计时归零时，**主动重拉一次**待支付列表。
 *
 * ★ 同上：到点不等于立刻变状态（定时任务 5 分钟才扫一轮）。
 *   主动拉这一次，是为了让「已经变成 6 支付失败」的单子从这张卡上消失 ——
 *   否则用户会对着一个后端已经判死的单子反复点「去支付」。
 * ★ 每个订单只触发一次（`reloadedFor`），否则每秒都会发一个请求。
 */
const reloadedFor = new Set<number>()
watch(nowMs, () => {
  for (const order of pendingQuery.data.value?.records ?? []) {
    const ms = pendingPayRemainMs(order.settleTime, nowMs.value)
    if (ms !== null && ms <= 0 && !reloadedFor.has(order.id)) {
      reloadedFor.add(order.id)
      void pendingQuery.reload()
      break
    }
  }
})

/** 卡片右侧的金额：能付的时候就显示应付，否则退到账单总额。 */
function orderAmount(order: ChargingOrderVO): string | number | null {
  return order.payAmount ?? order.totalAmount ?? null
}

function chargingSummary(order: ChargingOrderVO): string {
  const started = formatRelative(order.startTime ?? order.createTime)
  const energy = order.totalEnergyKwh == null ? '' : ` · 已充 ${formatKwhLabel(order.totalEnergyKwh)}`
  return `${started} 开始${energy}`
}

/**
 * 卡片上的主按钮。
 *
 * ★ 两个状态都只是**跳转**，支付动作本身留在订单详情页 ——
 *   那里有金额明细、二次确认和「余额不足 → 充值后再付」的完整分支。
 *   在一个入口点两下就把钱扣掉，是首页最不该做的事（后端没有幂等键）。
 *   `action=pay` 是给详情页的一个提示：用户是奔着支付来的，可以直接把支付区推到眼前。
 */
function primaryAction(order: ChargingOrderVO): void {
  const isPending = order.status === ORDER_STATUS.PENDING_PAY
  void router.push({
    name: 'order-detail',
    params: { id: order.id },
    query: isPending ? { action: 'pay' } : undefined,
  })
}

// ══════════════════════════════════════════════════════════════════════════
// 站点搜索 + 无限滚动
// ══════════════════════════════════════════════════════════════════════════

const keyword = ref('')
const submittedKeyword = ref('')
const city = ref('')

/**
 * ★ 必须**解构**：`usePagedList` 返回的是一堆 `ref`，
 *   而模板里 `list.loading` 这样的嵌套属性**不会自动解包** ——
 *   `v-model:loading="list.loading"` 会编译成「把布尔值赋给 list.loading」，
 *   直接把那个 ref 覆盖掉。解构到顶层之后，模板的赋值会被编译成 `.value = ...`。
 */
const {
  rows: stationRows,
  total: stationTotal,
  loading: stationLoading,
  firstLoading: stationFirstLoading,
  finished: stationFinished,
  error: stationError,
  loadMore: stationLoadMore,
  refresh: stationRefresh,
  reset: stationReset,
} = usePagedList<MemberStationVO>({
  // ★ 只传后端 DTO 上真实存在的两个条件（`name` 模糊 / `city` 精确）。
  //   空串会被 `createHttp` 的 cleanParams 丢掉，所以「没填」不会变成 `name=`。
  params: () => ({ name: submittedKeyword.value || undefined, city: city.value || undefined }),
  fetch: (query) => pageStations(query),
})

/**
 * 城市选项来自**已经翻到过的行**，不是一个全量城市字典。
 *
 * ★ 为什么必须是「选」而不是「输入」：后端 `city` 是**精确匹配**
 *   （见 `MemberStationPageQueryDTO` 的类注释：城市是从列表里选的，站名才是手敲的）。
 *   手敲一个「深圳」而库里存的是「深圳市」，会得到空列表 —— 而用户看不出
 *   是自己少打了一个字，只会以为「这个 App 搜不到深圳」。
 *
 * ★ 边界要说清楚：选项是**增量**的，翻到过的城市才会出现。
 *   后端没有「城市列表」接口，所以这里做不到全量 ——
 *   筛选结果本身是对的（精确匹配），不全的只是那一排按钮。
 */
const knownCities = ref<string[]>([])
watch(stationRows, (rows) => {
  const seen = new Set(knownCities.value)
  let added = false
  for (const row of rows) {
    if (row.city && !seen.has(row.city)) {
      seen.add(row.city)
      added = true
    }
  }
  if (added) knownCities.value = [...seen]
})

/**
 * 名称搜索**只在提交时触发**（回车 / 清空），不做输入即搜。
 *
 * ★ 后端对 `name` 做的是 `LIKE CONCAT('%', ?, '%')` —— 前后都有通配符，
 *   索引用不上。每敲一个字发一次，就是一串全表扫 + 一串分页请求。
 *   手机键盘上「打完一个词」比「每敲一下就刷新列表」也更符合预期。
 */
function applyFilters(): void {
  submittedKeyword.value = keyword.value.trim()
  // ★ 改筛选条件必须走 reset()：usePagedList 的 pageNum 只在 reset 里回到 1，
  //   直接 loadMore 会从「上一次的第 2 页」接着翻。
  void stationReset()
}

function pickCity(value: string): void {
  if (city.value === value) return
  city.value = value
  applyFilters()
}

function clearFilters(): void {
  keyword.value = ''
  city.value = ''
  applyFilters()
}

const filterActive = computed(() => submittedKeyword.value !== '' || city.value !== '')

// ══════════════════════════════════════════════════════════════════════════
// 展示辅助
// ══════════════════════════════════════════════════════════════════════════

/** `07:00 - 22:00`；缺一个端点返回 null（`openHoursText` 不猜「24 小时」）。 */
function hoursOf(station: MemberStationVO): string | null {
  return openHoursText(station.openTime, station.closeTime)
}

/** 地址缺省时退到省市区拼串，再缺就明说没有 —— 不要显示一个空行让人以为是渲染坏了。 */
function addressOf(station: MemberStationVO): string {
  if (station.address) return station.address
  const region = [station.province, station.city, station.district].filter(Boolean).join(' ')
  return region || '暂无地址信息'
}

/** 昵称首字。★ 用 `Array.from` 而不是 `charAt(0)`：emoji 昵称会被 charAt 劈成半个字符。 */
const avatarText = computed(() => Array.from(session.displayName.trim())[0] ?? '车')

/**
 * ★ 头像必须过 `resolveAssetUrl()`：后端存的是**绝对地址**
 *   （`http://localhost:8081/img/x.jpg`），直接塞进 `src` 会绕开 Vite 代理直连 8081，
 *   换后端地址就整片挂掉。同 `api/member.ts` 的上传返回值处理。
 */
const avatarUrl = computed(() => resolveAssetUrl(session.avatar))

/** 问候语按本机时刻取 —— 这里用的是「现在几点」，不是解析后端时间字符串。 */
const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 11) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

function gotoProfile(): void {
  void router.push({ name: 'profile' })
}

function gotoWallet(): void {
  void router.push({ name: 'wallet' })
}

function gotoOrders(): void {
  void router.push({ name: 'orders' })
}

/**
 * 进站点详情。
 *
 * ★★ 为什么把站点信息塞进 query ★★
 *   车主端**没有「站点详情」接口** —— `MemberStationController` 只有
 *   `GET /station/page` 和 `GET /connector/by-station/{id}` 两个端点，
 *   而枪列表里**不含站点名/地址/电话**（它是枪的 VO）。
 *   所以详情页顶部那行信息只能由这里带过去。
 *
 *   ★ 放 query 而不是 `history.state`：query 在**刷新之后还在**。
 *     H5 上用户按刷新、或从微信里重新打开同一个地址都很常见，
 *     而 state 一刷新就没了 —— 那时详情页会退化成「只有一排枪，不知道是哪个站」。
 *   ★ 只带展示字段，不带任何金额/状态：这些是「看一眼」的信息，
 *     站点真正的数据源是枪列表接口，query 里的值过期了也不会造成错误判断。
 */
function gotoStation(station: MemberStationVO): void {
  const hours = hoursOf(station)
  void router.push({
    name: 'station-detail',
    params: { id: station.id },
    query: {
      name: station.name,
      ...(station.address ? { addr: station.address } : {}),
      ...(hours ? { hours } : {}),
      ...(station.servicePhone ? { phone: station.servicePhone } : {}),
    },
  })
}

// ── 下拉刷新 ───────────────────────────────────────────────────────────────

const refreshing = ref(false)

/** 下拉刷新把**整屏**都重拉一遍：首页上的三块数据是同一批「现在的事实」。 */
async function onRefresh(): Promise<void> {
  try {
    await Promise.all([reloadOngoing(), walletQuery.reload(), stationRefresh()])
  } finally {
    // ★ `finally` 里必须置回 false：不置回，下拉指示器会一直转，
    //   用户以为还在刷新，就会一直等下去。
    refreshing.value = false
  }
}

// ── 首屏 ───────────────────────────────────────────────────────────────────

onMounted(() => {
  /**
   * ★★ 这一行是必须的，不能靠 `van-list` 的 `immediate-check` ★★
   *   `usePagedList` 的 `pageNum` 初值是 1，而 `loadMore()` 请求的是 `pageNum + 1`。
   *   如果让 van-list 在挂载时自动触发 `@load`，它会去请求**第 2 页**，
   *   于是第 1 页的数据永远没有机会被加载（列表从第 11 条开始显示）。
   *   → 模板里关掉了 `immediate-check`，由这里显式拉第 1 页（`refresh()` 走 replace）。
   *   ★ 之后每一页的自动衔接由 van-list 自己保证：它 watch 了 loading/finished/error，
   *     每次加载结束都会重新判断「还没填满一屏就继续拉」。
   */
  void stationRefresh()
})
</script>

<template>
  <main class="home">
    <van-pull-refresh v-model="refreshing" @refresh="onRefresh">
      <div class="body">
        <header class="topline">
          <strong class="brand" lang="en">Charge<span>Ops</span></strong>
          <button type="button" class="profile-button" aria-label="个人中心" @click="gotoProfile">
            <img v-if="avatarUrl" class="avatar" :src="avatarUrl" alt="" />
            <span v-else class="avatar avatar-text">{{ avatarText }}</span>
          </button>
        </header>

        <section class="finder" aria-labelledby="finder-title">
          <p class="greeting">{{ greeting }}，{{ session.displayName }}</p>
          <h1 id="finder-title">查找充电站</h1>
          <van-search v-model="keyword" class="search" shape="round" background="transparent"
            placeholder="搜索站点名称" aria-label="搜索站点名称" @search="applyFilters" @clear="applyFilters" />
        </section>

        <button type="button" class="wallet surface" @click="gotoWallet">
          <span class="wallet-icon"><van-icon name="balance-o" /></span>
          <span class="wallet-main">
            <span class="wallet-label">可用余额</span>
            <MoneyText :value="balance" size="lg" strong />
          </span>
          <span class="wallet-side">
            <span class="wallet-action">{{ walletFailed ? '余额加载失败' : '充值 / 明细' }} <van-icon name="arrow" /></span>
            <span v-if="frozen != null" class="wallet-sub">冻结 <MoneyText :value="frozen" size="sm" /></span>
          </span>
        </button>

        <section v-if="ongoingOrders.length || orderLoadError" class="ongoing surface" aria-labelledby="ongoing-title">
          <div class="section-head">
            <h2 id="ongoing-title">待处理订单</h2>
            <button v-if="ongoingOrders.length > 1" type="button" class="expand"
              :aria-expanded="ordersExpanded" aria-controls="home-orders" @click="ordersExpanded = !ordersExpanded">
              {{ ordersExpanded ? '收起' : `另 ${ongoingOrders.length - 1} 笔` }}
              <van-icon :name="ordersExpanded ? 'arrow-up' : 'arrow-down'" />
            </button>
            <button type="button" class="link all-orders" @click="gotoOrders">全部订单 <van-icon name="arrow" /></button>
          </div>
          <p v-if="orderLoadError" class="order-error" role="status">
            {{ orderLoadError }} <button class="link" type="button" @click="reloadOngoing">重试</button>
          </p>
          <ul id="home-orders" class="order-list">
            <li v-for="order in visibleOrders" :key="order.id">
              <button type="button" class="order-row" @click="primaryAction(order)">
                <span class="order-main">
                  <span class="order-line">
                    <OrderStatusTag :status="order.status" />
                    <span v-if="order.status === ORDER_STATUS.PENDING_PAY" class="countdown co-num">{{ countdownText(order) }}</span>
                  </span>
                  <span class="order-no co-num">{{ order.orderNo }}</span>
                  <span v-if="order.status === ORDER_STATUS.CHARGING" class="order-sub">{{ chargingSummary(order) }}</span>
                  <span class="order-sub"><span v-if="order.simulatedCharging">模拟设备 · </span>{{ orderPaymentLabel(order.payMethod, order.paymentMode) }}</span>
                </span>
                <span class="order-side">
                  <MoneyText v-if="orderAmount(order) != null" :value="orderAmount(order)" size="md" strong />
                  <span class="order-action">{{ order.status === ORDER_STATUS.PENDING_PAY ? (order.paymentMode === 'demo' ? '去模拟支付' : '去支付') : '看详情' }} <van-icon name="arrow" /></span>
                </span>
              </button>
            </li>
          </ul>
        </section>

        <section class="stations" aria-labelledby="stations-title">
          <div class="section-head">
            <h2 id="stations-title">充电站列表</h2>
            <span v-if="stationTotal > 0" class="total co-num">共 {{ stationTotal }} 个站点</span>
          </div>
          <div v-if="knownCities.length >= 2" class="cities" role="group" aria-label="按城市筛选">
            <button type="button" class="chip" :aria-pressed="!city" @click="pickCity('')">全部城市</button>
            <button v-for="item in knownCities" :key="item" type="button" class="chip"
              :aria-pressed="city === item" @click="pickCity(item)">{{ item }}</button>
          </div>

          <van-list v-model:loading="stationLoading" v-model:error="stationError" :finished="stationFinished"
            :immediate-check="false" :finished-text="stationRows.length ? '已显示全部站点' : ''"
            :error-text="stationRows.length ? '加载失败，点击重试' : ''" @load="stationLoadMore">
            <PageState v-if="stationFirstLoading" kind="loading" title="正在加载充电站…" />
            <PageState v-else-if="!stationRows.length && stationError" kind="error"
              title="站点列表加载失败" @retry="stationRefresh" />
            <PageState v-else-if="!stationRows.length && filterActive" kind="filtered"
              title="没有符合条件的站点" description="换个站名，或清空筛选查看全部站点。">
              <van-button size="small" round plain type="primary" @click="clearFilters">清空筛选</van-button>
            </PageState>
            <PageState v-else-if="!stationRows.length" kind="empty" title="暂时没有可用的充电站"
              description="开放运营的充电站会显示在这里。" />

            <ul v-else class="station-list">
              <li v-for="station in stationRows" :key="station.id">
                <button type="button" class="station surface" @click="gotoStation(station)">
                  <span class="s-head">
                    <strong class="s-name">{{ station.name }}</strong>
                    <span class="s-guns co-num" :class="{ available: station.idleConnectorCount > 0 }">
                      <template v-if="!station.connectorCount">暂无充电枪</template>
                      <template v-else-if="!station.idleConnectorCount">暂无空闲</template>
                      <template v-else>空闲 {{ station.idleConnectorCount }}/{{ station.connectorCount }} 把</template>
                    </span>
                  </span>
                  <span class="s-addr"><van-icon name="location-o" />{{ addressOf(station) }}</span>
                  <span v-if="hoursOf(station) || station.operator" class="s-meta">
                    <span v-if="hoursOf(station)" class="co-num"><van-icon name="clock-o" />{{ hoursOf(station) }}</span>
                    <span v-if="station.operator" class="s-operator">{{ station.operator }}</span>
                  </span>
                </button>
              </li>
            </ul>
          </van-list>
        </section>
      </div>
    </van-pull-refresh>
  </main>
</template>

<style scoped>
.home {
  color: var(--co-text-1);
  background: var(--co-bg-page);
}
.body { max-width: 640px; margin-inline: auto; padding: 0 16px 8px; }
.home button { font-family: inherit; cursor: pointer; }
.home button:focus-visible { outline: 2px solid var(--co-primary); outline-offset: -2px; }

.topline, .wallet, .section-head, .order-row, .s-head, .s-meta {
  display: flex;
  align-items: center;
}
.topline { min-height: 54px; justify-content: space-between; }
.brand { color: #172e51; font-size: 23px; letter-spacing: -.055em; }
.brand span { color: var(--co-primary); }
.profile-button { display: grid; width: 44px; height: 44px; place-items: center; border: 0; background: transparent; }
.avatar { width: 32px; height: 32px; border-radius: 50%; object-fit: cover; }
.avatar-text {
  display: grid;
  place-items: center;
  color: var(--co-primary-strong);
  background: #e0ecff;
  font-size: 15px;
  font-weight: 650;
}

.finder {
  padding: 17px 16px 12px;
  border: 1px solid #d9e5f3;
  border-radius: 16px;
  background: linear-gradient(90deg, #eaf3ff 4%, rgb(234 243 255 / 92%) 29%, rgb(234 243 255 / 16%) 66%),
    url('@chargeops/shared/assets/charging-station.webp') center 52% / cover no-repeat, #eaf3ff;
}
.greeting { margin: 0; max-width: 56%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #365471; font-size: 13px; }
.finder h1 { margin: 4px 0 16px; font-size: 28px; line-height: 1.18; letter-spacing: -.055em; color: #152c4a; }
.finder :deep(.van-search) { padding: 0; }
.finder :deep(.van-search__content) { background: #fff; border: 1px solid #d4deeb; }
.finder :deep(.van-search__field) { align-items: center; padding-block: 6px; }
.finder :deep(.van-field__left-icon) { color: var(--co-primary); }
.finder :deep(input::placeholder) { color: #64758a; }

.surface { border: 1px solid #e0e6ee; border-radius: 13px; background: var(--co-bg-card); }
.wallet, .order-row, .station { width: 100%; box-sizing: border-box; text-align: left; }
.wallet { gap: 11px; margin-block: 10px; padding: 12px 14px; color: inherit; }
.wallet-icon {
  display: grid;
  flex: 0 0 37px;
  height: 37px;
  place-items: center;
  border-radius: 10px;
  color: var(--co-primary-strong);
  background: var(--co-primary-weak);
  font-size: 22px;
}
.wallet-main, .wallet-side, .order-main, .order-side { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.wallet-label, .wallet-sub, .order-no, .order-sub, .total, .s-meta { color: #5c6c80; font-size: 12px; }
.wallet-side, .order-side { margin-left: auto; align-items: flex-end; }
.wallet-sub :deep(.money), .wallet-sub :deep(.sym) { font-size: inherit; color: inherit; }
.wallet-action, .link, .order-action { color: var(--co-primary-strong); font-size: 13px; }
.wallet-action .van-icon, .link .van-icon, .order-action .van-icon { font-size: 11px; }

.ongoing { padding: 10px 14px 3px; }
.section-head { min-height: 32px; gap: 8px; }
.section-head h2 { margin: 0; font-size: 17px; line-height: 1.4; }
.link, .expand { border: 0; background: none; padding: 4px 0; }
.all-orders, .total { margin-left: auto; }
.expand { color: #52667e; font-size: 12px; }
.expand .van-icon { font-size: 10px; }
.order-error { margin: 5px 0; font-size: 13px; color: var(--co-danger-strong); }
.order-list, .station-list { list-style: none; margin: 0; padding: 0; }
.order-row { justify-content: space-between; gap: 8px; padding: 9px 0; border: 0; border-top: 1px solid var(--co-border-light); color: inherit; background: transparent; }
.order-line { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.countdown { color: var(--co-warning-strong); font-size: 12px; }
.order-no, .order-sub { overflow-wrap: anywhere; }
.order-side { flex: 0 0 auto; }

.stations { margin-top: 16px; }
.stations .section-head h2 { font-size: 20px; }
.cities { display: flex; gap: 8px; flex-wrap: wrap; margin: 4px 0 10px; }
.chip { min-height: 34px; padding: 4px 13px; border: 1px solid #dce3ec; border-radius: 18px; background: #fff; color: #44536a; font-size: 13px; }
.chip[aria-pressed="true"] { background: var(--co-primary); border-color: var(--co-primary); color: white; }
.station-list { display: grid; gap: 9px; margin-top: 8px; }
.station { display: grid; gap: 7px; padding: 13px 14px; color: inherit; }
.s-head { align-items: flex-start; justify-content: space-between; gap: 8px; }
.s-name { font-size: 16px; line-height: 1.4; overflow-wrap: anywhere; }
.s-guns { flex: 0 0 auto; padding: 3px 8px; border-radius: 6px; background: #f0f2f5; color: #596679; font-size: 12px; font-weight: 600; }
.s-guns.available { color: #136447; background: #e5f5ed; }
.s-addr, .s-meta > span { display: inline-flex; align-items: baseline; gap: 5px; }
.s-addr { font-size: 13px; color: #41536a; overflow-wrap: anywhere; }
.s-meta { flex-wrap: wrap; gap: 4px 12px; }
.s-meta .van-icon, .s-addr .van-icon { flex-shrink: 0; }
.s-operator { margin-left: auto; }
@media (max-width: 355px) {
  .body { padding-inline: 11px; }
  .wallet { padding-inline: 10px; }
  .ongoing { padding-inline: 10px; }
}
</style>
