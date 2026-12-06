<template>
  <div class="platform-shell">
    <aside class="platform-nav">
      <RouterLink class="platform-brand" :to="buyer ? '/service' : '/overview'"
        ><span class="brand-mark">禾</span
        ><span>青禾客服<small>电商多智能体中台</small></span></RouterLink
      >
      <div class="nav-group-label">{{ buyer ? "客户服务" : "服务管理" }}</div>
      <nav>
        <RouterLink v-for="item in navigation" :key="item.path" :to="item.path"
          ><component :is="item.icon" /><span>{{ item.name }}</span></RouterLink
        >
      </nav>
      <div class="nav-footer">
        <span class="online-dot"></span>服务入口已连接<small
          >v{{ platform.health?.version ?? "2.0.0" }}</small
        >
      </div>
    </aside>
    <div class="platform-body">
      <header class="platform-topbar">
        <div>
          <select
            class="shop-switcher"
            :value="platform.actor?.shopId"
            aria-label="当前店铺"
            @change="switchShop"
          >
            <option
              v-for="shop in platform.shops"
              :key="shop.id"
              :value="shop.id"
            >
              {{ shop.name }}
            </option></select
          ><span class="topbar-separator">/</span
          ><strong>{{ route.meta.title }}</strong>
        </div>
        <div class="identity-actions">
          <span v-if="platform.health?.sandbox" class="sandbox-badge"
            >业务沙箱</span
          ><span class="avatar">{{
            platform.actor?.displayName.slice(0, 1)
          }}</span
          ><span
            >{{ platform.actor?.displayName
            }}<small>{{ label(platform.actor?.role ?? "") }}</small></span
          ><button class="quiet-button" @click="logout">退出</button>
        </div>
      </header>
      <main class="platform-main"><RouterView /></main>
    </div>
  </div>
</template>
<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import {
  ChatDotRound,
  Tickets,
  DataAnalysis,
  Headset,
  Reading,
  Connection,
  Setting,
  Goods,
  ShoppingCart,
  Box,
  Wallet,
} from "@element-plus/icons-vue";
import { usePlatform } from "./store";
import { label } from "./types";
const platform = usePlatform(),
  route = useRoute(),
  router = useRouter();
const buyer = computed(() => platform.actor?.role === "CUSTOMER");
const navigation = computed(() =>
  buyer.value
    ? [
        { path: "/mall", name: "青禾商城", icon: Goods },
        { path: "/mall/cart", name: "购物车与结算", icon: ShoppingCart },
        { path: "/mall/orders", name: "我的订单", icon: Box },
        { path: "/service", name: "在线客服", icon: ChatDotRound },
        { path: "/aftersales", name: "我的售后", icon: Tickets },
        { path: "/tickets", name: "我的服务工单", icon: Headset },
      ]
    : [
        { path: "/mall/orders", name: "商城订单", icon: Box },
        ...(platform.actor?.role === "ADMIN"
          ? [
              { path: "/mall/operations", name: "商品与库存", icon: Goods },
              { path: "/mall/payments", name: "支付与退款", icon: Wallet },
            ]
          : []),
        { path: "/overview", name: "服务总览", icon: DataAnalysis },
        { path: "/workbench", name: "客服工作台", icon: Headset },
        { path: "/tickets", name: "工单中心", icon: Tickets },
        { path: "/aftersales", name: "售后中心", icon: ChatDotRound },
        { path: "/knowledge", name: "知识中心", icon: Reading },
        { path: "/runs", name: "运行追溯", icon: Connection },
        { path: "/quality", name: "质量与评测", icon: DataAnalysis },
        ...(platform.actor?.role === "ADMIN"
          ? [{ path: "/settings", name: "系统配置", icon: Setting }]
          : []),
      ],
);
async function switchShop(event: Event) {
  try {
    await platform.switchShop((event.target as HTMLSelectElement).value);
  } catch (ex) {
    const { ElMessage } = await import("element-plus");
    ElMessage.error((ex as Error).message);
  }
}
async function logout() {
  await platform.logout();
  await router.replace("/login");
}
</script>
