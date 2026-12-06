import { createRouter, createWebHashHistory } from "vue-router";
import { usePlatform } from "./platform/store";

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    {
      path: "/login",
      name: "login",
      component: () => import("./platform/views/PlatformLogin.vue"),
      meta: { public: true },
    },
    {
      path: "/",
      component: () => import("./platform/PlatformLayout.vue"),
      children: [
        {
          path: "mall",
          component: () => import("./platform/views/MallCatalogView.vue"),
          meta: { title: "青禾商城", roles: ["CUSTOMER"] },
        },
        {
          path: "mall/cart",
          component: () => import("./platform/views/MallCartView.vue"),
          meta: { title: "购物车与结算", roles: ["CUSTOMER"] },
        },
        {
          path: "mall/orders",
          component: () => import("./platform/views/MallOrdersView.vue"),
          meta: { title: "商城订单" },
        },
        {
          path: "mall/operations",
          component: () => import("./platform/views/MallOperationsView.vue"),
          meta: { title: "商品与库存", roles: ["ADMIN"] },
        },
        {
          path: "mall/payments",
          component: () => import("./platform/views/MallPaymentsView.vue"),
          meta: { title: "支付与退款", roles: ["ADMIN"] },
        },
        { path: "", redirect: "/service" },
        {
          path: "service",
          component: () => import("./platform/views/ServiceView.vue"),
          meta: { title: "在线客服", roles: ["CUSTOMER"] },
        },
        {
          path: "overview",
          component: () => import("./platform/views/OverviewView.vue"),
          meta: { title: "服务总览", roles: ["SUPPORT", "ADMIN"] },
        },
        {
          path: "workbench",
          component: () => import("./platform/views/WorkbenchView.vue"),
          meta: { title: "客服工作台", roles: ["SUPPORT", "ADMIN"] },
        },
        {
          path: "tickets",
          component: () => import("./platform/views/TicketsView.vue"),
          meta: { title: "服务工单" },
        },
        {
          path: "aftersales",
          component: () => import("./platform/views/AftersalesView.vue"),
          meta: { title: "售后服务" },
        },
        {
          path: "knowledge",
          component: () => import("./platform/views/KnowledgeView.vue"),
          meta: { title: "知识中心", roles: ["SUPPORT", "ADMIN"] },
        },
        {
          path: "runs",
          component: () => import("./platform/views/RunsView.vue"),
          meta: { title: "运行追溯", roles: ["SUPPORT", "ADMIN"] },
        },
        {
          path: "quality",
          component: () => import("./platform/views/QualityView.vue"),
          meta: { title: "质量与评测", roles: ["SUPPORT", "ADMIN"] },
        },
        {
          path: "settings",
          component: () => import("./platform/views/SettingsView.vue"),
          meta: { title: "系统配置", roles: ["ADMIN"] },
        },
      ],
    },
    {
      path: "/legacy/login",
      component: () => import("./views/LoginView.vue"),
      meta: { public: true, legacy: true },
    },
    {
      path: "/legacy/chat",
      component: () => import("./views/ChatView.vue"),
      meta: { public: true, legacy: true },
    },
    { path: "/chat", redirect: "/service" },
    { path: "/:pathMatch(.*)*", redirect: "/" },
  ],
});

router.beforeEach(async (to) => {
  if (to.meta.legacy) return true;
  const platform = usePlatform();
  await platform.restore();
  if (!platform.actor) return to.meta.public ? true : "/login";
  const home = platform.actor.role === "CUSTOMER" ? "/service" : "/overview";
  if (to.path === "/login") return home;
  const roles = to.meta.roles as string[] | undefined;
  return roles && !roles.includes(platform.actor.role) ? home : true;
});

window.addEventListener("platform:unauthorized", () => {
  usePlatform().actor = null;
  void router.replace("/login");
});

export default router;
