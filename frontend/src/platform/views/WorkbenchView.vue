<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">人工协同</span>
      <h1>客服工作台</h1>
      <p>带着上下文接待，让每个问题持续得到处理。</p>
    </div>
    <span class="online-status"><i></i>已上线 · 每 30 秒更新状态</span>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <div class="workbench-grid">
    <aside class="panel">
      <div class="section-heading">
        <h3>等待接待</h3>
        <span class="subtle-count">{{ queue.length }}</span>
      </div>
      <article v-for="item in queue" :key="item.id" class="queue-item">
        <strong>{{ item.reason }}</strong><small
          >{{ item.customerId }} · {{ date(item.createdAt) }}</small
        ><button class="primary-button" @click="claim(item)">接待此会话</button>
      </article>
      <p v-if="!queue.length" class="empty-hint">当前没有等待会话</p>
      <div class="section-heading border-top"><h3>我的接待</h3></div>
      <button
        v-for="c in mine"
        :key="c.id"
        class="session-option"
        :class="{ selected: selected === c.id }"
        @click="pick(c.id)"
      >
        <span>{{ c.title }}</span><small
          >{{ c.customerId }} · {{ date(c.updatedAt) }}</small
        >
      </button>
    </aside>
    <section class="panel conversation-pane">
      <div class="conversation-header">
        <div>
          <h3>{{ detail?.title ?? "请选择接待会话" }}</h3>
          <StatusTag v-if="detail" :status="detail.mode" />
        </div>
        <div v-if="detail" class="button-row">
          <button class="quiet-button" @click="changeMode('AI_ACTIVE')">
            交还 AI</button
          ><button class="quiet-button" @click="changeMode('CLOSED')">
            结束接待
          </button>
        </div>
      </div>
      <MessageList :messages="detail?.messages ?? []" />
      <form v-if="detail" class="composer-form" @submit.prevent="reply">
        <textarea
          v-model="content"
          rows="3"
          placeholder="以人工客服身份回复买家…"
          maxlength="4000"
          @keydown.enter.exact.prevent="reply"
        ></textarea>
        <div class="composer-footer">
          <small>内部备注请在关联工单中记录</small
          ><button
            class="primary-button"
            :disabled="!content.trim() || sending"
          >
            发送回复
          </button>
        </div>
      </form>
    </section>
    <aside class="panel context-sidebar">
      <div class="section-heading"><h3>服务上下文</h3></div>
      <div v-if="detail" class="context-content">
        <span class="context-label">当前买家</span>
        <h3>{{ detail.customerId }}</h3>
        <span class="context-label">接待方式</span
        ><StatusTag :status="detail.mode" /><span class="context-label"
          >交接信息</span
        >
        <p>
          {{
            handoffSummary ||
            "当前会话已保留完整消息与申请记录，请核对事实后处理。"
          }}
        </p>
        <span class="context-label">待确认申请</span>
        <article v-for="d in detail.drafts" :key="d.id" class="mini-card">
          <strong>{{ d.orderId }}</strong>
          <p>{{ label(d.operation) }} · {{ money(d.amountMinor) }}</p>
          <small>需由买家本人确认</small>
        </article>
        <p v-if="!detail.drafts.length" class="muted">暂无待确认申请</p>
        <span class="context-label">转派坐席</span
        ><el-select v-model="nextStaff" placeholder="选择在线坐席"
          ><el-option
            v-for="s in staff.filter((s) => s.id !== platform.actor?.id)"
            :key="s.id"
            :label="s.displayName"
            :value="s.id" /></el-select
        ><button
          class="secondary-button full-width"
          :disabled="!nextStaff"
          @click="changeMode('TRANSFER')"
        >
          确认转派</button
        ><RouterLink class="text-action" to="/tickets"
          >查看服务工单 →</RouterLink
        >
      </div>
      <p v-else class="empty-hint">接待后查看客户信息与交接摘要</p>
    </aside>
  </div>
</template>
<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from "vue";
import { api, post } from "../api";
import { usePlatform } from "../store";
import type {
  Handoff,
  Conversation,
  ConversationDetail,
  Staff,
} from "../types";
import { date, label, money } from "../types";
import MessageList from "../components/MessageList.vue";
import StatusTag from "../components/StatusTag.vue";
const platform = usePlatform(),
  queue = ref<Handoff[]>([]),
  conversations = ref<Conversation[]>([]),
  detail = ref<ConversationDetail | null>(null),
  selected = ref(""),
  content = ref(""),
  error = ref(""),
  staff = ref<Staff[]>([]),
  nextStaff = ref(""),
  sending = ref(false),
  handoffSummary = ref("");
const mine = computed(() =>
  conversations.value.filter(
    (c) => c.assignedTo === platform.actor?.id && c.mode === "HUMAN_ACTIVE",
  ),
);
let timer: ReturnType<typeof setInterval> | undefined,
  heartbeat: ReturnType<typeof setInterval> | undefined;
async function refresh() {
  const [q, c] = await Promise.all([
    api<Handoff[]>("/workbench/queue"),
    api<Conversation[]>("/conversations"),
  ]);
  queue.value = q;
  conversations.value = c;
  const id = selected.value;
  if (id) {
    const d = await api<ConversationDetail>(`/conversations/${id}`);
    if (id === selected.value) detail.value = d;
  }
}
async function pick(id: string) {
  selected.value = id;
  error.value = "";
  const result = await api<ConversationDetail>(`/conversations/${id}`);
  if (selected.value === id) detail.value = result;
}
async function claim(item: Handoff) {
  try {
    await post(`/workbench/handoffs/${item.id}/claim`);
    handoffSummary.value = item.summary;
    await pick(item.conversationId);
    await refresh();
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function reply() {
  if (!content.value.trim() || !detail.value) return;
  sending.value = true;
  try {
    await post(`/workbench/conversations/${detail.value.id}/messages`, {
      content: content.value,
    });
    content.value = "";
    await refresh();
  } catch (ex) {
    error.value = (ex as Error).message;
  } finally {
    sending.value = false;
  }
}
async function changeMode(target: string) {
  try {
    await post(`/workbench/conversations/${selected.value}/mode`, {
      target,
      nextStaffId: nextStaff.value,
    });
    selected.value = "";
    detail.value = null;
    await refresh();
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
onMounted(async () => {
  try {
    await post("/workbench/heartbeat");
    staff.value = await api<Staff[]>("/workbench/staff");
    await refresh();
  } catch (ex) {
    error.value = (ex as Error).message;
  }
  timer = setInterval(
    () =>
      void refresh().catch((ex) => {
        error.value = (ex as Error).message;
      }),
    2500,
  );
  heartbeat = setInterval(
    () =>
      void post("/workbench/heartbeat").catch((ex) => {
        error.value = (ex as Error).message;
      }),
    30000,
  );
});
onUnmounted(() => {
  clearInterval(timer);
  clearInterval(heartbeat);
});
</script>
