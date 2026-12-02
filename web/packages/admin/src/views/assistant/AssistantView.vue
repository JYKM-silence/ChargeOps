<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { ApiError, type AnalyticsPaymentScope, type AssistantReply, type AssistantStatus } from '@chargeops/shared'
import { askAssistant, fetchAssistantStatus } from '@/api/assistant'
import CoIcon from '@/components/CoIcon.vue'
import AnalyticsDetails from '../analytics/AnalyticsDetails.vue'
import { PAYMENT_SCOPE_LABELS, type AnalyticsDetailTarget } from '../analytics/presentation'
import AssistantEvidence from './AssistantEvidence.vue'

const examples = [
  { label: '经营问数', icon: 'dashboard', question: '本月每天充电量和订单量' },
  { label: '设备运维', icon: 'charger', question: '现在有哪些离线充电桩？' },
  { label: '运维工单', icon: 'ticket', question: '查看 1 号桩最近的告警，并起草一份巡检工单' },
] as const

const model = shallowRef<AssistantStatus>()
const statusError = ref(false)
const checkPending = ref(false)
const question = ref('')
const paymentScope = ref<AnalyticsPaymentScope>('REAL')
const pendingQuestion = ref('')
const failure = ref('')
const turns = shallowRef<{ question: string; reply: AssistantReply }[]>([])
const detailTarget = shallowRef<AnalyticsDetailTarget | null>(null)
const input = ref<HTMLTextAreaElement>()
const feed = ref<HTMLElement>()
let request: AbortController | undefined

const pending = computed(() => Boolean(pendingQuestion.value))
const canSend = computed(() => model.value?.configured && !pending.value && Boolean(question.value.trim()))
const providerLabel = computed(() => {
  if (checkPending.value) return '检查模型配置中'
  if (statusError.value) return '模型状态未知'
  if (model.value?.demo) return '演示数据'
  return model.value?.configured ? `${model.value.provider} 已配置` : 'DeepSeek 未配置'
})

async function checkStatus(): Promise<void> {
  if (checkPending.value) return
  checkPending.value = true
  statusError.value = false
  try {
    model.value = await fetchAssistantStatus()
  } catch {
    statusError.value = true
  } finally {
    checkPending.value = false
  }
}

function useExample(example: string): void {
  question.value = example
  input.value?.focus()
}

async function showLatestTurn(): Promise<void> {
  await nextTick()
  const latest = feed.value?.lastElementChild
  if (feed.value && latest instanceof HTMLElement) feed.value.scrollTop = latest.offsetTop
}

async function submit(): Promise<void> {
  if (!canSend.value) return
  const value = question.value.trim()
  const controller = new AbortController()
  request = controller
  failure.value = ''
  pendingQuestion.value = value
  question.value = ''
  void showLatestTurn()

  try {
    const reply = await askAssistant({
      question: value,
      paymentScope: paymentScope.value,
      history: turns.value.slice(-3).map(turn => ({
        question: turn.question,
        answer: turn.reply.answer.slice(0, 1400),
        deviceIds: [...new Set(turn.reply.devices.flatMap(result => result.rows.map(device => device.id)))].slice(0, 8),
      })),
    }, controller.signal)
    if (controller.signal.aborted) return
    turns.value = [...turns.value, { question: value, reply }]
  } catch (cause) {
    if (controller.signal.aborted) return
    question.value = value
    failure.value = cause instanceof ApiError && cause.kind === 'timeout'
      ? '等待回复超时，问题已保留，可以重试。'
      : cause instanceof Error ? cause.message : '暂时无法获取回复，请重试。'
  } finally {
    if (request === controller) {
      request = undefined
      pendingQuestion.value = ''
      void showLatestTurn()
    }
  }
}

function cancel(): void {
  request?.abort()
  request = undefined
  question.value = pendingQuestion.value
  pendingQuestion.value = ''
  input.value?.focus()
}

function reset(): void {
  turns.value = []
  failure.value = ''
  detailTarget.value = null
  question.value = ''
  input.value?.focus()
}

function submitOnEnter(event: KeyboardEvent): void {
  if (event.isComposing || event.keyCode === 229 || event.shiftKey) return
  event.preventDefault()
  void submit()
}

