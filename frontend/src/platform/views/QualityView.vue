<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">持续改进</span>
      <h1>质量与评测</h1>
      <p>用户反馈、知识缺口与回归报告分别记录，质量结论对应实际证据。</p>
    </div>
    <button
      v-if="platform.actor?.role === 'ADMIN'"
      class="primary-button"
      :disabled="running"
      @click="evaluate"
    >
      运行规则契约回归
    </button>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <section class="panel table-panel">
    <div class="section-heading">
      <h3>用户反馈</h3>
      <span class="muted">不满意反馈需要人工复核</span>
    </div>
    <el-table :data="feedback"
      ><el-table-column label="反馈时间" width="150"
        ><template #default="{ row }">{{
          date(row.createdAt)
        }}</template></el-table-column
      ><el-table-column label="评价" width="100"
        ><template #default="{ row }">{{
          row.helpful ? "有帮助" : "未解决"
        }}</template></el-table-column
      ><el-table-column
        prop="note"
        label="反馈说明"
        min-width="180" /><el-table-column
        prop="reviewStatus"
        label="复核状态"
        width="150" /><el-table-column label="操作" width="160"
        ><template #default="{ row }"
          ><button
            v-if="platform.actor?.role === 'ADMIN'"
            class="text-action"
            @click="review(row)"
          >
            复核与标记缺口
          </button></template
        ></el-table-column
      ><template #empty><el-empty description="暂无用户反馈" /></template
    ></el-table>
  </section>
  <section class="panel table-panel" style="margin-top: 24px">
    <div class="section-heading">
      <h3>回归报告</h3>
      <span class="muted"
        >当前为内置规则契约，未调用真实模型，不代表语义质量</span
      >
    </div>
    <el-table :data="reports" @row-click="showReport"
      ><el-table-column label="报告" width="150"
        ><template #default="{ row }">{{
          shortId(row.id)
        }}</template></el-table-column
      ><el-table-column
        prop="mode"
        label="评测模式"
        min-width="180" /><el-table-column label="结果" width="130"
        ><template #default="{ row }"
          >{{ row.passed }} / {{ row.total }}</template
        ></el-table-column
      ><el-table-column label="运行时间" width="150"
        ><template #default="{ row }">{{
          date(row.createdAt)
        }}</template></el-table-column
      ><template #empty><el-empty description="尚未执行规则回归" /></template
    ></el-table>
  </section>
  <el-dialog
    :model-value="!!reviewing"
    title="反馈复核"
    width="550px"
    @close="reviewing = null"
    ><el-select v-model="reviewStatus"
      ><el-option label="确认问题" value="CONFIRMED" /><el-option
        label="标记知识缺口"
        value="KNOWLEDGE_GAP" /><el-option
        label="复核后无需处理"
        value="DISMISSED" /></el-select
    ><el-input
      v-model="reviewNote"
      type="textarea"
      :rows="4"
      placeholder="填写复核依据和改进建议"
      style="margin-top: 16px"
    /><template #footer
      ><el-button @click="reviewing = null">取消</el-button
      ><el-button
        type="primary"
        :disabled="!reviewNote.trim()"
        @click="saveReview"
        >保存复核</el-button
      ></template
    ></el-dialog
  >
  <el-dialog
    :model-value="!!report"
    title="规则契约回归详情"
    width="780px"
    @close="report = null"
    ><p class="quiet-note">
      固定的内置规则用例，不是盲测集，也不继承原 Python 项目的路由指标。
    </p>
    <el-table :data="report?.results"
      ><el-table-column
        prop="input"
        label="输入"
        min-width="240"
      /><el-table-column label="期望领域"
        ><template #default="{ row }">{{
          row.expected.join(", ")
        }}</template></el-table-column
      ><el-table-column label="实际领域"
        ><template #default="{ row }">{{
          row.actual.join(", ")
        }}</template></el-table-column
      ><el-table-column label="结果" width="80"
        ><template #default="{ row }">{{
          row.passed ? "通过" : "失败"
        }}</template></el-table-column
      ></el-table
    ></el-dialog
  >
</template>
<script setup lang="ts">
import { ref, onMounted } from "vue";
import { ElMessage } from "element-plus";
import { api, post } from "../api";
import { usePlatform } from "../store";
import { date, shortId } from "../types";
interface Feedback {
  id: string;
  helpful: boolean;
  note: string;
  reviewStatus: string;
  createdAt: number;
}
interface Report {
  id: string;
  mode: string;
  total: number;
  passed: number;
  createdAt: number;
  results?: {
    input: string;
    expected: string[];
    actual: string[];
    passed: boolean;
  }[];
}
const platform = usePlatform(),
  feedback = ref<Feedback[]>([]),
  reports = ref<Report[]>([]),
  error = ref(""),
  running = ref(false),
  reviewing = ref<Feedback | null>(null),
  reviewStatus = ref("KNOWLEDGE_GAP"),
  reviewNote = ref(""),
  report = ref<Report | null>(null);
async function load() {
  try {
    [feedback.value, reports.value] = await Promise.all([
      api<Feedback[]>("/quality/feedback"),
      api<Report[]>("/evaluations"),
    ]);
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function evaluate() {
  running.value = true;
  try {
    report.value = await post<Report>("/evaluations/contracts");
    await load();
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    running.value = false;
  }
}
async function showReport(row: Report) {
  report.value = await api<Report>(`/evaluations/${row.id}`);
}
function review(row: Feedback) {
  reviewing.value = row;
  reviewNote.value = "";
}
async function saveReview() {
  if (!reviewing.value) return;
  try {
    await post(`/quality/feedback/${reviewing.value.id}/review`, {
      status: reviewStatus.value,
      note: reviewNote.value,
    });
    reviewing.value = null;
    await load();
    ElMessage.success("复核已保存；知识条目仍需在知识中心单独审核发布");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  }
}
onMounted(load);
</script>
