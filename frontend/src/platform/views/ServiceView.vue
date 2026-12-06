<template>
  <div class="service-grid">
    <aside class="panel session-list">
      <div class="section-heading">
        <h3>我的会话</h3>
        <button class="icon-action" aria-label="新建会话" @click="create">
          ＋
        </button>
      </div>
      <button
        v-for="c in conversations"
        :key="c.id"
        class="session-option"
        :class="{ selected: selected === c.id }"
        @click="pick(c.id)"
      >
        <span>{{ c.title }}</span><small
          >{{ date(c.updatedAt) }} · {{ label(c.mode) }}</small
        >
      </button>
      <p v-if="!conversations.length" class="empty-hint">
        点击 ＋ 开始一次咨询
      </p>
      <div class="session-note">
        每条会话独立保存<br />历史消息与处理进度可随时查看
      </div>
    </aside>
    <section class="panel conversation-pane">
      <div class="conversation-header">
        <div>
          <h3>{{ detail?.title ?? "在线客服" }}</h3>
          <StatusTag v-if="detail" :status="detail.mode" />
        </div>
        <button
          v-if="detail?.mode === 'AI_ACTIVE'"
          class="secondary-button"
          @click="handoff"
        >
          联系人工
        </button>
      </div>
      <div v-if="error" class="inline-error padded" role="alert">
        {{ error }}
      </div>
      <MessageList
        :messages="detail?.messages ?? []"
        :progress="progress"
        :draft-text="draftText"
        can-feedback
        @feedback="feedback"
      />
      <div v-if="detail?.attachments.length" class="conversation-attachments">
        <a
          v-for="file in detail.attachments"
          :key="file.id"
          :href="`/api/v1/conversations/${detail.id}/attachments/${file.id}`"
          >附件 · {{ file.originalName }}</a
        >
      </div>
      <div v-if="detail?.drafts.length" class="draft-area">
        <article
          v-for="draft in detail.drafts"
          :key="draft.id"
          class="confirmation-card"
        >
          <div class="section-heading">
            <strong>请核对售后申请</strong><StatusTag :status="draft.status" />
          </div>
          <dl>
            <div>
              <dt>订单</dt>
              <dd>{{ draft.orderId }}</dd>
            </div>
            <div>
              <dt>申请类型</dt>
              <dd>{{ label(draft.operation) }}</dd>
            </div>
            <div>
              <dt>申请金额</dt>
              <dd>{{ money(draft.amountMinor) }}</dd>
            </div>
            <div>
              <dt>原因</dt>
              <dd>{{ draft.reason }}</dd>
            </div>
          </dl>
          <p>
            确认仅提交申请，之后仍需商家审核。有效期至
            {{ date(draft.expiresAt) }}。
          </p>
          <button
            class="primary-button"
            :disabled="confirming || Date.now() > draft.expiresAt"
            @click="confirm(draft)"
          >
            确认并提交申请
          </button>
        </article>
      </div>
      <div v-if="!detail" class="conversation-starter">
        <button class="primary-button" @click="create">开始咨询</button>
      </div>
      <form v-else class="composer-form" @submit.prevent="send">
        <textarea
          v-model="input"
          placeholder="描述你的问题，查询具体订单时请附上订单号…"
          maxlength="4000"
          rows="2"
          :disabled="detail.mode === 'CLOSED'"
          @keydown.enter.exact.prevent="send"
        ></textarea>
        <div class="composer-footer">
          <input
            ref="attachmentInput"
            type="file"
            accept=".png,.jpg,.jpeg,.pdf"
            hidden
            @change="attach"
          /><button
            type="button"
            class="quiet-button"
            @click="attachmentInput?.click()"
          >
            ＋ 附件</button
          ><small>{{
            detail.mode === "WAITING_HUMAN"
              ? "消息会保存到人工接待队列"
              : detail.mode === "HUMAN_ACTIVE"
                ? "当前由人工客服接待"
                : "涉及售后操作时，由你本人确认提交"
          }}</small
          ><button
            v-if="busy"
            type="button"
            class="secondary-button"
            @click="cancel"
          >
            停止生成</button
          ><button
            class="primary-button"
            :disabled="!input.trim() || busy || detail.mode === 'CLOSED'"
          >
            发送 ↑
          </button>
        </div>
      </form>
    </section>
    <aside class="panel order-sidebar">
      <div class="section-heading">
        <h3>我的订单</h3>
        <span class="subtle-count">{{ orders.length }}</span>
      </div>
      <article v-for="order in orders" :key="order.id" class="order-card">
        <div class="order-icon">
          {{ order.productName.includes("椅") ? "椅" : "音" }}
        </div>
        <strong>{{ order.productName }}</strong><small>{{ order.id }}</small
        ><StatusTag :status="order.status" />
        <p class="order-price">{{ money(order.paidMinor) }}</p>
        <div class="order-card-actions">
          <button
            class="text-action"
            @click="input = `查询订单 ${order.id} 的物流`"
          >
            查物流</button
          ><button class="text-action" @click="openDraft(order)">
            申请售后
          </button>
        </div>
      </article>
      <div class="quiet-note">
        订单金额与状态来自当前业务系统。{{
          platform.health?.sandbox ? "当前订单为沙箱数据。" : ""
        }}
      </div>
    </aside>
    <el-dialog
      :model-value="!!draftOrder"
      title="准备售后申请"
      width="460px"
      @close="draftOrder = null"
      ><p class="muted">
        订单 {{ draftOrder?.id }} · {{ draftOrder?.productName }}
      </p>
      <p class="form-explanation">
        金额按订单实付自动核算。换货需先退回原件，补发不产生退款；每个订单同时处理一笔售后。
      </p>
      <label class="field-label">申请类型</label>
      <el-select v-model="operation" aria-label="申请类型">
        <el-option label="整单取消／退货退款" value="AUTO" />
        <el-option
          v-if="draftOrder?.status === 'DELIVERED'"
          label="按订单项部分退款"
          value="PARTIAL_REFUND"
        />
        <el-option
          v-if="draftOrder?.status === 'DELIVERED'"
          label="退回换货"
          value="EXCHANGE"
        />
        <el-option
          v-if="draftOrder?.status === 'DELIVERED'"
          label="补发商品"
          value="REPLACEMENT"
        />
      </el-select>
      <div v-if="operation !== 'AUTO'" class="drawer-section">
        <div
          v-for="item in draftOrder?.items"
          :key="item.id"
          class="detail-summary"
        >
          <p>
            {{ item.productId }} · 实付 {{ money(item.paidMinor) }} · 剩余可申请
            {{ available(item) }} 件
          </p>
          <el-input-number
            v-model="quantities[item.id]"
            :min="0"
            :max="available(item)"
            :precision="0"
            :aria-label="`${item.productId}申请数量`"
          />
        </div>
      </div>
      <el-input
        v-model="reason"
        type="textarea"
        :rows="3"
        maxlength="500"
        placeholder="请说明售后原因"
      /><template #footer
        ><el-button @click="draftOrder = null">取消</el-button
        ><el-button
          type="primary"
          :disabled="
            !reason.trim() ||
            preparing ||
            (operation !== 'AUTO' &&
              !Object.values(quantities).some((q) => q > 0))
          "
          @click="prepare"
          >核验并生成确认卡</el-button
        ></template
      ></el-dialog
    >
  </div>
