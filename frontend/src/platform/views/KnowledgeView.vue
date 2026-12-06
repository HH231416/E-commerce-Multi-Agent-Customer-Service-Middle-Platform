<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">可信知识</span>
      <h1>知识中心</h1>
      <p>审核后发布，按适用范围检索，每条回答可回溯来源。</p>
    </div>
    <div class="button-row">
      <input
        ref="fileInput"
        type="file"
        accept=".md,.txt,.pdf,.docx"
        hidden
        @change="uploadFile"
      /><button class="secondary-button" @click="fileInput?.click()">
        上传文档</button
      ><button class="primary-button" @click="editing = true">
        ＋ 新建知识
      </button>
    </div>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <div class="knowledge-grid">
    <section class="panel table-panel">
      <div class="section-heading">
        <h3>知识文档</h3>
        <span class="muted">{{ documents.length }} 份</span>
      </div>
      <el-table :data="documents"
        ><el-table-column
          prop="title"
          label="文档标题"
          min-width="220" /><el-table-column label="可见范围" width="130"
          ><template #default="{ row }">{{
            label(row.visibility)
          }}</template></el-table-column
        ><el-table-column label="状态" width="130"
          ><template #default="{ row }"
            ><StatusTag :status="row.status" /></template></el-table-column
        ><el-table-column label="操作" min-width="170"
          ><template #default="{ row }"
            ><template v-if="platform.actor?.role === 'ADMIN'"
              ><button
                v-if="row.status === 'PENDING'"
                class="text-action"
                @click="setStatus(row, 'APPROVED')"
              >
                审核通过</button
              ><button
                v-if="row.status === 'PENDING'"
                class="text-action danger-action"
                @click="setStatus(row, 'REJECTED')"
              >
                拒绝</button
              ><button
                v-if="row.status === 'APPROVED'"
                class="text-action danger-action"
                @click="setStatus(row, 'WITHDRAWN')"
              >
                立即撤回
              </button></template
            ><span v-else class="muted">由主管审核发布</span></template
          ></el-table-column
        ><template #empty
          ><el-empty description="上传文档或创建知识条目" /></template
      ></el-table>
    </section>
    <aside class="panel release-panel">
      <div class="section-heading">
        <h3>发布版本</h3>
        <span class="mode-label">{{
          releases?.mode === "milvus" ? "混合检索" : "本地沙箱检索"
        }}</span>
      </div>
      <div class="release-content">
        <span class="context-label">当前活跃版本</span>
        <p class="mono">
          {{
            releases?.active.releaseId
              ? shortId(releases.active.releaseId)
              : "尚未发布"
          }}
        </p>
        <button
          v-if="platform.actor?.role === 'ADMIN'"
          class="primary-button full-width"
          :disabled="building"
          @click="build"
        >
          {{ building ? "正在构建…" : "构建已审核知识版本" }}
        </button>
        <div
          v-for="release in releases?.items"
          :key="release.id"
          class="release-row"
        >
          <div>
            <strong class="mono">{{ shortId(release.id) }}</strong><small>{{
              date(release.createdAt)
            }}</small>
          </div>
          <StatusTag :status="release.status" /><button
            v-if="
              release.status === 'READY' &&
              release.id !== releases?.active.releaseId &&
              platform.actor?.role === 'ADMIN'
            "
            class="text-action"
            @click="activate(release)"
          >
            激活</button
          ><span
            v-else-if="release.id === releases?.active.releaseId"
            class="active-release"
            >当前</span
          >
        </div>
      </div>
    </aside>
  </div>
  <section class="panel retrieval-test">
    <div class="section-heading">
      <h3>检索验证</h3>
      <span class="muted">按当前员工权限测试；买家不可见内部文档</span>
    </div>
    <form @submit.prevent="search">
      <el-input
        v-model="query"
        placeholder="例如：签收后七天内怎样申请退货？"
        maxlength="2000"
      /><button class="primary-button" :disabled="!query.trim() || searching">
        检索
      </button>
    </form>
    <div v-if="searched && !evidence.length" class="empty-hint">
      没有找到可用证据
    </div>
    <article v-for="(e, i) in evidence" :key="e.id" class="evidence-card">
      <strong>[S{{ i + 1 }}] {{ e.title }}</strong>
      <p>{{ e.content }}</p>
      <small>{{ e.method }} · {{ shortId(e.releaseId) }}</small>
    </article>
  </section>
  <el-dialog v-model="editing" title="新建知识条目" width="650px"
    ><el-form label-position="top"
      ><el-form-item label="标题"
        ><el-input v-model="title" maxlength="200" /></el-form-item
      ><el-form-item label="可见范围"
        ><el-radio-group v-model="visibility"
          ><el-radio value="PUBLIC">买家公开</el-radio
          ><el-radio value="INTERNAL">仅内部员工</el-radio></el-radio-group
        ></el-form-item
      ><el-form-item label="有效时间"
        ><el-date-picker
          v-model="period"
          type="datetimerange"
          start-placeholder="生效时间"
          end-placeholder="失效时间" /></el-form-item
      ><el-form-item label="知识正文"
        ><el-input
          v-model="content"
          type="textarea"
          :rows="9"
          maxlength="200000"
          placeholder="填写适用条件、具体条款和处理说明" /></el-form-item></el-form
    ><template #footer
      ><el-button @click="editing = false">取消</el-button
      ><el-button
        type="primary"
        :disabled="!title.trim() || !content.trim() || saving"
        @click="create"
        >保存为待审核</el-button
      ></template
    ></el-dialog
  >
