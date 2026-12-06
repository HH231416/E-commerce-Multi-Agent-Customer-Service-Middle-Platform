<template>
  <div class="page-heading">
    <div>
      <h2>{{ buyer ? "我的商城订单" : "商城订单与履约" }}</h2>
      <p>
        {{
          buyer
            ? "订单、支付与物流状态随时可查，也可以带订单号咨询客服。"
            : "客服可查询，商城管理员核验收货信息后发货。"
        }}
      </p>
    </div>
    <button class="secondary-button" :disabled="busy" @click="run(load)">
      刷新订单
    </button>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <section class="panel">
    <el-table :data="orders" @row-click="select"
      ><el-table-column
        prop="id"
        label="订单号"
        min-width="240"
      /><el-table-column label="应付 / 已退款" min-width="160"
        ><template #default="{ row }"
          >{{ money(row.totalMinor)
          }}<small v-if="row.refundedMinor">
            / {{ money(row.refundedMinor) }}</small
          ></template
        ></el-table-column
      ><el-table-column label="订单状态" width="130"
        ><template #default="{ row }">{{
          mallLabel(row.status)
        }}</template></el-table-column
      ><el-table-column label="支付 / 退款" min-width="180"
        ><template #default="{ row }"
          >{{ mallLabel(row.paymentStatus) }} /
          {{ mallLabel(row.refundStatus) }}</template
        ></el-table-column
      ><el-table-column label="创建时间" min-width="160"
        ><template #default="{ row }">{{
          date(row.createdAt)
        }}</template></el-table-column
      ><el-table-column label="详情" width="100"
        ><template #default="{ row }"
          ><button class="quiet-button" @click.stop="select(row)">
            查看订单
          </button></template
        ></el-table-column
      ></el-table
    >
  </section>
  <section v-if="detail" class="panel padded mall-section">
    <div class="section-heading">
      <div>
        <h3>订单 {{ detail.id }}</h3>
        <p>{{ mallLabel(detail.status) }} · {{ detail.tracking }}</p>
      </div>
      <RouterLink
        v-if="buyer"
        class="secondary-button"
        :to="{ path: '/service', query: { order: detail.id } }"
        >咨询此订单</RouterLink
      >
    </div>
    <el-table :data="detail.items"
      ><el-table-column
        prop="productName"
        label="商品"
        min-width="180"
      /><el-table-column
        prop="specifications"
        label="规格"
        min-width="150"
      /><el-table-column
        prop="quantity"
        label="数量"
        width="80"
      /><el-table-column label="成交单价" width="130"
        ><template #default="{ row }">{{
          money(row.unitPriceMinor)
        }}</template></el-table-column
      ><el-table-column label="分摊实付" width="130"
        ><template #default="{ row }">{{
          money(row.paidMinor)
        }}</template></el-table-column
      ></el-table
    >
    <div class="mall-order-columns">
      <div>
        <h4>金额明细</h4>
        <p>
          商品 {{ money(detail.goodsMinor) }} · 优惠 −{{
            money(detail.discountMinor)
          }}
          · 运费 {{ money(detail.shippingMinor) }}
        </p>
        <p>
          <strong>应付 {{ money(detail.totalMinor) }}</strong> · 已付
          {{ money(detail.paidMinor) }} · 已退 {{ money(detail.refundedMinor) }}
        </p>
        <p v-if="detail.status === 'PENDING_PAYMENT'">
          付款截止 {{ date(detail.expiresAt) }}
        </p>
      </div>
      <div v-if="detail.address">
        <h4>收货信息</h4>
        <p>{{ detail.address.recipient }} · {{ detail.address.phone }}</p>
        <p>{{ detail.address.region }} {{ detail.address.street }}</p>
      </div>
    </div>
    <div
      v-if="buyer && detail.status === 'PENDING_PAYMENT'"
      class="mall-actions"
    >
      <button
        v-if="!detail.payment"
        class="primary-button"
        :disabled="busy"
        @click="act('payment')"
      >
        进入收银台</button
      ><template v-else
        ><strong>{{
          detail.payment.provider === "sandbox"
            ? "本地沙箱收银台（无真实扣款）"
            : "商户支付网关"
        }}</strong
        ><button
          class="primary-button"
          :disabled="
            busy || ['PAID', 'CLOSED', 'REVIEW'].includes(detail.payment.status)
          "
          @click="act('payment/submit')"
        >
          {{
            detail.payment.provider === "sandbox" ? "沙箱确认支付" : "发起支付"
          }}</button
        ><button
          class="secondary-button"
          :disabled="busy"
          @click="act('payment/query')"
        >
          查询支付结果</button
        ><a
          v-if="detail.payment.checkoutUrl"
          class="secondary-button"
          :href="detail.payment.checkoutUrl"
          target="_blank"
          rel="noopener noreferrer"
          >前往渠道收银台 ↗</a
        ><button
          class="secondary-button"
          :disabled="busy"
          @click="act('payment/close')"
        >
          关闭支付并取消
        </button></template
      ><button class="secondary-button" :disabled="busy" @click="cancel">
        取消未付款订单
      </button>
    </div>
    <p v-if="detail.payment">
      支付状态：{{ mallLabel(detail.payment.status) }}
      <span v-if="detail.payment.error" class="inline-error">{{
        detail.payment.error
      }}</span>
    </p>
    <div v-if="admin && detail.status === 'PAID'" class="mall-shipping-form">
      <h4>仓库发货</h4>
      <el-input
        v-model="carrier"
        placeholder="承运商"
        aria-label="承运商"
        maxlength="100"
      /><el-input
        v-model="tracking"
        placeholder="运单号"
        aria-label="运单号"
        maxlength="120"
      /><button
        class="primary-button"
        :disabled="busy || !carrier.trim() || !tracking.trim()"
        @click="ship"
      >
        确认出库发货
      </button>
    </div>
    <div v-if="detail.shipment" class="drawer-section">
      <h4>包裹与物流</h4>
      <p>
        {{ detail.shipment.carrier }} · {{ detail.shipment.trackingNo }} ·
        {{ mallLabel(detail.shipment.status) }}
      </p>
      <p v-for="e in detail.shipment.events" :key="e.id">
        {{ date(e.createdAt) }} · {{ e.description }}
      </p>
      <button
        v-if="buyer && detail.fulfillmentStatus === 'SHIPPED'"
        class="primary-button"
        :disabled="busy"
        @click="receive"
      >
        确认收货
      </button>
    </div>
  </section>
