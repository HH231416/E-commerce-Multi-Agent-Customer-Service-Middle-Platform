import { defineStore } from "pinia";
import { ref } from "vue";
import { api, post, clearCsrf } from "./api";
import type { Actor, Health } from "./types";

export const usePlatform = defineStore("platform", () => {
  const actor = ref<Actor | null>(null),
    health = ref<Health | null>(null),
    loaded = ref(false),
    shops = ref<{ id: string; name: string; role: string }[]>([]);
  let pending: Promise<void> | null = null;
  async function restore() {
    if (loaded.value) return;
    if (pending) return pending;
    pending = (async () => {
      const results = await Promise.allSettled([
        api<Actor>("/auth/me"),
        api<Health>("/health"),
      ]);
      actor.value = results[0].status === "fulfilled" ? results[0].value : null;
      health.value =
        results[1].status === "fulfilled" ? results[1].value : null;
      if (actor.value) shops.value = await api("/auth/shops");
      loaded.value = true;
    })();
    try {
      await pending;
    } finally {
      pending = null;
    }
  }
  async function login(username: string, password: string) {
    actor.value = await post<Actor>("/auth/login", { username, password });
    clearCsrf();
    shops.value = await api("/auth/shops");
    loaded.value = true;
  }
  async function logout() {
    await post("/auth/logout");
    actor.value = null;
    clearCsrf();
  }
  async function switchShop(shopId: string) {
    actor.value = await post<Actor>("/auth/shop", { shopId });
    window.location.hash =
      actor.value.role === "CUSTOMER" ? "/service" : "/overview";
    window.location.reload();
  }
  return { actor, health, loaded, shops, restore, login, logout, switchShop };
});