onMounted(checkStatus)
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <div class="workspace">
    <header class="workspace-heading">
      <div class="heading-copy">
        <span class="assistant-symbol" aria-hidden="true"><CoIcon name="search" :size="26" /></span>
        <p>经营问数、设备诊断与运维工单，在同一段对话里处理。</p>
      </div>
      <span class="provider" :class="{ ready: model?.configured }" role="status">{{ providerLabel }}</span>
    </header>

    <div class="workspace-grid">
      <section class="chat" aria-label="助手对话">
        <div v-if="statusError || (!checkPending && model && !model.configured)" class="model-note" role="status">
          <CoIcon name="warning" :size="17" />
          <span>{{ statusError ? '暂时无法读取助手状态。' : '请在后端设置 DEEPSEEK_API_KEY 并重启服务。' }}</span>
          <button type="button" @click="checkStatus">重新检查</button>
        </div>

        <div ref="feed" class="feed" :class="{ 'feed-empty': !turns.length && !pending }" aria-label="对话记录"
          tabindex="0">
          <div v-if="!turns.length && !pending" class="welcome">
            <h3>今天想查什么？</h3>
            <p>可以直接填入示例，也可以用自己的话提问。</p>
            <div class="examples" aria-label="问题示例">
              <button v-for="example in examples" :key="example.label" type="button" @click="useExample(example.question)">
                <span><CoIcon :name="example.icon" :size="17" />{{ example.label }}</span>
                <small>{{ example.question }}</small>
                <CoIcon name="chevron-right" :size="16" class="example-arrow" />
              </button>
            </div>
          </div>

          <article v-for="(turn, index) in turns" :key="index" class="turn">
            <p class="question">{{ turn.question }}</p>
            <div class="reply">
              <span class="reply-label"><CoIcon name="search" :size="15" />管理助手</span>
              <p class="reply-text">{{ turn.reply.answer }}</p>
              <AssistantEvidence :reply="turn.reply" @open-details="detailTarget = $event" />
            </div>
          </article>

          <article v-if="pending" class="turn">
            <p class="question">{{ pendingQuestion }}</p>
            <p class="waiting" role="status"><span class="waiting-dot" />正在读取数据并生成回复…</p>
          </article>
        </div>

        <form class="composer" :aria-busy="pending" @submit.prevent="submit">
          <p v-if="failure" class="request-error" role="alert">{{ failure }}</p>
          <label for="assistant-question">你的问题</label>
          <textarea id="assistant-question" ref="input" v-model="question" :readonly="pending" maxlength="500"
            rows="2" placeholder="描述你要查询的数据、设备或工单" @keydown.enter="submitOnEnter" />
          <div class="composer-actions">
            <label class="scope"><span>支付口径</span>
              <select v-model="paymentScope" :disabled="pending">
                <option v-for="(label, scope) in PAYMENT_SCOPE_LABELS" :key="scope" :value="scope">{{ label }}</option>
              </select>
            </label>
            <div class="send-actions">
              <el-button v-if="pending" native-type="button" @click="cancel">取消等待</el-button>
              <template v-else>
                <button v-if="turns.length" class="new-chat" type="button" @click="reset">新对话</button>
                <el-button type="primary" native-type="submit" :disabled="!canSend" class="send">
                  {{ failure ? '重试' : '发送' }}<CoIcon name="chevron-right" :size="15" />
                </el-button>
              </template>
            </div>
          </div>
        </form>
      </section>

      <aside class="shortcuts" aria-label="管理入口">
        <h3>管理入口</h3>
        <RouterLink to="/dashboard"><CoIcon name="dashboard" :size="18" /><span>经营概览</span><CoIcon name="chevron-right" :size="15" /></RouterLink>
        <RouterLink to="/charger"><CoIcon name="charger" :size="18" /><span>充电桩管理</span><CoIcon name="chevron-right" :size="15" /></RouterLink>
        <RouterLink to="/maintenance-ticket"><CoIcon name="ticket" :size="18" /><span>运维工单台账</span><CoIcon name="chevron-right" :size="15" /></RouterLink>
        <p>报表数值可查看订单明细。工单经确认后进入台账。</p>
      </aside>
    </div>

    <AnalyticsDetails :target="detailTarget" @close="detailTarget = null" />
  </div>
</template>

