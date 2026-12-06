<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">{{ buyer ? "申请与进度" : "售后业务" }}</span>
      <h1>{{ buyer ? "我的售后" : "售后中心" }}</h1>
      <p>申请确认、商家审核和退款结果分别记录，处理进度清晰可查。</p>
    </div>
    <button class="secondary-button" @click="load">刷新列表</button>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <div class="panel table-panel">
    <div class="section-heading">
      <h3>售后申请</h3>
      <span class="muted">共 {{ items.length }} 条</span>
    </div>
    <el-table :data="items" @row-click="show"
      ><el-table-column label="申请编号" min-width="140"
        ><template #default="{ row }"
          ><span class="mono">{{ shortId(row.id) }}</span></template
        ></el-table-column
      ><el-table-column
        prop="orderId"
        label="关联订单"
        width="130" /><el-table-column label="类型" width="130"
        ><template #default="{ row }">{{
          label(row.operation)
        }}</template></el-table-column
      ><el-table-column label="申请金额" width="130"
        ><template #default="{ row }"
          ><strong>{{ money(row.amountMinor) }}</strong></template
        ></el-table-column
      ><el-table-column label="处理状态" min-width="180"
        ><template #default="{ row }"
          ><StatusTag :status="row.status" /></template></el-table-column
      ><el-table-column label="提交时间" width="150"
        ><template #default="{ row }">{{
          date(row.createdAt)
        }}</template></el-table-column
      ><el-table-column width="100"
        ><template #default="{ row }"
          ><button class="text-action" @click.stop="show(row)">
            查看详情
          </button></template
        ></el-table-column
      ><template #empty
        ><el-empty
          description="暂无售后申请，可在在线客服中选择订单申请" /></template
    ></el-table>
  </div>
  <el-drawer
    :model-value="!!detail"
    title="售后申请详情"
    size="500px"
    @close="detail = null"
    ><template v-if="detail"
      ><div class="detail-summary">
        <StatusTag :status="detail.status" />
        <h2>{{ detail.orderId }}</h2>
        <p>{{ label(detail.operation) }} · {{ money(detail.amountMinor) }}</p>
      </div>
      <dl class="detail-list">
        <div>
          <dt>申请原因</dt>
          <dd>{{ detail.reason }}</dd>
        </div>
        <div>
          <dt>审核说明</dt>
          <dd>{{ detail.reviewNote || "尚未审核" }}</dd>
        </div>
      </dl>
      <div class="quiet-note">
        确认申请后仍需商家审核。退货类申请收到并核验退件后，才会继续处理退款。
      </div>
      <section
        v-if="
          detail.status === 'UNDER_REVIEW' && platform.actor?.role === 'ADMIN'
        "
        class="drawer-section"
      >
        <h3>审核申请</h3>
        <el-input
          v-model="note"
          type="textarea"
          :rows="3"
          maxlength="1000"
          placeholder="填写资格核验依据与处理说明"
        />
        <div class="button-row">
          <el-button :disabled="!note.trim() || busy" @click="review(false)"
            >拒绝申请</el-button
          ><el-button
            type="primary"
            :disabled="!note.trim() || busy"
            @click="review(true)"
            >审核通过</el-button
          >
        </div>
      </section>
      <section
        v-if="
          detail.status === 'WAITING_RETURN' && platform.actor?.role === 'ADMIN'
        "
        class="drawer-section"
      >
        <h3>退件核验</h3>
        <p class="muted">仅在退件已收到且符合条件后确认。</p>
        <el-button type="primary" :disabled="busy" @click="receive"
          >确认已收件并核验</el-button
        >
      </section>
      <section class="drawer-section">
        <h3>换货／补发物流</h3>
        <div
          v-for="delivery in detail.deliveries"
          :key="delivery.id"
          class="command-card"
        >
          <StatusTag :status="delivery.status" />
          <p>{{ delivery.carrier }} {{ delivery.trackingNo }}</p>
          <div
            v-if="
              delivery.status === 'READY' && platform.actor?.role === 'ADMIN'
            "
          >
            <el-input
              v-model="carrier"
              placeholder="承运商"
              aria-label="承运商"
              maxlength="100"
            />
            <el-input
              v-model="tracking"
              placeholder="物流单号"
              aria-label="物流单号"
              maxlength="120"
            />
            <el-button
              type="primary"
              :disabled="busy || !carrier.trim() || !tracking.trim()"
              @click="ship"
              >确认出库发货</el-button
            >
          </div>
          <el-button
            v-if="delivery.status === 'SHIPPED' && buyer"
            type="primary"
            :disabled="busy"
            @click="received"
            >确认收到换补商品</el-button
          >
        </div>
        <p
          v-if="['EXCHANGE', 'REPLACEMENT'].includes(detail.operation)"
          class="muted"
        >
          该申请不产生退款，收到商品后由买家确认签收。
        </p>
      </section>
      <section class="drawer-section">
        <h3>业务执行记录</h3>
        <div
          v-for="command in detail.commands"
          :key="command.id"
          class="command-card"
        >
          <StatusTag :status="command.status" />
          <p class="mono">{{ command.externalId }}</p>
          <p v-if="command.deliveryStatus === 'DEAD'" class="inline-error">
            自动查询已达上限，配额继续保留。请按原业务号核验，禁止重新发起资金动作。
          </p>
          <small>投递／查询 {{ command.attempts || 0 }} 次</small>
          <small>{{ date(command.updatedAt) }}</small><el-button
            v-if="
              command.status === 'UNKNOWN' && platform.actor?.role === 'ADMIN'
            "
            @click="reconcile(command)"
            >查询并对账</el-button
          >
        </div>
        <p v-if="!detail.commands?.length" class="muted">
          当前尚未发起资金执行命令。
        </p>
      </section></template
    ></el-drawer
  >
