<template>
  <span class="status-tag" :class="tone">{{ label(status) }}</span>
</template>
<script setup lang="ts">
import { computed } from "vue";
import { label } from "../types";
const props = defineProps<{ status: string }>();
const tone = computed(() =>
  ["COMPLETED", "SUCCEEDED", "APPROVED", "READY", "RESOLVED"].includes(
    props.status,
  )
    ? "positive"
    : ["FAILED", "REJECTED", "UNKNOWN"].includes(props.status)
      ? "negative"
      : [
            "WAITING_HUMAN",
            "UNDER_REVIEW",
            "AWAITING_CONFIRMATION",
            "WAITING_RETURN",
          ].includes(props.status)
        ? "attention"
        : "",
);
</script>
