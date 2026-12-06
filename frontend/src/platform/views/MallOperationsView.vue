<template>
  <div class="page-heading">
    <div>
      <h2>商品与库存</h2>
      <p>按 SKU 维护价格和可售库存，下单占用与出库扣减均保留流水。</p>
    </div>
    <button class="primary-button" :disabled="busy" @click="newProduct = true">
      发布新商品
    </button>
  </div>
  <p v-if="error" class="inline-error padded" role="alert">{{ error }}</p>
  <el-tabs v-model="tab"
    ><el-tab-pane label="商品 SKU" name="catalog"
      ><section
        v-for="p in products"
        :key="p.id"
        class="panel padded mall-section"
      >
        <div class="section-heading">
          <div>
            <h3>{{ p.name }}</h3>
            <p>{{ p.categoryName || "未分类" }} · {{ p.description }}</p>
          </div>
          <button
            class="secondary-button"
            :disabled="busy"
            @click="toggleProduct(p)"
          >
            {{ p.status === "ON_SALE" ? "下架商品" : "上架商品" }}
          </button>
        </div>
        <el-table :data="p.skus"
          ><el-table-column
            prop="code"
            label="SKU编码"
            min-width="160"
          /><el-table-column
            prop="specifications"
            label="规格"
            min-width="150"
          /><el-table-column label="单价" width="110"
            ><template #default="{ row }">{{
              money(row.priceMinor)
            }}</template></el-table-column
          ><el-table-column label="状态" width="100"
            ><template #default="{ row }">{{
              mallLabel(row.status)
            }}</template></el-table-column
          ><el-table-column label="现存 / 占用 / 可用" min-width="160"
            ><template #default="{ row }"
              >{{ row.onHand }} / {{ row.reserved }} /
              {{ row.available }}</template
            ></el-table-column
          ><el-table-column label="操作" min-width="160"
            ><template #default="{ row }"
              ><button
                class="quiet-button"
                :disabled="busy"
                @click="editSku(row)"
              >
                价格与上下架</button
              ><button
                class="quiet-button"
                :disabled="busy"
                @click="adjust(row)"
              >
                调库存
              </button></template
            ></el-table-column
          ></el-table
        >
      </section></el-tab-pane
    >
    <el-tab-pane label="库存流水" name="ledger"
      ><div class="panel">
        <el-table :data="ledger"
          ><el-table-column
            prop="code"
            label="SKU"
            min-width="170"
          /><el-table-column label="类型" width="120"
            ><template #default="{ row }">{{
              mallLabel(row.operation)
            }}</template></el-table-column
          ><el-table-column
            prop="quantity"
            label="变动数量"
            width="100"
          /><el-table-column label="变动后现存/占用" min-width="150"
            ><template #default="{ row }"
              >{{ row.onHand }} / {{ row.reserved }}</template
            ></el-table-column
          ><el-table-column
            prop="businessKey"
            label="业务号"
            min-width="220"
          /><el-table-column label="时间" min-width="160"
            ><template #default="{ row }">{{
              date(row.createdAt)
            }}</template></el-table-column
          ></el-table
        >
      </div></el-tab-pane
    >
    <el-tab-pane label="计价规则" name="policy"
      ><section class="panel padded mall-policy">
        <h3>店铺满减与运费</h3>
        <p>金额单位为分。门槛为0表示禁用对应满减或免邮；更新后旧报价失效。</p>
        <el-form label-width="150px"
          ><el-form-item label="固定运费（分）"
            ><el-input-number
              v-model="policy.shippingMinor"
              :min="0"
              :precision="0" /></el-form-item
          ><el-form-item label="免邮门槛（分）"
            ><el-input-number
              v-model="policy.freeShippingThreshold"
              :min="0"
              :precision="0" /></el-form-item
          ><el-form-item label="满减门槛（分）"
            ><el-input-number
              v-model="policy.discountThreshold"
              :min="0"
              :precision="0" /></el-form-item
          ><el-form-item label="满减金额（分）"
            ><el-input-number
              v-model="policy.discountMinor"
              :min="0"
              :precision="0" /></el-form-item></el-form
        ><button class="primary-button" :disabled="busy" @click="savePolicy">
          保存计价规则
        </button>
      </section></el-tab-pane
    ></el-tabs
  >
  <el-dialog v-model="newProduct" title="发布商品" width="760px"
    ><el-form label-position="top"
      ><el-form-item label="商品名称"
        ><el-input
          v-model="form.name"
          aria-label="商品名称"
          maxlength="200" /></el-form-item
      ><el-form-item label="商品描述"
        ><el-input
          v-model="form.description"
          type="textarea"
          aria-label="商品描述"
          maxlength="10000" /></el-form-item
      ><el-form-item label="分类"
        ><el-select v-model="form.categoryId" clearable aria-label="新商品分类"
          ><el-option
            v-for="c in categories"
            :key="c.id"
            :value="c.id"
            :label="c.name" /></el-select
        ><button class="quiet-button" :disabled="busy" @click="addCategory">
          新增分类
        </button></el-form-item
      >
      <div v-for="(s, index) in form.skus" :key="index" class="mall-sku-editor">
        <el-input
          v-model="s.code"
          :aria-label="`SKU编码${index + 1}`"
          placeholder="SKU编码"
        /><el-input
          v-model="s.specifications"
          :aria-label="`规格${index + 1}`"
          placeholder="颜色 / 尺寸等规格"
        /><label
          >单价（分）<el-input-number
            v-model="s.priceMinor"
            :min="1"
            :max="100000000"
            :precision="0"
            :aria-label="`单价${index + 1}`" /></label
        ><label
          >初始库存<el-input-number
            v-model="s.stock"
            :min="0"
            :max="1000000"
            :precision="0"
            :aria-label="`库存${index + 1}`" /></label
        ><el-button
          v-if="form.skus.length > 1"
          @click="form.skus.splice(index, 1)"
          >移除</el-button
        >
      </div>
      <el-button
        :disabled="form.skus.length >= 30"
        @click="
          form.skus.push({
            code: '',
            specifications: '',
            priceMinor: 1,
            stock: 0,
          })
        "
        >增加规格</el-button
      ></el-form
    ><template #footer
      ><el-button @click="newProduct = false">取消</el-button
      ><el-button type="primary" :disabled="busy" @click="create"
        >发布商品</el-button
      ></template
    ></el-dialog
  >
  <el-dialog v-model="skuDialog" title="SKU价格与状态" width="440px"
    ><el-form label-position="top"
      ><el-form-item label="单价（分）"
        ><el-input-number
          v-model="skuForm.priceMinor"
          :min="1"
          :max="100000000"
          :precision="0" /></el-form-item
      ><el-form-item label="销售状态"
        ><el-select v-model="skuForm.status"
          ><el-option label="在售" value="ON_SALE" /><el-option
            label="下架"
            value="OFF_SALE" /></el-select></el-form-item></el-form
    ><template #footer
      ><el-button @click="skuDialog = false">取消</el-button
      ><el-button type="primary" :disabled="busy" @click="saveSku"
        >保存SKU</el-button
      ></template
    ></el-dialog
  >