</template>
<script setup lang="ts">
import { ref, onMounted, onUnmounted } from "vue";
import { useRoute } from "vue-router";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, post, consumeRun, upload } from "../api";
import { usePlatform } from "../store";
import type {
  Conversation,
  ConversationDetail,
  Order,
  OrderItem,
  Draft,
  Accepted,
} from "../types";
import { label, date, money } from "../types";
import MessageList from "../components/MessageList.vue";
import StatusTag from "../components/StatusTag.vue";
const route = useRoute();
const platform = usePlatform(),
  conversations = ref<Conversation[]>([]),
  detail = ref<ConversationDetail | null>(null),
  orders = ref<Order[]>([]),
  selected = ref(""),
  input = ref(""),
  error = ref(""),
  busy = ref(false),
  progress = ref(""),
  draftText = ref(""),
  draftOrder = ref<Order | null>(null),
  reason = ref(""),
  preparing = ref(false),
  confirming = ref(false);
const attachmentInput = ref<HTMLInputElement>();
const operation = ref("AUTO"),
  quantities = ref<Record<string, number>>({});
const available = (item: OrderItem) =>
  Math.max(
    0,
    item.quantity - (item.servicedQuantity || 0) - (item.reservedQuantity || 0),
  );
async function openDraft(order: Order) {
  try {
    if (!detail.value) await create();
    const result = await api<Order>(`/orders/${encodeURIComponent(order.id)}`);
    reason.value = "";
    operation.value = "AUTO";
    quantities.value = Object.fromEntries(
      (result.items || []).map((i) => [i.id, 0]),
    );
    draftOrder.value = result;
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  }
}
async function attach(event: Event) {
  const target = event.target as HTMLInputElement,
    file = target.files?.[0];
  if (!file || !detail.value) return;
  const data = new FormData();
  data.append("file", file);
  try {
    await upload(`/conversations/${detail.value.id}/attachments`, data);
    await reload();
    ElMessage.success("附件已保存，仅当前会话授权人员可访问");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    target.value = "";
  }
}
let controller: AbortController | null = null,
  activeRun = "",
  generation = 0,
  timer: ReturnType<typeof setInterval> | undefined;
