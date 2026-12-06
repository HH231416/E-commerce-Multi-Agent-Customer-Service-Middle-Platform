<template>
  <div class="page-heading">
    <div>
      <span class="eyebrow">组织与运行配置</span>
      <h1>系统配置</h1>
      <p>管理店铺坐席容量，核对系统接入与运行边界。</p>
    </div>
  </div>
  <p v-if="error" class="inline-error padded">{{ error }}</p>
  <section class="panel table-panel">
    <div class="section-heading"><h3>员工与接待容量</h3></div>
    <el-table :data="staff"
      ><el-table-column prop="displayName" label="员工" /><el-table-column
        label="角色"
        ><template #default="{ row }">{{
          label(row.role)
        }}</template></el-table-column
      ><el-table-column label="状态"
        ><template #default="{ row }">{{
          Date.now() - row.lastSeen < 90000 ? "在线" : "离线"
        }}</template></el-table-column
      ><el-table-column label="最大接待数"
        ><template #default="{ row }"
          ><el-input-number
            v-model="row.capacity"
            :min="1"
            :max="20"
            size="small" /></template></el-table-column
      ><el-table-column label="操作"
        ><template #default="{ row }"
          ><el-button size="small" @click="save(row)"
            >保存容量</el-button
          ></template
        ></el-table-column
      ></el-table
    >
  </section>
  <section class="panel settings-runtime">
    <div class="section-heading"><h3>当前运行配置</h3></div>
    <dl class="detail-list">
      <div>
        <dt>系统版本</dt>
        <dd>{{ platform.health?.version }}</dd>
      </div>
      <div>
        <dt>交易连接器</dt>
        <dd>
          {{
            platform.health?.commerceMode === "HTTP"
              ? "已配置外部交易系统，请核验目标环境"
              : platform.health?.sandbox
                ? "沙箱模拟，无真实资金动作"
                : "尚未通过正式业务联调"
          }}
        </dd>
      </div>
      <div>
        <dt>对话模型</dt>
        <dd>
          {{
            platform.health?.modelEnabled
              ? "已启用，调用和用量在运行追溯中查看"
              : "未启用，当前采用确定性沙箱流程"
          }}
        </dd>
      </div>
      <div>
        <dt>知识检索</dt>
        <dd>
          {{
            platform.health?.knowledgeMode === "milvus"
              ? "Milvus Dense＋BM25 混合检索"
              : "本地 BM25，仅用于沙箱验证"
          }}
        </dd>
      </div>
      <div>
        <dt>凭据管理</dt>
        <dd>通过服务端环境和密钥管理配置；浏览器不读取密钥。</dd>
      </div>
    </dl>
  </section>
</template>
<script setup lang="ts">
import { ref, onMounted } from "vue";
import { ElMessage } from "element-plus";
import { api, post } from "../api";
import { usePlatform } from "../store";
import type { Staff } from "../types";
import { label } from "../types";
const platform = usePlatform(),
  staff = ref<Staff[]>([]),
  error = ref("");
async function load() {
  try {
    staff.value = await api<Staff[]>("/workbench/staff");
  } catch (ex) {
    error.value = (ex as Error).message;
  }
}
async function save(row: Staff) {
  try {
    await post(`/operations/staff/${row.id}`, {
      capacity: row.capacity,
      enabled: true,
    });
    ElMessage.success("接待容量已更新");
  } catch (ex) {
    ElMessage.error((ex as Error).message);
  }
}
onMounted(load);
</script>
