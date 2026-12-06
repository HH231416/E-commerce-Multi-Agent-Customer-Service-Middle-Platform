<template>
  <div class="page-heading">
    <div>
      <h2>青禾商城</h2>
      <p>选好物，放心买。订单与售后服务在同一处。</p>
    </div>
    <RouterLink class="primary-button" to="/mall/cart"
      >购物车与结算 →</RouterLink
    >
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <div class="panel mall-filter">
    <el-input
      v-model="search"
      placeholder="搜索商品名称、描述"
      clearable
      aria-label="搜索商品"
    /><el-select
      v-model="category"
      placeholder="全部分类"
      clearable
      aria-label="商品分类"
      ><el-option
        v-for="c in categories"
        :key="c.id"
        :label="c.name"
        :value="c.id" /></el-select
    ><button class="secondary-button" :disabled="busy" @click="run(load)">
      刷新商品
    </button>
  </div>
  <div class="mall-product-grid">
    <article v-for="p in filtered" :key="p.id" class="panel mall-product-card">
      <div class="mall-product-cover">
        <span>{{ p.categoryName || "青禾精选" }}</span><strong>{{
          p.name.slice(0, 2)
        }}</strong>
      </div>
      <div class="mall-product-content">
        <h3>{{ p.name }}</h3>
        <p class="mall-description">{{ p.description }}</p>
        <button class="quiet-button" @click="detail = p">查看商品详情</button>
        <el-select v-model="selection[p.id]" :aria-label="`${p.name}规格`"
          ><el-option
            v-for="s in p.skus"
            :key="s.id"
            :value="s.id"
            :label="`${s.specifications} · ${money(s.priceMinor)} · 可用${s.available}件`"
            :disabled="s.available === 0"
        /></el-select>
        <div class="mall-product-bottom">
          <strong>{{ money(selected(p)?.priceMinor ?? 0) }}</strong><button
            class="primary-button"
            :disabled="busy || !selected(p)?.available"
            @click="add(p)"
          >
            加入购物车
          </button>
        </div>
      </div>
    </article>
  </div>
  <p v-if="!filtered.length && !busy" class="empty-hint">
    暂无符合条件的在售商品，请切换分类或联系商家。
  </p>
  <el-dialog
    :model-value="!!detail"
    :title="detail?.name"
    width="620px"
    @close="detail = null"
  >
    <template v-if="detail"
      ><p style="white-space: pre-wrap">{{ detail.description }}</p>
      <p>{{ detail.categoryName || "青禾精选" }}</p>
      <el-select v-model="selection[detail.id]" aria-label="详情规格"
        ><el-option
          v-for="s in detail.skus"
          :key="s.id"
          :value="s.id"
          :label="`${s.specifications} · ${money(s.priceMinor)} · 可用${s.available}件`"
          :disabled="s.available === 0"
      /></el-select>
      <p class="muted">
        购物车不锁库存，结算时会重新核对价格和可售状态。
      </p></template
    >
    <template #footer
      ><el-button @click="detail = null">关闭</el-button
      ><el-button
        type="primary"
        :disabled="busy || !detail || !selected(detail)?.available"
        @click="detail && add(detail)"
        >加入购物车</el-button
      ></template
    >
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ElMessage } from "element-plus";
import { api, post } from "../api";
import { money } from "../types";
import { useMallAction, type MallProduct, type MallCart } from "../mall";
const products = ref<MallProduct[]>([]),
  detail = ref<MallProduct | null>(null),
  categories = ref<{ id: string; name: string }[]>([]),
  selection = ref<Record<string, string>>({}),
  search = ref(""),
  category = ref("");
const { busy, error, run } = useMallAction();
const filtered = computed(() =>
  products.value.filter(
    (p) =>
      (!category.value || p.categoryId === category.value) &&
      (!search.value || `${p.name} ${p.description}`.includes(search.value)),
  ),
);
function selected(p: MallProduct) {
  return p.skus.find((s) => s.id === selection.value[p.id]);
}
async function load() {
  [products.value, categories.value] = await Promise.all([
    api<MallProduct[]>("/mall/products"),
    api<{ id: string; name: string }[]>("/mall/categories"),
  ]);
  for (const p of products.value)
    if (!p.skus.some((s) => s.id === selection.value[p.id]))
      selection.value[p.id] =
        p.skus.find((s) => s.available > 0)?.id ?? p.skus[0]?.id ?? "";
}
function add(p: MallProduct) {
  void run(async () => {
    const s = selected(p);
    if (!s) return;
    const cart = await api<MallCart[]>("/mall/cart");
    const q = (cart.find((i) => i.skuId === s.id)?.quantity ?? 0) + 1;
    await post("/mall/cart", { skuId: s.id, quantity: q });
    ElMessage.success("已加入购物车");
  });
}
onMounted(() => run(load));
</script>