let pending: { content: string; key: string; conversation: string } | null =
  null;
const confirmations = new Map<string, string>();
async function reload() {
  const id = selected.value,
    version = generation;
  const rows = await api<Conversation[]>("/conversations");
  if (version !== generation) return;
  conversations.value = rows;
  if (id) {
    const result = await api<ConversationDetail>(`/conversations/${id}`);
    if (version === generation && selected.value === id) detail.value = result;
  }
}
async function pick(id: string) {
  controller?.abort();
  const version = ++generation;
  busy.value = false;
  progress.value = "";
  draftText.value = "";
  error.value = "";
  selected.value = id;
  detail.value = null;
  await reload();
  if (version !== generation) return;
  const current = detail.value as ConversationDetail | null;
  const run = current?.runs.find((r) =>
    ["QUEUED", "RUNNING"].includes(r.status),
  );
  if (run) void follow(run.id);
}
async function create() {
  try {
    const row = await post<Conversation>("/conversations", {
      title: `服务咨询 ${new Date().toLocaleDateString("zh-CN")}`,
    });
    await pick(row.id);
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function follow(runId: string) {
  const version = generation;
  controller?.abort();
  controller = new AbortController();
  activeRun = runId;
  busy.value = true;
  progress.value = "正在处理你的问题";
  draftText.value = "";
  try {
    await consumeRun(
      runId,
      detail.value?.modeVersion ?? 1,
      controller.signal,
      (event) => {
        if (version !== generation) return;
        if (event.type === "answer.delta")
          draftText.value += event.payload.content ?? "";
        if (event.type === "answer.snapshot")
          draftText.value = event.payload.content ?? "";
        if (event.type === "run.progress")
          progress.value = event.payload.status ?? "";
        if (event.type === "run.failed")
          error.value = event.payload.detail ?? "处理失败";
        if (event.type === "run.cancelled")
          progress.value = event.payload.detail ?? "";
      },
    );
    if (version === generation) await reload();
  } catch (ex) {
    if ((ex as Error).name !== "AbortError" && version === generation)
      error.value = (ex as Error).message;
  } finally {
    if (version === generation) {
      busy.value = false;
      progress.value = "";
      draftText.value = "";
      activeRun = "";
    }
  }
}
async function send() {
  if (!input.value.trim() || busy.value || !detail.value) return;
  const content = input.value.trim(),
    id = selected.value;
  const version = generation;
  if (!pending || pending.content !== content || pending.conversation !== id)
    pending = { content, key: crypto.randomUUID(), conversation: id };
  error.value = "";
  busy.value = true;
  try {
    const accepted = await post<Accepted>(`/conversations/${id}/messages`, {
      content,
      clientMessageKey: pending.key,
    });
    if (version !== generation) return;
    input.value = "";
    pending = null;
    await reload();
    if (accepted.runId) await follow(accepted.runId);
  } catch (ex) {
    if (version === generation) error.value = (ex as Error).message;
  } finally {
    if (version === generation) busy.value = false;
  }
}
async function feedback(runId: string, helpful: boolean) {
  try {
    await post(`/runs/${runId}/feedback`, {
      helpful,
      note: helpful ? "回答有帮助" : "问题未解决，请复核",
    });
    ElMessage.success("评价已记录，感谢反馈");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  }
}
async function cancel() {
  if (!activeRun) return;
  try {
    await post(`/runs/${activeRun}/cancel`);
    controller?.abort();
    busy.value = false;
    progress.value = "";
    draftText.value = "";
    await reload();
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function handoff() {
  try {
    const { value } = await ElMessageBox.prompt(
      "请简要说明需要人工处理的问题",
      "联系人工客服",
      {
        inputValue: "需要人工协助核验",
        inputValidator: (value) => !!value.trim() || "请填写诉求",
      },
    );
    await post(`/conversations/${selected.value}/handoffs`, { reason: value });
    controller?.abort();
    busy.value = false;
    await reload();
    ElMessage.success("已进入人工接待队列");
  } catch (ex) {
    if (ex instanceof Error) error.value = ex.message;
  }
}
async function prepare() {
  if (!draftOrder.value || !detail.value) return;
  preparing.value = true;
  try {
    await post<Draft>("/aftersale-drafts", {
      conversationId: detail.value.id,
      orderId: draftOrder.value.id,
      reason: reason.value.trim(),
      requestKey: crypto.randomUUID(),
      ...(operation.value === "AUTO"
        ? {}
        : {
            operation: operation.value,
            items: Object.entries(quantities.value)
              .filter(([, quantity]) => quantity > 0)
              .map(([itemId, quantity]) => ({ itemId, quantity })),
          }),
    });
    draftOrder.value = null;
    await reload();
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    preparing.value = false;
  }
}
async function confirm(draft: Draft) {
  confirming.value = true;
  if (!confirmations.has(draft.id))
    confirmations.set(draft.id, crypto.randomUUID());
  try {
    await post(`/aftersale-drafts/${draft.id}/confirm`, {
      version: draft.draftVersion,
      idempotencyKey: confirmations.get(draft.id),
    });
    await reload();
    orders.value = await api<Order[]>("/orders");
    ElMessage.success("申请已提交，请在我的售后查看审核进度");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    confirming.value = false;
  }
}
onMounted(async () => {
  try {
    orders.value = await api<Order[]>("/orders");
    await reload();
    if (conversations.value[0]) await pick(conversations.value[0].id);
    const orderId = route.query.order;
    if (
      typeof orderId === "string" &&
      orders.value.some((o) => o.id === orderId)
    )
      input.value = `请查询订单 ${orderId} 的状态`;
  } catch (ex) {
    error.value = (ex as Error).message;
  }
  timer = setInterval(() => {
    if (!busy.value)
      void reload().catch((ex) => {
        error.value = (ex as Error).message;
      });
  }, 3000);
});
onUnmounted(() => {
  generation++;
  controller?.abort();
  clearInterval(timer);
});
</script>
