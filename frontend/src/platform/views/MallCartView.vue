<template>
  <div class="page-heading">
    <div>
      <h2>购物车与结算</h2>
      <p>价格、优惠和运费以服务端结算结果为准，提交订单后预留库存30分钟。</p>
    </div>
    <RouterLink class="secondary-button" to="/mall">继续购物</RouterLink>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <section class="panel padded">
    <div class="section-heading">
      <h3>收货地址</h3>
      <button class="secondary-button" :disabled="busy" @click="edit()">
        新增地址
      </button>
    </div>
    <div class="mall-address-grid">
      <article
        v-for="a in addresses"
        :key="a.id"
        class="mall-address"
        :class="{ selected: addressId === a.id }"
      >
        <label
          ><input
            v-model="addressId"
            type="radio"
            :value="a.id"
            @change="invalidate"
          /><strong>{{ a.recipient }} · {{ a.phone }}</strong>
          <p>{{ a.region }} {{ a.street }}</p></label
        ><button class="quiet-button" :disabled="busy" @click="edit(a)">
          编辑</button
        ><button
          class="quiet-button"
          :disabled="busy"
          @click="removeAddress(a)"
        >
          删除
        </button>
      </article>
    </div>
    <p v-if="!addresses.length" class="empty-hint">
      先添加收货地址，再进行结算。
    </p>
  </section>
  <section class="panel padded mall-section">
    <h3>商品清单</h3>
    <el-table :data="cart"
      ><el-table-column label="商品" min-width="200"
        ><template #default="{ row }"
          ><strong>{{ row.name }}</strong>
          <p>{{ row.specifications }}</p>
          <small
            v-if="
              row.skuStatus !== 'ON_SALE' || row.productStatus !== 'ON_SALE'
            "
            class="inline-error"
            >商品已下架，请移除</small
          ></template
        ></el-table-column
      ><el-table-column label="单价" width="130"
        ><template #default="{ row }">{{
          money(row.priceMinor)
        }}</template></el-table-column
      ><el-table-column label="数量 / 可用库存" min-width="180"
        ><template #default="{ row }"
          ><el-input-number
            v-model="row.quantity"
            :min="1"
            :max="99"
            :precision="0"
            :disabled="busy"
            :aria-label="`${row.name}数量`"
            @change="change(row)"
          /><small> 可用{{ row.available }}件</small></template
        ></el-table-column
      ><el-table-column label="操作" width="100"
        ><template #default="{ row }"
          ><button class="quiet-button" :disabled="busy" @click="remove(row)">
            移除
          </button></template
        ></el-table-column
      ></el-table
    >
    <div class="mall-checkout-bar">
      <span>{{ cart.length }} 项商品 · 购物车不占用库存</span
      ><button
        class="primary-button"
        :disabled="busy || !addressId || !cart.length"
        @click="getQuote"
      >
        核算订单
      </button>
    </div>
  </section>
  <section v-if="quote" class="panel padded mall-section">
    <h3>请核对结算报价</h3>
    <p>
      收件人：{{ quote.address.recipient }} · {{ quote.address.region }}
      {{ quote.address.street }}
    </p>
    <dl class="detail-list">
      <div>
        <dt>商品总额</dt>
        <dd>{{ money(quote.goodsMinor) }}</dd>
      </div>
      <div>
        <dt>满减优惠</dt>
        <dd>−{{ money(quote.discountMinor) }}</dd>
      </div>
      <div>
        <dt>运费</dt>
        <dd>{{ money(quote.shippingMinor) }}</dd>
      </div>
      <div>
        <dt>应付金额</dt>
        <dd>
          <strong>{{ money(quote.totalMinor) }}</strong>
        </dd>
      </div>
    </dl>
    <p class="muted">
      报价有效至 {{ date(quote.expiresAt) }}。提交时会重新核对商品版本与库存。
    </p>
    <button class="primary-button" :disabled="busy" @click="placeOrder">
      提交订单
    </button>
  </section>
  <el-dialog v-model="addressDialog" title="收货地址" width="540px"
    ><el-form label-position="top"
      ><el-form-item label="收件人"
        ><el-input
          v-model="form.recipient"
          aria-label="收件人"
          maxlength="80" /></el-form-item
      ><el-form-item label="联系电话"
        ><el-input
          v-model="form.phone"
          aria-label="联系电话"
          maxlength="40" /></el-form-item
      ><el-form-item label="省市区"
        ><el-input
          v-model="form.region"
          aria-label="省市区"
          maxlength="200" /></el-form-item
      ><el-form-item label="详细地址"
        ><el-input
          v-model="form.street"
          aria-label="详细地址"
          maxlength="300" /></el-form-item></el-form
    ><template #footer
      ><el-button @click="addressDialog = false">取消</el-button
      ><el-button type="primary" :disabled="busy" @click="saveAddress"
        >保存地址</el-button
      ></template
    ></el-dialog
  >
