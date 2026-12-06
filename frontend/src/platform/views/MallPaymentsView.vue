<template>
  <div class="page-heading">
    <div>
      <h2>支付与退款台账</h2>
      <p>支付、退款与通知分别留痕。异常到账阻断履约，需要按原交易核验。</p>
    </div>
    <button class="secondary-button" :disabled="busy" @click="run(load)">
      刷新台账
    </button>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <p class="sandbox-badge">当前支付模式：{{ mallLabel(config.mode) }}</p>
  <el-tabs
    ><el-tab-pane label="支付单"
      ><div class="panel">
        <el-table :data="payments"
          ><el-table-column
            prop="id"
            label="支付单号"
            min-width="260"
          /><el-table-column
            prop="orderId"
            label="订单号"
            min-width="220"
          /><el-table-column label="渠道" width="120"
            ><template #default="{ row }">{{
              mallLabel(row.provider)
            }}</template></el-table-column
          ><el-table-column label="交易金额/已退" min-width="150"
            ><template #default="{ row }"
              >{{ money(row.amountMinor) }} /
              {{ money(row.refundedMinor) }}</template
            ></el-table-column
          ><el-table-column label="状态" min-width="150"
            ><template #default="{ row }"
              >{{ mallLabel(row.status) }}
              <p class="inline-error">{{ row.error }}</p>
              <button
                v-if="
                  ['CREATED', 'PENDING', 'PROCESSING', 'UNKNOWN'].includes(
                    row.status,
                  )
                "
                class="secondary-button"
                :disabled="busy"
                @click="query('payments', row.id)"
              >
                查询原支付单
              </button>
              <button
                v-if="row.status === 'REVIEW'"
                class="secondary-button"
                :disabled="busy"
                @click="refundLate(row.id)"
              >
                原路退回异常到账
              </button></template
            ></el-table-column
          ></el-table
        >
      </div></el-tab-pane
    ><el-tab-pane label="退款单"
      ><div class="panel">
        <el-table :data="refunds"
          ><el-table-column
            prop="id"
            label="原退款业务号"
            min-width="260"
          /><el-table-column
            prop="orderId"
            label="订单号"
            min-width="220"
          /><el-table-column label="退款金额" width="130"
            ><template #default="{ row }">{{
              money(row.amountMinor)
            }}</template></el-table-column
          ><el-table-column label="渠道结果" min-width="150"
            ><template #default="{ row }"
              >{{ mallLabel(row.status)
              }}<button
                v-if="['CREATED', 'PROCESSING', 'UNKNOWN'].includes(row.status)"
                class="secondary-button"
                :disabled="busy"
                @click="query('refunds', row.id)"
              >
                执行 / 查询原退款单
              </button></template
            ></el-table-column
          ><el-table-column label="更新时间" min-width="170"
            ><template #default="{ row }">{{
              date(row.updatedAt)
            }}</template></el-table-column
          ></el-table
        >
      </div></el-tab-pane
    ><el-tab-pane label="支付通知"
      ><div class="panel">
        <el-table :data="notifications"
          ><el-table-column
            prop="id"
            label="事件号"
            min-width="260"
          /><el-table-column
            prop="paymentId"
            label="支付单号"
            min-width="260"
          /><el-table-column label="状态" width="120"
            ><template #default="{ row }">{{
              mallLabel(row.status)
            }}</template></el-table-column
          ><el-table-column label="时间" min-width="170"
            ><template #default="{ row }">{{
              date(row.createdAt)
            }}</template></el-table-column
          ></el-table
        >
      </div></el-tab-pane
    ></el-tabs
  >
</template>
<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, post } from "../api";
import { ElMessageBox } from "element-plus";
import { date, money } from "../types";
import { useMallAction, mallLabel, type MallPayment } from "../mall";
const { busy, error, run } = useMallAction(),
  config = ref({ mode: "disabled" }),
  payments = ref<(MallPayment & { orderId: string })[]>([]),
  refunds = ref<
    {
      id: string;
      orderId: string;
      amountMinor: number;
      status: string;
      updatedAt: number;
    }[]
  >([]),
  notifications = ref<
    { id: string; paymentId: string; status: string; createdAt: number }[]
  >([]);
async function load() {
  [config.value, payments.value, refunds.value, notifications.value] =
    await Promise.all([
      api<typeof config.value>("/mall/payment-config"),
      api<typeof payments.value>("/mall/operations/payments"),
      api<typeof refunds.value>("/mall/operations/refunds"),
      api<typeof notifications.value>("/mall/operations/notifications"),
    ]);
}
onMounted(() => run(load));
function query(kind: string, id: string) {
  void run(async () => {
    await post(`/mall/operations/${kind}/${id}/query`);
    await load();
  });
}
async function refundLate(id: string) {
  try {
    await ElMessageBox.confirm(
      "按原支付单全额原路退回异常到账？金额由服务端锁定，结果以渠道确认为准。",
      "核验异常到账退款",
    );
    void run(async () => {
      await post(`/mall/payments/${id}/late-refund`);
      await load();
    });
  } catch {
    /* 用户取消 */
  }
}
</script>
