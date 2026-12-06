<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">持续处理</span>
      <h1>
        {{ platform.actor?.role === "CUSTOMER" ? "我的服务工单" : "工单中心" }}
      </h1>
      <p>跨会话、跨班次的问题，保留责任人与处理记录。</p>
    </div>
    <button class="secondary-button" @click="load">刷新</button>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <div class="panel table-panel">
    <el-table :data="items" @row-click="show"
      ><el-table-column label="工单编号" width="140"
        ><template #default="{ row }"
          ><span class="mono">{{ shortId(row.id) }}</span></template
        ></el-table-column
      ><el-table-column
        prop="summary"
        label="问题描述"
        min-width="240" /><el-table-column label="状态" width="160"
        ><template #default="{ row }"
          ><StatusTag :status="row.status" /></template></el-table-column
      ><el-table-column label="处理人" width="120"
        ><template #default="{ row }">{{
          row.assignedTo || "待分配"
        }}</template></el-table-column
      ><el-table-column label="响应期限" width="150"
        ><template #default="{ row }"
          ><span
            :class="{
              'overdue-text':
                Date.now() > row.dueAt &&
                !['CLOSED', 'RESOLVED'].includes(row.status),
            }"
            >{{ date(row.dueAt) }}</span
          ></template
        ></el-table-column
      ><template #empty><el-empty description="暂无服务工单" /></template
    ></el-table>
  </div>
  <el-drawer
    :model-value="!!detail"
    title="服务工单"
    size="520px"
    @close="detail = null"
    ><template v-if="detail"
      ><StatusTag :status="detail.status" />
      <h2 class="drawer-title">{{ detail.summary }}</h2>
      <el-timeline class="ticket-timeline"
        ><el-timeline-item
          v-for="event in detail.events"
          :key="event.id"
          :timestamp="date(event.createdAt)"
          ><strong>{{
            event.internalOnly ? "内部备注" : label(event.eventType)
          }}</strong>
          <p>{{ event.content }}</p></el-timeline-item
        ></el-timeline
      >
      <div v-if="targets.length" class="drawer-section">
        <h3>记录处理</h3>
        <el-select v-model="target" placeholder="选择操作"
          ><el-option
            v-for="t in targets"
            :key="t"
            :value="t"
            :label="t === 'NOTE' ? '添加内部备注' : label(t)" /></el-select
        ><el-input
          v-model="content"
          type="textarea"
          :rows="3"
          maxlength="1000"
          placeholder="填写处理说明"
        /><el-button
          type="primary"
          :disabled="!target || !content.trim() || saving"
          @click="save"
          >保存处理记录</el-button
        >
      </div></template
    ></el-drawer
  >
</template>
<script setup lang="ts">
import { ref, computed, onMounted } from "vue";
import { ElMessage } from "element-plus";
import { api, post } from "../api";
import { usePlatform } from "../store";
import type { Ticket } from "../types";
import { date, label, shortId } from "../types";
import StatusTag from "../components/StatusTag.vue";
const platform = usePlatform(),
  items = ref<Ticket[]>([]),
  detail = ref<Ticket | null>(null),
  target = ref(""),
  content = ref(""),
  saving = ref(false),
  error = ref("");
const edges: Record<string, string[]> = {
  NEW: ["ASSIGNED"],
  ASSIGNED: ["PROCESSING", "RESOLVED"],
  PROCESSING: ["WAITING_CUSTOMER", "WAITING_EXTERNAL", "RESOLVED"],
  WAITING_CUSTOMER: ["PROCESSING", "RESOLVED"],
  WAITING_EXTERNAL: ["PROCESSING", "RESOLVED"],
  RESOLVED: ["PROCESSING", "CLOSED"],
  CLOSED: [],
};
const targets = computed(() => {
  if (!detail.value) return [];
  if (platform.actor?.role === "CUSTOMER")
    return detail.value.status === "RESOLVED" ? ["PROCESSING"] : [];
  if (
    platform.actor?.role !== "ADMIN" &&
    detail.value.assignedTo !== platform.actor?.id
  )
    return [];
  return [...(edges[detail.value.status] ?? []), "NOTE"];
});
async function load() {
  try {
    items.value = await api<Ticket[]>("/tickets");
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function show(row: Ticket) {
  try {
    detail.value = await api<Ticket>(`/tickets/${row.id}`);
    target.value = "";
    content.value = "";
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function save() {
  if (!detail.value) return;
  saving.value = true;
  try {
    await post(`/tickets/${detail.value.id}/transitions`, {
      target: target.value,
      content: content.value,
      internal: target.value === "NOTE",
    });
    await show(detail.value);
    await load();
    ElMessage.success("处理记录已保存");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    saving.value = false;
  }
}
onMounted(load);
</script>