</template>
<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { useRouter } from "vue-router";
import { ElMessageBox } from "element-plus";
import { api, post } from "../api";
import { money, date } from "../types";
import {
  useMallAction,
  type MallAddress,
  type MallCart,
  type MallQuote,
  type MallOrder,
} from "../mall";
const router = useRouter(),
  { busy, error, run } = useMallAction(),
  cart = ref<MallCart[]>([]),
  addresses = ref<MallAddress[]>([]),
  addressId = ref(""),
  quote = ref<MallQuote | null>(null),
  addressDialog = ref(false),
  editing = ref(""),
  requestKey = ref("");
const form = reactive({ recipient: "", phone: "", region: "", street: "" });
function invalidate() {
  quote.value = null;
  requestKey.value = "";
}
async function load() {
  [cart.value, addresses.value] = await Promise.all([
    api<MallCart[]>("/mall/cart"),
    api<MallAddress[]>("/mall/addresses"),
  ]);
  if (!addresses.value.some((a) => a.id === addressId.value))
    addressId.value = addresses.value[0]?.id ?? "";
}
function edit(a?: MallAddress) {
  editing.value = a?.id ?? "";
  Object.assign(form, {
    recipient: a?.recipient ?? "",
    phone: a?.phone ?? "",
    region: a?.region ?? "",
    street: a?.street ?? "",
  });
  addressDialog.value = true;
}
function saveAddress() {
  void run(async () => {
    const a = await post<MallAddress>(
      `/mall/addresses${editing.value ? "/" + editing.value : ""}`,
      form,
    );
    await load();
    addressId.value = a.id;
    invalidate();
    addressDialog.value = false;
  });
}
async function removeAddress(a: MallAddress) {
  try {
    await ElMessageBox.confirm(
      "删除此收货地址？历史订单快照会保留。",
      "删除地址",
    );
    void run(async () => {
      await api(`/mall/addresses/${a.id}`, { method: "DELETE" });
      invalidate();
      await load();
    });
  } catch {
    /* 用户取消 */
  }
}
function change(row: MallCart) {
  invalidate();
  void run(async () => {
    await post("/mall/cart", { skuId: row.skuId, quantity: row.quantity });
    await load();
  });
}
function remove(row: MallCart) {
  invalidate();
  void run(async () => {
    await post("/mall/cart", { skuId: row.skuId, quantity: 0 });
    await load();
  });
}
function getQuote() {
  void run(async () => {
    quote.value = await post<MallQuote>("/mall/checkout/quotes", {
      addressId: addressId.value,
      items: cart.value.map((i) => ({ skuId: i.skuId, quantity: i.quantity })),
    });
    requestKey.value = crypto.randomUUID();
  });
}
function placeOrder() {
  void run(async () => {
    if (!quote.value) return;
    const o = await post<MallOrder>("/mall/orders", {
      quoteId: quote.value.id,
      requestKey: requestKey.value,
    });
    await router.push({ path: "/mall/orders", query: { order: o.id } });
  });
}
onMounted(() => run(load));
</script>
