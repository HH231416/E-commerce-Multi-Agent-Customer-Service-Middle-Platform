<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">Agent 运营</span>
      <h1>运行追溯</h1>
      <p>按运行、工具和模型请求定位问题，保留版本与失败边界。</p>
    </div>
    <button class="secondary-button" @click="load">刷新记录</button>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <div class="panel table-panel">
    <el-table :data="items" @row-click="show"
      ><el-table-column label="运行标识" width="140"
        ><template #default="{ row }"
          ><span class="mono">{{ shortId(row.id) }}</span></template
        ></el-table-column
      ><el-table-column
        prop="intent"
        label="处理领域"
        min-width="150" /><el-table-column label="状态" width="140"
        ><template #default="{ row }"
          ><StatusTag :status="row.status" /></template></el-table-column
      ><el-table-column
        prop="modelCalls"
        label="模型尝试"
        width="100" /><el-table-column
        prop="errorCode"
        label="失败分类"
        min-width="140" /><el-table-column label="开始时间" width="150"
        ><template #default="{ row }">{{
          date(row.createdAt)
        }}</template></el-table-column
      ><template #empty><el-empty description="尚未产生运行记录" /></template
    ></el-table>
  </div>
  <el-drawer
    :model-value="!!detail"
    title="运行详情"
    size="620px"
    @close="detail = null"
    ><template v-if="detail"
      ><div class="detail-summary">
        <StatusTag :status="String(detail.status)" />
        <h3 class="mono">{{ detail.id }}</h3>
      </div>
      <div class="quiet-note">
        以下展示实际运行事件、工具状态与用量，不展示模型隐藏推理。
      </div>
      <section class="drawer-section">
        <h3>执行事件</h3>
        <el-timeline
          ><el-timeline-item
            v-for="event in detail.events"
            :key="event.sequenceNo"
            :timestamp="date(event.createdAt)"
            ><strong>{{ event.eventType }}</strong>
            <p class="event-content">
              {{ describe(event.payload) }}
            </p></el-timeline-item
          ></el-timeline
        >
      </section>
      <section class="drawer-section">
        <h3>模型请求</h3>
        <article
          v-for="(call, index) in detail.models"
          :key="index"
          class="mini-card"
        >
          <strong>{{ call.purpose }} · {{ call.modelName }}</strong>
          <p>{{ call.status }} · {{ call.durationMs }}ms</p>
          <small
            >输入 {{ call.inputTokens ?? "未知" }} / 输出
            {{ call.outputTokens ?? "未知" }} Token</small
          >
        </article>
        <p v-if="!detail.models.length" class="muted">本轮没有对话模型请求。</p>
      </section>
      <section class="drawer-section">
        <h3>工具调用</h3>
        <div
          v-for="(tool, index) in detail.tools"
          :key="index"
          class="tool-audit"
        >
          <span>{{ tool.toolName }}</span><StatusTag :status="tool.status" />
        </div>
        <p v-if="!detail.tools.length" class="muted">
          本轮未产生 Agent 工具调用记录。
        </p>
      </section></template
    ></el-drawer
  >
</template>
<script setup lang="ts">
import { ref, onMounted } from "vue";
import { api } from "../api";
import type { Run } from "../types";
import { shortId, date } from "../types";
import StatusTag from "../components/StatusTag.vue";
interface Detail {
  id: string;
  status: string;
  events: {
    sequenceNo: number;
    eventType: string;
    payload: string;
    createdAt: number;
  }[];
  models: {
    purpose: string;
    modelName: string;
    status: string;
    durationMs: number;
    inputTokens: number | null;
    outputTokens: number | null;
  }[];
  tools: { toolName: string; status: string }[];
}
const items = ref<Run[]>([]),
  detail = ref<Detail | null>(null),
  error = ref("");
async function load() {
  try {
    items.value = await api<Run[]>("/agentops/runs");
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function show(row: Run) {
  try {
    detail.value = await api<Detail>(`/agentops/runs/${row.id}`);
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
function describe(raw: string) {
  try {
    const value = JSON.parse(raw) as Record<string, unknown>;
    return String(
      value.status ??
        value.detail ??
        value.code ??
        (value.content ? "回答已保存" : "事件已记录"),
    );
  } catch {
    return "事件已记录";
  }
}
onMounted(load);
</script>