</template>
<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessageBox } from "element-plus";
import { api, post } from "../api";
import { usePlatform } from "../store";
import { money, date } from "../types";
import { mallLabel, useMallAction, type MallOrder } from "../mall";
const platform = usePlatform(),
  route = useRoute(),
  router = useRouter(),
  buyer = computed(() => platform.actor?.role === "CUSTOMER"),
  admin = computed(() => platform.actor?.role === "ADMIN"),
  { busy, error, run } = useMallAction(),
  orders = ref<MallOrder[]>([]),
  detail = ref<MallOrder | null>(null),
  carrier = ref(""),
  tracking = ref("");
async function load() {
  orders.value = await api<MallOrder[]>("/mall/orders");
  const id =
    detail.value?.id ||
    (typeof route.query.order === "string" ? route.query.order : "");
  if (id) detail.value = await api<MallOrder>(`/mall/orders/${id}`);
}
function select(o: MallOrder) {
  void run(async () => {
    detail.value = await api<MallOrder>(`/mall/orders/${o.id}`);
    carrier.value = "";
    tracking.value = "";
    await router.replace({ query: { order: o.id } });
  });
}
function act(path: string) {
  void run(async () => {
    if (!detail.value) return;
    await post(`/mall/orders/${detail.value.id}/${path}`);
    await load();
  });
}
async function cancel() {
  try {
    await ElMessageBox.confirm("确认取消未付款订单并释放库存？", "取消订单");
    act("cancel");
  } catch {
    /* 用户取消 */
  }
}
async function receive() {
  try {
    await ElMessageBox.confirm(
      "请确认已实际收到包裹。确认后按签收时间计算自助售后期限。",
      "确认收货",
    );
    act("received");
  } catch {
    /* 用户取消 */
  }
}
function ship() {
  void run(async () => {
    if (!detail.value) return;
    await post(`/mall/orders/${detail.value.id}/shipment`, {
      carrier: carrier.value,
      trackingNo: tracking.value,
      requestKey: `shipment-${detail.value.id}`,
    });
    await load();
  });
}
onMounted(() => run(load));
</script>