</template>
<script setup lang="ts">
import { ref, onMounted } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import { api, post, upload } from "../api";
import { usePlatform } from "../store";
import type { KnowledgeDocument, Releases, Release, Evidence } from "../types";
import { label, date, shortId } from "../types";
import StatusTag from "../components/StatusTag.vue";
const platform = usePlatform(),
  documents = ref<KnowledgeDocument[]>([]),
  releases = ref<Releases | null>(null),
  error = ref(""),
  editing = ref(false),
  title = ref(""),
  content = ref(""),
  visibility = ref("PUBLIC"),
  saving = ref(false),
  building = ref(false),
  query = ref(""),
  searching = ref(false),
  evidence = ref<Evidence[]>([]),
  searched = ref(false),
  fileInput = ref<HTMLInputElement>(),
  period = ref<[Date, Date]>([
    new Date(),
    new Date("2030-01-01T00:00:00+08:00"),
  ]);
async function load() {
  try {
    [documents.value, releases.value] = await Promise.all([
      api<KnowledgeDocument[]>("/knowledge/documents"),
      api<Releases>("/knowledge/releases"),
    ]);
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function create() {
  saving.value = true;
  try {
    await post("/knowledge/documents", {
      title: title.value,
      content: content.value,
      visibility: visibility.value,
      effectiveFrom: period.value[0].getTime(),
      effectiveTo: period.value[1].getTime(),
    });
    editing.value = false;
    title.value = "";
    content.value = "";
    await load();
    ElMessage.success("已保存，等待主管审核");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    saving.value = false;
  }
}
async function uploadFile(event: Event) {
  const target = event.target as HTMLInputElement,
    file = target.files?.[0];
  if (!file) return;
  const data = new FormData();
  data.append("file", file);
  try {
    await upload("/knowledge/documents/upload", data);
    await load();
    ElMessage.success("已解析并保存为待审核文档");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    target.value = "";
  }
}
async function setStatus(row: KnowledgeDocument, status: string) {
  try {
    if (status === "WITHDRAWN")
      await ElMessageBox.confirm(
        "撤回后该文档立即停止参与回答，确认继续？",
        "撤回知识",
      );
    await post(`/knowledge/documents/${row.id}/status`, { status });
    await load();
  } catch (ex) {
    if (ex instanceof Error) ElMessage.error(ex.message);
  }
}
async function build() {
  building.value = true;
  try {
    await post("/knowledge/releases");
    await load();
    ElMessage.success("候选版本已构建，请检查后激活");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
    await load();
  } finally {
    building.value = false;
  }
}
async function activate(release: Release) {
  try {
    await post(`/knowledge/releases/${release.id}/activate`, {
      expectedVersion: releases.value?.active.version ?? 0,
    });
    await load();
    ElMessage.success("活跃知识版本已切换");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
    await load();
  }
}
async function search() {
  searching.value = true;
  try {
    evidence.value = (
      await post<{ evidence: Evidence[] }>("/knowledge/search", {
        query: query.value,
      })
    ).evidence;
    searched.value = true;
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  } finally {
    searching.value = false;
  }
}
onMounted(load);
</script>
