<template>
  <div class="category-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">故障类别管理</h2>
        <p class="page-subtitle">维护报修类别字典；是否可自助解决决定自助诊断是否分流，删除为软删除不影响历史工单</p>
      </div>
      <div class="header-actions">
        <el-button :loading="loading" @click="load">刷新</el-button>
        <el-button v-if="canManage" type="primary" @click="openCreate">新增类别</el-button>
      </div>
    </div>

    <el-card shadow="never" class="content-card">
      <el-table :data="rows" v-loading="loading" size="small" class="category-table">
        <el-table-column prop="code" label="编码" width="160">
          <template #default="{ row }">{{ row.code || '—' }}</template>
        </el-table-column>
        <el-table-column prop="name" label="类别名称" min-width="140" />
        <el-table-column prop="description" label="描述" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '—' }}</template>
        </el-table-column>
        <el-table-column label="可自助解决" width="130" align="center">
          <template #default="{ row }">
            <el-switch
              v-model="row.isSelfFix"
              :active-value="1"
              :inactive-value="0"
              :disabled="!canManage || saving"
              @change="toggleSelfFix(row)"
            />
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="180">
          <template #default="{ row }">{{ formatTime(row.gmtCreate) }}</template>
        </el-table-column>
        <el-table-column v-if="canManage" label="操作" width="130" fixed="right" align="center">
          <template #default="{ row }">
            <el-button type="primary" link @click="openEdit(row)">编辑</el-button>
            <el-button type="danger" link @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无故障类别，点右上角新增" :image-size="72" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑故障类别' : '新增故障类别'" width="520px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
        <el-form-item label="类别名称" prop="name">
          <el-input v-model="form.name" placeholder="例如：水电维修" maxlength="50" show-word-limit />
        </el-form-item>
        <el-form-item label="类别编码" prop="code">
          <el-input v-model="form.code" placeholder="例如：WATER_ELECTRIC（可留空）" maxlength="30" />
        </el-form-item>
        <el-form-item label="描述" prop="description">
          <el-input v-model="form.description" type="textarea" :rows="2"
                    placeholder="例如：水龙头、电灯、插座等" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item label="可自助解决" prop="isSelfFix">
          <el-switch v-model="form.isSelfFix" :active-value="1" :inactive-value="0" />
          <span class="field-tip">开启后，该类故障会优先走自助诊断分流</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { hasPermission } from '../auth/session';
import { formatApiError } from '../api/http';
import {
  createCategory,
  deleteCategory,
  listCategories,
  updateCategory
} from '../api/category';

const canManage = computed(() => hasPermission('system:category:create'));

const loading = ref(false);
const saving = ref(false);
const rows = ref([]);

const dialogVisible = ref(false);
const editing = ref(false);
const editingId = ref(null);
const formRef = ref(null);
const form = reactive(emptyForm());

function emptyForm() {
  return {
    name: '',
    code: '',
    description: '',
    isSelfFix: 0
  };
}

const rules = {
  name: [{ required: true, message: '请填写类别名称', trigger: 'blur' }]
};

function formatTime(value) {
  if (!value) {return '—';}
  return String(value).replace('T', ' ').slice(0, 19);
}

async function load() {
  loading.value = true;
  try {
    rows.value = await listCategories();
  } catch (e) {
    ElMessage.error('类别加载失败：' + formatApiError(e));
  } finally {
    loading.value = false;
  }
}

function openCreate() {
  editing.value = false;
  editingId.value = null;
  Object.assign(form, emptyForm());
  formRef.value?.clearValidate();
  dialogVisible.value = true;
}

function openEdit(row) {
  editing.value = true;
  editingId.value = row.id;
  Object.assign(form, {
    name: row.name,
    code: row.code || '',
    description: row.description || '',
    isSelfFix: row.isSelfFix ?? 0
  });
  formRef.value?.clearValidate();
  dialogVisible.value = true;
}

async function save() {
  const valid = await formRef.value?.validate().catch(() => false);
  if (!valid) {return;}
  saving.value = true;
  try {
    if (editing.value) {
      await updateCategory(editingId.value, { ...form });
      ElMessage.success('故障类别已更新');
    } else {
      await createCategory({ ...form });
      ElMessage.success('故障类别已新增');
    }
    dialogVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}

async function toggleSelfFix(row) {
  // v-model 已先把 row.isSelfFix 改成新值，这里提交；失败则回滚
  const newValue = row.isSelfFix;
  saving.value = true;
  try {
    await updateCategory(row.id, {
      name: row.name,
      code: row.code || '',
      description: row.description || '',
      isSelfFix: newValue
    });
    ElMessage.success(newValue === 1 ? '已设为可自助解决' : '已取消自助解决');
  } catch (e) {
    row.isSelfFix = newValue === 1 ? 0 : 1;
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除类别「${row.name}」吗？删除为软删除，历史工单仍保留该类别，不会丢失数据。`,
      '删除确认',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await deleteCategory(row.id);
    ElMessage.success('故障类别已删除');
    await load();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.category-page {
  padding: 16px 20px 32px;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  margin-bottom: 14px;
}

.page-title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}

.page-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.content-card {
  border-radius: 8px;
}

.category-table {
  width: 100%;
}

.field-tip {
  margin-left: 10px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
