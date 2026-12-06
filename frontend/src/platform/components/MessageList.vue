<template>
  <div class="message-list" ref="list">
    <div v-if="!messages.length" class="welcome">
      <div class="welcome-symbol">禾</div>
      <h2>你好，有什么可以帮你？</h2>
      <p>查询订单、了解商品，或提交售后申请。</p>
    </div>
    <article
      v-for="message in messages"
      :key="message.id"
      class="chat-entry"
      :class="message.role.toLowerCase()"
    >
      <div v-if="message.role !== 'SYSTEM'" class="message-caption">
        {{
          message.role === "USER"
            ? "买家"
            : message.role === "STAFF"
              ? (message.metadata.displayName ?? "人工客服")
              : "智能客服"
        }}
        <time>{{ date(message.createdAt) }}</time>
      </div>
      <div
        class="message-bubble"
        v-html="renderMarkdown(message.content)"
      ></div>
      <details v-if="message.metadata.evidence?.length" class="source-details">
        <summary>{{ message.metadata.evidence.length }} 条政策来源</summary>
        <div v-for="(e, i) in message.metadata.evidence" :key="e.id">
          <strong>[S{{ i + 1 }}] {{ e.title }}</strong>
          <p>{{ e.content }}</p>
          <small>知识版本 {{ e.releaseId }}</small>
        </div>
      </details>
      <div
        v-if="
          canFeedback && message.role === 'ASSISTANT' && message.metadata.runId
        "
        class="feedback-actions"
      >
        <button @click="$emit('feedback', message.metadata.runId, true)">
          有帮助</button
        ><button @click="$emit('feedback', message.metadata.runId, false)">
          未解决
        </button>
      </div>
    </article>
    <article v-if="draftText" class="chat-entry assistant"><div class="message-caption">智能客服 · 正在生成</div><div class="message-bubble" v-html="renderMarkdown(draftText)"></div></article>
    <div v-if="progress" class="live-progress">
      <span class="pulse-dot"></span>{{ progress }}
    </div>
  </div>
</template>
<script setup lang="ts">
import { ref, watch, nextTick } from "vue";
import type { Message } from "../types";
import { date } from "../types";
import { renderMarkdown } from "../../utils/markdown";
const props = defineProps<{
  messages: Message[];
  progress?: string;
  draftText?: string;
  canFeedback?: boolean;
}>();
defineEmits<{ feedback: [runId: string, helpful: boolean] }>();
const list = ref<HTMLElement>();
watch(
  () => [props.messages.length, props.progress,props.draftText],
  async () => {
    await nextTick();
    list.value?.scrollTo({ top: list.value.scrollHeight, behavior: "smooth" });
  },
);
</script>
