<template>
  <div class="platform-login">
    <section class="login-story">
      <div class="story-brand"><span class="brand-mark">禾</span>青禾客服</div>
      <div>
        <span class="eyebrow">连接每一次咨询与处理</span>
        <h1>让服务有依据，<br />让问题有去向。</h1>
        <p>
          智能咨询与人工协同，在一个工作台完成。<br />从了解商品，到售后处理，每一步清晰可查。
        </p>
        <div class="story-pills">
          <span>可信知识</span><span>人工协同</span><span>售后闭环</span>
        </div>
      </div>
      <small>电商多智能体客服中台 · Vue + Java</small>
    </section>
    <section class="login-form-pane">
      <form @submit.prevent="submit">
        <span class="eyebrow">欢迎回来</span>
        <h2>登录服务平台</h2>
        <p class="muted">使用你的买家或员工账号继续</p>
        <label
          >账号<input
            v-model="username"
            autocomplete="username"
            placeholder="请输入账号"
            required
            maxlength="120" /></label
        ><label
          >密码<input
            v-model="password"
            type="password"
            autocomplete="current-password"
            placeholder="请输入密码"
            required
            maxlength="128"
        /></label>
        <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
        <button class="primary-button login-submit" :disabled="busy">
          {{ busy ? "正在登录…" : "登录" }}<span aria-hidden="true">→</span>
        </button>
        <div v-if="platform.health?.sandbox" class="login-sandbox-note">
          <strong>当前为业务沙箱</strong>
          <p>买家 buyer · 坐席 support · 主管 admin</p>
          <p>密码使用启动时配置的沙箱密码；未配置时查看后端本地访问文件。</p>
        </div>
        <p v-if="!platform.health" class="inline-error">
          暂时无法连接 Java 服务，请检查后端是否启动。
        </p>
      </form>
    </section>
  </div>
</template>
<script setup lang="ts">
import { ref } from "vue";
import { useRouter } from "vue-router";
import { usePlatform } from "../store";
const username = ref(""),
  password = ref(""),
  busy = ref(false),
  error = ref("");
const platform = usePlatform(),
  router = useRouter();
async function submit() {
  busy.value = true;
  error.value = "";
  try {
    await platform.login(username.value, password.value);
    password.value = "";
    await router.replace(
      platform.actor?.role === "CUSTOMER" ? "/service" : "/overview",
    );
  } catch (ex) {
    error.value = (ex as Error).message;
  } finally {
    busy.value = false;
  }
}
</script>