</template>
<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, post } from "../api";
import { usePlatform } from "../store";
import type { Case, Command } from "../types";
import { label, money, date, shortId } from "../types";
import StatusTag from "../components/StatusTag.vue";
const platform = usePlatform(),
  buyer = computed(() => platform.actor?.role === "CUSTOMER"),
  items = ref<Case[]>([]),
  detail = ref<Case | null>(null),
  error = ref(""),
  note = ref(""),
  busy = ref(false);
const carrier = ref(""),
  tracking = ref("");
async function ship() {
  if (!detail.value) return;
  try {
    await ElMessageBox.confirm("确认已核对库存与运单并发出商品？", "换补发货");
    busy.value = true;
    await post(`/aftersales/${detail.value.id}/ship`, {
      carrier: carrier.value.trim(),
      trackingNo: tracking.value.trim(),
    });
    await load();
    ElMessage.success("发货信息已保存");
  } catch (ex) {
    if (ex instanceof Error) ElMessage.error(ex.message);
  } finally {
    busy.value = false;
  }
}
async function received() {
  if (!detail.value) return;
  try {
    await ElMessageBox.confirm("确认已收到并核验换补商品？", "签收确认");
    busy.value = true;
    await post(`/aftersales/${detail.value.id}/received`);
    await load();
    ElMessage.success("签收已确认");
  } catch (ex) {
    if (ex instanceof Error) ElMessage.error(ex.message);
  } finally {
    busy.value = false;
  }
}
let timer: ReturnType<typeof setInterval> | undefined;
async function load() {
  try {
    items.value = await api<Case[]>("/aftersales");
    if (detail.value) {
      const id = detail.value.id;
      const result = await api<Case>(`/aftersales/${id}`);
      if (detail.value?.id === id) detail.value = result;
    }
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function show(row: Case) {
  note.value = "";
  try {
    detail.value = await api<Case>(`/aftersales/${row.id}`);
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function review(approved: boolean) {
  if (!detail.value) return;
  busy.value = true;
  try {
    detail.value = await post<Case>(`/aftersales/${detail.value.id}/reviews`, {
      approved,
      note: note.value,
    });
    await load();
    ElMessage.success("审核结果已保存");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    busy.value = false;
  }
}
async function receive() {
  if (!detail.value) return;
  try {
    await ElMessageBox.confirm("确认退件已收到并符合退款条件？", "退件核验");
    busy.value = true;
    detail.value = await post<Case>(
      `/aftersales/${detail.value.id}/receive-return`,
    );
    await load();
  } catch (ex) {
    if (ex instanceof Error) ElMessage.error(ex.message);
  } finally {
    busy.value = false;
  }
}
async function reconcile(command: Command) {
  try {
    await post(`/aftersales/commands/${command.id}/reconcile`, {
      status: "SUCCEEDED",
    });
    await load();
    ElMessage.success("对账结果已同步");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  }
}
onMounted(() => {
  void load();
  timer = setInterval(load, 3000);
});
onUnmounted(() => clearInterval(timer));
</script>