</template>
<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { ElMessageBox } from "element-plus";
import { api, post } from "../api";
import { money, date } from "../types";
import {
  useMallAction,
  mallLabel,
  type MallProduct,
  type MallSku,
} from "../mall";
const { busy, error, run } = useMallAction(),
  products = ref<MallProduct[]>([]),
  categories = ref<{ id: string; name: string }[]>([]),
  ledger = ref<
    {
      id: string;
      code: string;
      operation: string;
      quantity: number;
      onHand: number;
      reserved: number;
      businessKey: string;
      createdAt: number;
    }[]
  >([]),
  tab = ref("catalog"),
  newProduct = ref(false),
  skuDialog = ref(false),
  skuId = ref("");
const form = reactive({
    name: "",
    description: "",
    categoryId: "",
    skus: [{ code: "", specifications: "", priceMinor: 100, stock: 0 }],
  }),
  skuForm = reactive({ priceMinor: 1, status: "ON_SALE", version: 1 }),
  policy = reactive({
    shippingMinor: 0,
    freeShippingThreshold: 0,
    discountThreshold: 0,
    discountMinor: 0,
    version: 0,
  });
async function load() {
  const [p, c, l, rule] = await Promise.all([
    api<MallProduct[]>("/mall/products"),
    api<{ id: string; name: string }[]>("/mall/categories"),
    api<typeof ledger.value>("/mall/inventory/ledger"),
    api<typeof policy>("/mall/policy"),
  ]);
  products.value = p;
  categories.value = c;
  ledger.value = l;
  Object.assign(policy, rule);
}
function create() {
  void run(async () => {
    await post("/mall/products", form);
    newProduct.value = false;
    Object.assign(form, {
      name: "",
      description: "",
      categoryId: "",
      skus: [{ code: "", specifications: "", priceMinor: 100, stock: 0 }],
    });
    await load();
  });
}
function toggleProduct(p: MallProduct) {
  void run(async () => {
    await post(`/mall/products/${p.id}/status`, {
      status: p.status === "ON_SALE" ? "OFF_SALE" : "ON_SALE",
      version: p.version,
    });
    await load();
  });
}
function editSku(s: MallSku) {
  skuId.value = s.id;
  Object.assign(skuForm, {
    priceMinor: s.priceMinor,
    status: s.status,
    version: s.version,
  });
  skuDialog.value = true;
}
function saveSku() {
  void run(async () => {
    await post(`/mall/skus/${skuId.value}`, skuForm);
    skuDialog.value = false;
    await load();
  });
}
async function adjust(s: MallSku) {
  try {
    const { value } = await ElMessageBox.prompt(
      "输入库存增减整数，正数入库，负数调减；占用库存不能被减掉。",
      "调整库存",
      { inputPattern: /^-?[1-9]\d{0,6}$/, inputErrorMessage: "请输入非零整数" },
    );
    void run(async () => {
      await post(`/mall/skus/${s.id}/stock`, {
        delta: Number(value),
        requestKey: crypto.randomUUID(),
      });
      await load();
    });
  } catch {
    /* 用户取消 */
  }
}
async function addCategory() {
  try {
    const { value } = await ElMessageBox.prompt("请输入分类名称", "新增分类", {
      inputValidator: (v) => !!v.trim() || "名称不能为空",
    });
    void run(async () => {
      const c = await post<{ id: string }>("/mall/categories", { name: value });
      categories.value = await api("/mall/categories");
      form.categoryId = c.id;
    });
  } catch {
    /* 用户取消 */
  }
}
function savePolicy() {
  void run(async () => {
    await post("/mall/policy", policy);
    await load();
  });
}
onMounted(() => run(load));
</script>
