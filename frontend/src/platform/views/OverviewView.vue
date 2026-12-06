<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">服务运营</span>
      <h1>服务总览</h1>
      <p>从咨询到解决，关注真实的处理状态与服务质量。</p>
    </div>
    <button class="secondary-button" @click="load">刷新数据</button>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <template v-if="overview"
    ><div class="metric-grid">
      <article
        v-for="metric in metrics"
        :key="metric.name"
        class="panel metric-card"
      >
        <span>{{ metric.name }}</span><strong>{{ metric.value }}</strong
        ><small>{{ metric.description }}</small>
      </article>
    </div>
    <div class="overview-grid">
      <section class="panel">
        <div class="section-heading">
          <h3>运行状态分布</h3>
          <RouterLink to="/runs" class="text-action">查看运行记录 →</RouterLink>
        </div>
        <div ref="chartElement" class="status-chart"></div>
        <p v-if="!overview.runs" class="chart-empty">
          暂无运行数据，买家发起咨询后会在此展示
        </p>
      </section>
      <section class="panel service-health">
        <div class="section-heading"><h3>待关注事项</h3></div>
        <div>
          <span>等待人工接待</span><strong>{{ overview.waiting }}</strong>
        </div>
        <div>
          <span>工单超过响应期限</span
          ><strong :class="{ 'overdue-text': overview.overdue > 0 }">{{
            overview.overdue
          }}</strong>
        </div>
        <div>
          <span>执行结果待对账</span
          ><strong :class="{ 'overdue-text': overview.unknownCommands > 0 }">{{
            overview.unknownCommands
          }}</strong>
        </div>
        <RouterLink to="/workbench" class="primary-button"
          >进入工作台 →</RouterLink
        >
      </section>
    </div>
    <div class="overview-grid">
      <section class="panel usage-panel">
        <div class="section-heading"><h3>模型调用与用量</h3></div>
        <div class="usage-grid">
          <div>
            <strong>{{ overview.modelUsage.calls }}</strong><span
              >请求尝试</span
            >
          </div>
          <div>
            <strong>{{
              overview.modelUsage.knownInputTokens +
              overview.modelUsage.knownOutputTokens
            }}</strong><span>已知 Token</span>
          </div>
          <div>
            <strong>{{
              overview.modelUsage.unknownUsageCalls || 0
            }}</strong><span>用量未知请求</span>
          </div>
        </div>
        <p class="quiet-note">
          按供应商返回的 usage
          记录；未返回用量的请求不计为零成本。费用以供应商账单为准。
        </p>
      </section>
      <section class="panel connector-panel">
        <div class="section-heading"><h3>集成状态</h3></div>
        <div v-for="(value, key) in overview.connectors" :key="key">
          <span>{{ connectorLabels[key] ?? key }}</span><span
            class="connection-value"
            >{{ connectorValues[value] ?? value }}</span
          >
        </div>
        <p class="quiet-note">沙箱、协议验证和真实业务联调分别验收。</p>
      </section>
    </div></template
  >
</template>
<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted, nextTick } from "vue";
import * as echarts from "echarts/core";
import { PieChart } from "echarts/charts";
import { TooltipComponent, LegendComponent } from "echarts/components";
import { CanvasRenderer } from "echarts/renderers";
import { api } from "../api";
import type { Overview } from "../types";
import { label } from "../types";
echarts.use([PieChart, TooltipComponent, LegendComponent, CanvasRenderer]);
const overview = ref<Overview | null>(null),
  error = ref(""),
  chartElement = ref<HTMLDivElement>();
let chart: echarts.ECharts | undefined, observer: ResizeObserver | undefined;
const connectorLabels: Record<string, string> = {
    commerce: "订单与售后",
    model: "对话模型",
    knowledge: "知识检索",
  },
  connectorValues: Record<string, string> = {
    SANDBOX: "业务沙箱",
    NOT_VERIFIED: "等待真实联调",
    ENABLED: "已启用",
    DISABLED: "未启用",
    local: "本地 BM25 沙箱",
    milvus: "Milvus 混合检索",
  };
const metrics = computed(() =>
  overview.value
    ? [
        {
          name: "累计服务会话",
          value: overview.value.conversations,
          description: "当前店铺的独立会话",
        },
        {
          name: "服务工单",
          value: overview.value.tickets,
          description: "需持续跟进的问题",
        },
        {
          name: "售后申请",
          value: overview.value.aftersales,
          description: "买家确认提交的申请",
        },
        {
          name: "Agent 运行",
          value: overview.value.runs,
          description: "含成功、失败和取消",
        },
      ]
    : [],
);
async function load() {
  try {
    overview.value = await api<Overview>("/operations/overview");
    await nextTick();
    if (chartElement.value) {
      chart ??= echarts.init(chartElement.value);
      chart.setOption({
        color: ["#18a88b", "#4b75df", "#f3b34c", "#e77b79"],
        tooltip: { trigger: "item" },
        legend: { bottom: 10, icon: "circle" },
        series: [
          {
            type: "pie",
            radius: ["48%", "70%"],
            center: ["50%", "42%"],
            label: { show: false },
            data: overview.value.runStates.map((s) => ({
              name: label(s.status),
              value: s.total,
            })),
          },
        ],
      });
      observer ??= new ResizeObserver(() => chart?.resize());
      observer.observe(chartElement.value);
    }
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
onMounted(load);
onUnmounted(() => {
  observer?.disconnect();
  chart?.dispose();
});
</script>