<style scoped>
.workspace { max-width: 1320px; min-width: 0; margin: 0 auto; display: grid; gap: 18px; color: var(--co-text-1); }
.workspace-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px 22px;
  padding: 21px 23px;
  border: 1px solid #d7e4f6;
  border-radius: 14px;
  background: linear-gradient(112deg, #ecf3ff 0%, #f8fbff 61%, var(--co-bg-card) 100%);
}
.heading-copy { display: flex; align-items: center; gap: 13px; min-width: 0; }
.assistant-symbol {
  display: grid;
  place-items: center;
  flex: 0 0 47px;
  height: 47px;
  border-radius: 12px;
  background: #dceaff;
  color: var(--co-primary-strong);
}
h3, p { margin: 0; }
.heading-copy p { font-size: 15px; font-weight: 600; line-height: 1.55; }
.provider { flex: 0 0 auto; padding: 5px 9px; border: 1px solid var(--co-border); border-radius: 100px; background: var(--co-bg-card); color: var(--co-text-2); font-size: 12px; }
.provider::before { display: inline-block; content: ''; width: 6px; height: 6px; margin-inline-end: 5px; border-radius: 50%; background: #ad7530; }
.provider.ready::before { background: #27866b; }

.workspace-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(182px, 230px); align-items: start; gap: 17px; }
.chat, .shortcuts { min-width: 0; border: 1px solid var(--co-border); border-radius: 14px; background: var(--co-bg-card); }
.model-note { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 9px; margin: 14px 16px 0; padding: 9px 11px; background: #fff6e6; color: #77470f; border-radius: 8px; font-size: 13px; overflow-wrap: anywhere; }
.model-note span { flex: 1 1 190px; min-width: 0; }
.model-note button, .new-chat { border: 0; padding: 4px 2px; background: transparent; color: var(--co-primary-strong); font: inherit; cursor: pointer; }
.model-note button:hover, .new-chat:hover { text-decoration: underline; }
.feed { position: relative; min-height: 290px; max-height: max(300px, min(58vh, 660px)); padding: 20px; overflow-y: auto; overscroll-behavior: contain; }
.feed-empty { display: grid; align-items: center; }
.welcome { max-width: 650px; width: 100%; margin: 0 auto; }
.welcome h3 { font-size: 20px; }
.welcome > p { margin: 6px 0 16px; color: var(--co-text-2); font-size: 13px; }
.examples { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 9px; }
.examples button {
  position: relative;
  display: grid;
  align-content: start;
  gap: 7px;
  min-width: 0;
  padding: 11px 27px 11px 10px;
  border: 1px solid var(--co-border);
  border-radius: 10px;
  background: #f8faff;
  color: var(--co-text-1);
  text-align: start;
  cursor: pointer;
}
.examples button:hover { border-color: #b7cef1; background: #eef5ff; }
.examples span { display: flex; align-items: center; gap: 6px; color: var(--co-primary-strong); font-size: 13px; font-weight: 650; }
.examples small { font-size: 12px; line-height: 1.55; }
.example-arrow { position: absolute; top: 12px; right: 8px; color: var(--co-primary-strong); }

.turn { display: grid; gap: 12px; padding: 4px 0 18px; }
.turn + .turn { border-top: 1px solid var(--co-border-light); padding-top: 18px; }
.question { justify-self: end; max-width: min(84%, 660px); padding: 9px 12px; border-radius: 11px 11px 3px 11px; background: #e9f1ff; font-size: 14px; white-space: pre-wrap; overflow-wrap: anywhere; }
.reply { display: grid; gap: 9px; min-width: 0; }
.reply-label { display: flex; align-items: center; gap: 6px; color: var(--co-primary-strong); font-size: 12px; font-weight: 650; }
.reply-text { white-space: pre-wrap; overflow-wrap: anywhere; font-size: 14px; line-height: 1.7; }
.waiting { display: flex; align-items: center; gap: 8px; color: var(--co-text-2); font-size: 13px; }
.waiting-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--co-primary); }

.composer { display: grid; gap: 7px; padding: 14px 16px; border-top: 1px solid var(--co-border); }
.composer > label { color: var(--co-text-1); font-size: 13px; font-weight: 650; }
textarea {
  width: 100%;
  min-height: 65px;
  box-sizing: border-box;
  padding: 8px 9px;
  resize: vertical;
  border: 1px solid var(--co-border);
  border-radius: 8px;
  background: var(--co-bg-card);
  color: var(--co-text-1);
  font: inherit;
  font-size: 14px;
  line-height: 1.55;
}
.composer-actions, .send-actions, .scope { display: flex; align-items: center; gap: 7px 10px; }
.composer-actions { flex-wrap: wrap; justify-content: space-between; }
.send-actions { margin-inline-start: auto; }
.scope, .new-chat { font-size: 12px; }
.scope { color: var(--co-text-2); }
.scope select { min-width: 115px; height: 32px; padding-inline: 7px; border: 1px solid var(--co-border); border-radius: 7px; background: var(--co-bg-card); color: var(--co-text-1); font: inherit; }
.send { min-width: 76px; }
.request-error { padding: 7px 9px; border-radius: 7px; background: var(--co-danger-weak); color: var(--co-danger-strong); font-size: 13px; }

.shortcuts { display: grid; gap: 4px; padding: 14px; }
.shortcuts h3 { margin: 0 0 5px; font-size: 14px; }
.shortcuts a { display: grid; grid-template-columns: 18px minmax(0, 1fr) 15px; align-items: center; gap: 7px; border-radius: 7px; padding: 8px 5px; color: var(--co-text-1); font-size: 13px; text-decoration: none; }
.shortcuts a:hover { color: var(--co-primary-strong); background: var(--co-primary-weak); }
.shortcuts a svg { color: var(--co-primary-strong); }
.shortcuts p { padding-top: 9px; margin-top: 4px; border-top: 1px solid var(--co-border-light); font-size: 12px; color: var(--co-text-2); line-height: 1.6; }
.workspace :is(button, a, textarea, select, .feed):focus-visible { outline: 2px solid var(--co-primary); outline-offset: 2px; }

@media (max-width: 1050px) {
  .workspace-grid { grid-template-columns: minmax(0, 1fr); }
  .shortcuts { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .shortcuts :is(h3, p) { grid-column: 1 / -1; }
}
@media (max-width: 600px) {
  .workspace-heading { padding: 14px; flex-wrap: wrap; }
  .heading-copy p { font-size: 14px; }
  .feed { padding: 14px; }
  .examples { grid-template-columns: minmax(0, 1fr); }
  .examples button { gap: 4px; }
  .workspace { gap: 12px; }
  .workspace-grid { gap: 12px; }
  .shortcuts { grid-template-columns: minmax(0, 1fr); }
}
</style>
