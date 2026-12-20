<template>
  <div class="roles-page">
    <div class="page-header">
      <div>
        <h2 class="page-title">角色管理</h2>
        <p class="page-subtitle">维护角色、权限项，并为角色配置菜单与接口权限</p>
      </div>
      <div class="header-actions">
        <el-button v-permission="'system:role:create'" type="primary" @click="openCreateRole">新增角色</el-button>
        <el-button :loading="loading" @click="reloadAll">刷新</el-button>
      </div>
    </div>

    <el-card shadow="never" class="content-card">
      <el-table :data="rows" v-loading="loading" size="small">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="code" label="角色编码" width="150" show-overflow-tooltip />
        <el-table-column prop="name" label="角色名称" width="160" show-overflow-tooltip />
        <el-table-column prop="description" label="说明" min-width="240" show-overflow-tooltip />
        <el-table-column label="操作" width="250" align="center">
          <template #default="{ row }">
            //配置权限（只起到控制界面 实际需要返回后端查询）
            <el-button v-permission="'system:role:permission'" type="primary" link @click="openPermissions(row)">
              配置权限
            </el-button>
            <el-button v-permission="'system:role:update'" type="primary" link @click="openEditRole(row)">
              编辑
            </el-button>
            <el-tooltip :disabled="row.code !== 'ADMIN'" content="内置管理员角色不允许删除" placement="top">
              <span>
                <el-button v-permission="'system:role:delete'" type="danger" link
                           :disabled="row.code === 'ADMIN'" @click="doDeleteRole(row)">
                  删除
                </el-button>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无角色" :image-size="72" />
        </template>
      </el-table>
    </el-card>

    <el-card shadow="never" class="content-card permission-card">
      <template #header>
        <div class="card-header">
          <div>
            <span class="card-title">权限项管理</span>
            <span class="card-subtitle">菜单、接口权限编码供后端 @RequirePermission 与前端菜单/按钮共用</span>
          </div>
          <el-button v-permission="'system:permission:create'" type="primary" size="small"
                     @click="openCreatePermission">
            新增权限
          </el-button>
        </div>
      </template>
      <el-table :data="permissions" v-loading="permissionLoading" size="small">
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column prop="name" label="权限名称" width="150" show-overflow-tooltip />
        <el-table-column prop="code" label="权限编码" width="210" show-overflow-tooltip />
        <el-table-column label="类型" width="90" align="center">
          <template #default="{ row }">
            <el-tag size="small" :type="typeTag(row.type)">{{ typeText(row.type) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="接口 / 路由" min-width="230" show-overflow-tooltip>
          <template #default="{ row }">{{ permissionTarget(row) }}</template>
        </el-table-column>
        <el-table-column prop="sortNo" label="排序" width="70" align="center" />
        <el-table-column label="操作" width="130" align="center">
          <template #default="{ row }">
            <el-button v-permission="'system:permission:update'" type="primary" link
                       @click="openEditPermission(row)">
              编辑
            </el-button>
            <el-button v-permission="'system:permission:delete'" type="danger" link
                       :disabled="row.code === '*:*'" @click="doDeletePermission(row)">
              删除
            </el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无权限项" :image-size="72" />
        </template>
      </el-table>
    </el-card>

    <el-dialog v-model="roleDialogVisible" :title="roleEditing ? '编辑角色' : '新增角色'" width="480px">
      <el-form :model="roleForm" label-width="90px">
        <el-form-item label="角色编码" required>
          <el-input v-model="roleForm.code" :disabled="roleEditing" maxlength="50"
                    placeholder="字母开头，如 STYLE_AUDITOR" />
          <div v-if="roleEditing" class="form-hint">角色编码创建后不可修改</div>
        </el-form-item>
        <el-form-item label="角色名称" required>
          <el-input v-model="roleForm.name" maxlength="50" />
        </el-form-item>
        <el-form-item label="说明">
          <el-input v-model="roleForm.description" type="textarea" :rows="3" maxlength="200" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="roleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveRole">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="permissionDialogVisible" :title="permissionEditing ? '编辑权限' : '新增权限'" width="620px">
      <el-form :model="permissionForm" label-width="96px">
        <el-form-item label="权限编码" required>
          <el-input v-model="permissionForm.code" :disabled="permissionEditing" maxlength="100"
                    placeholder="如 system:user:read" />
          <div v-if="permissionEditing" class="form-hint">权限编码被接口注解引用，创建后不可修改</div>
        </el-form-item>
        <el-form-item label="权限名称" required>
          <el-input v-model="permissionForm.name" maxlength="50" />
        </el-form-item>
        <el-form-item label="权限类型" required>
          <el-select v-model="permissionForm.type" style="width: 100%">
            <el-option label="菜单 MENU" value="MENU" />
            <el-option label="接口 API" value="API" />
            <el-option label="按钮 BUTTON" value="BUTTON" />
          </el-select>
        </el-form-item>
        <el-form-item label="父菜单">
          <el-select v-model="permissionForm.parentId" clearable placeholder="无（顶级）" style="width: 100%">
            <el-option v-for="p in parentMenuOptions" :key="p.id" :label="`${p.name} (${p.code})`" :value="p.id" />
          </el-select>
        </el-form-item>
        <template v-if="permissionForm.type === 'MENU'">
          <el-form-item label="路由路径">
            <el-input v-model="permissionForm.routePath" maxlength="200" placeholder="/system/roles" />
          </el-form-item>
          <el-form-item label="组件名">
            <el-input v-model="permissionForm.component" maxlength="200" placeholder="Roles" />
          </el-form-item>
        </template>
        <template v-if="permissionForm.type === 'API'">
          <el-form-item label="接口路径">
            <el-input v-model="permissionForm.apiPath" maxlength="200" placeholder="/api/admin/roles" />
          </el-form-item>
          <el-form-item label="HTTP 方法">
            <el-input v-model="permissionForm.httpMethod" maxlength="10" placeholder="GET / POST / PUT / DELETE" />
          </el-form-item>
        </template>
        <el-form-item label="图标">
          <el-input v-model="permissionForm.icon" maxlength="50" placeholder="仅菜单使用，如 Key" />
        </el-form-item>
        <el-form-item label="排序号">
          <el-input-number v-model="permissionForm.sortNo" :min="0" :max="9999" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="permissionDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="savePermission">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="dialogVisible" :title="`配置权限 - ${current?.name || ''}`" width="760px">
      <div class="dialog-hint">
        保存后会吊销该角色下全部用户的会话，需重新登录才能拿到新权限。
        已选 {{ selectedIds.length }} 项。
      </div>
      <el-tabs v-model="activeTab" class="permission-tabs">
        <el-tab-pane label="菜单权限" name="MENU">
          <el-checkbox-group v-model="selectedIds" class="permission-grid">
            <el-checkbox v-for="p in menuPermissions" :key="p.id" :value="p.id" class="permission-item">
              <span class="perm-name">{{ p.name }}</span>
              <span class="perm-code">{{ p.code }}</span>
              <span class="perm-path">{{ p.routePath }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </el-tab-pane>
        <el-tab-pane label="接口权限" name="API">
          <el-checkbox-group v-model="selectedIds" class="permission-grid">
            <el-checkbox v-for="p in apiPermissions" :key="p.id" :value="p.id" class="permission-item">
              <span class="perm-name">{{ p.name }}</span>
              <span class="perm-code">{{ p.code }}</span>
              <span class="perm-path">{{ p.httpMethod }} {{ p.apiPath }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </el-tab-pane>
        <el-tab-pane label="按钮权限" name="BUTTON">
          <el-checkbox-group v-model="selectedIds" class="permission-grid">
            <el-checkbox v-for="p in buttonPermissions" :key="p.id" :value="p.id" class="permission-item">
              <span class="perm-name">{{ p.name }}</span>
              <span class="perm-code">{{ p.code }}</span>
            </el-checkbox>
          </el-checkbox-group>
        </el-tab-pane>
      </el-tabs>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="savePermissions">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatApiError } from '../api/http';
import {
  assignRolePermissions,
  createPermission,
  createRole,
  deletePermission,
  deleteRole,
  getRolePermissionIds,
  listPermissions,
  listRoles,
  updatePermission,
  updateRole
} from '../api/admin';

const loading = ref(false);
const permissionLoading = ref(false);
const saving = ref(false);
const rows = ref([]);
const permissions = ref([]);
const current = ref(null);
const dialogVisible = ref(false);
const activeTab = ref('MENU');
const selectedIds = ref([]);

const roleDialogVisible = ref(false);
const roleEditing = ref(false);
const editingRoleId = ref(null);
const roleForm = reactive({ code: '', name: '', description: '' });

const permissionDialogVisible = ref(false);
const permissionEditing = ref(false);
const editingPermissionId = ref(null);
const permissionForm = reactive({
  code: '',
  name: '',
  type: 'API',
  parentId: null,
  routePath: '',
  component: '',
  apiPath: '',
  httpMethod: '',
  icon: '',
  sortNo: 0
});
//权限类型
const menuPermissions = computed(() => permissions.value.filter((p) => p.type === 'MENU'));
const apiPermissions = computed(() => permissions.value.filter((p) => p.type === 'API'));
const buttonPermissions = computed(() => permissions.value.filter((p) => p.type === 'BUTTON'));
//父菜单不能选择自己或子菜单
const parentMenuOptions = computed(() => menuPermissions.value.filter(
  (p) => !permissionEditing.value || p.id !== editingPermissionId.value
));
//权限类型文本
const TYPE_TEXT = { MENU: '菜单', API: '接口', BUTTON: '按钮' };
const TYPE_TAG = { MENU: 'success', API: 'warning', BUTTON: 'info' };
const typeText = (type) => TYPE_TEXT[type] || type || '-';
const typeTag = (type) => TYPE_TAG[type] || 'info';
const permissionTarget = (row) => {
  if (row.type === 'API') {
    return `${row.httpMethod || ''} ${row.apiPath || ''}`.trim() || '-';
  }
  if (row.type === 'MENU') {
    return row.routePath || '-';
  }
  return '-';
};

async function loadRoles() {
  loading.value = true;
  try {
    rows.value = await listRoles();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    loading.value = false;
  }
}

async function loadPermissions() {
  permissionLoading.value = true;
  try {
    permissions.value = await listPermissions();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    permissionLoading.value = false;
  }
}

async function reloadAll() {
  await Promise.all([loadPermissions(), loadRoles()]);
}
//1.打开创建/编辑角色/权限弹窗配置权限
function openCreateRole() {
  roleEditing.value = false;
  editingRoleId.value = null;
  Object.assign(roleForm, { code: '', name: '', description: '' });
  roleDialogVisible.value = true;
}
///2.打开编辑角色弹窗配置权限
function openEditRole(row) {
  roleEditing.value = true;
  editingRoleId.value = row.id;
  Object.assign(roleForm, {
    code: row.code || '',
    name: row.name || '',
    description: row.description || ''
  });
  roleDialogVisible.value = true;
}
///3.保存角色/权限
async function saveRole() {
  const code = roleForm.code.trim();
  const name = roleForm.name.trim();
  if (!code || !name) {
    ElMessage.warning('角色编码和名称不能为空');
    return;
  }
  saving.value = true;
  try {
    const payload = { code, name, description: roleForm.description.trim() };
    if (roleEditing.value) {
      await updateRole(editingRoleId.value, payload);
      ElMessage.success('角色已更新');
    } else {
      await createRole(payload);
      ElMessage.success('角色已创建');
    }
    roleDialogVisible.value = false;
    await loadRoles();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}
//4.删除角色/权限
async function doDeleteRole(row) {
  try {
    //确认删除角色弹窗
    await ElMessageBox.confirm(
      `确认删除角色「${row.name}（${row.code}）」吗？该角色下的用户关联与权限配置会一并移除，并需重新登录。`,
      '删除角色',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await deleteRole(row.id);
    ElMessage.success('角色已删除');
    await reloadAll();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  }
}
//5.打开创建/编辑权限弹窗
function openCreatePermission() {
  permissionEditing.value = false;
  editingPermissionId.value = null;
  Object.assign(permissionForm, {
    code: '',
    name: '',
    type: 'API',
    parentId: null,
    routePath: '',
    component: '',
    apiPath: '',
    httpMethod: 'GET',
    icon: '',
    sortNo: 0
  });
  permissionDialogVisible.value = true;
}
//6.打开编辑权限弹窗
function openEditPermission(row) {
  permissionEditing.value = true;
  editingPermissionId.value = row.id;
  Object.assign(permissionForm, {
    code: row.code || '',
    name: row.name || '',
    type: row.type || 'API',
    parentId: row.parentId ?? null,
    routePath: row.routePath || '',
    component: row.component || '',
    apiPath: row.apiPath || '',
    httpMethod: row.httpMethod || '',
    icon: row.icon || '',
    sortNo: row.sortNo ?? 0
  });
  permissionDialogVisible.value = true;
}
//7.保存权限
async function savePermission() {
  const code = permissionForm.code.trim();
  const name = permissionForm.name.trim();
  if (!code || !name) {
    ElMessage.warning('权限编码和名称不能为空');
    return;
  }
  saving.value = true;
  try {
    const payload = {
      code,
      name,
      type: permissionForm.type,
      parentId: permissionForm.parentId || null,
      routePath: permissionForm.type === 'MENU' ? permissionForm.routePath.trim() : '',
      component: permissionForm.type === 'MENU' ? permissionForm.component.trim() : '',
      apiPath: permissionForm.type === 'API' ? permissionForm.apiPath.trim() : '',
      httpMethod: permissionForm.type === 'API' ? permissionForm.httpMethod.trim() : '',
      icon: permissionForm.icon.trim(),
      sortNo: Number(permissionForm.sortNo) || 0
    };
    if (permissionEditing.value) {
      await updatePermission(editingPermissionId.value, payload);
      ElMessage.success('权限已更新');
    } else {
      await createPermission(payload);
      ElMessage.success('权限已创建');
    }
    permissionDialogVisible.value = false;
    await loadPermissions();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}
//8.删除权限
async function doDeletePermission(row) {
  try {
    await ElMessageBox.confirm(
      `确认删除权限「${row.name}（${row.code}）」吗？持有该权限的角色会失去授权，相关用户需重新登录。`,
      '删除权限',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  try {
    await deletePermission(row.id);
    ElMessage.success('权限已删除');
    await loadPermissions();
  } catch (e) {
    ElMessage.error(formatApiError(e));
  }
}
//9.打开配置权限弹窗
async function openPermissions(role) {
  current.value = role;
  activeTab.value = 'MENU';
  try {
    selectedIds.value = await getRolePermissionIds(role.id);
    dialogVisible.value = true;
  } catch (e) {
    ElMessage.error(formatApiError(e));
  }
}
//10.保存配置权限
async function savePermissions() {
  saving.value = true;
  try {
    await assignRolePermissions(current.value.id, selectedIds.value);
    ElMessage.success('权限已更新，受影响用户需重新登录');
    dialogVisible.value = false;
  } catch (e) {
    ElMessage.error(formatApiError(e));
  } finally {
    saving.value = false;
  }
}
//11.页面加载时初始化数据
onMounted(reloadAll);
</script>

<style scoped>
.roles-page { max-width: 1300px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; margin-bottom: 16px; }
.page-title { margin: 0; font-size: 20px; font-weight: 600; color: #1f2d3d; }
.page-subtitle { margin: 4px 0 0; font-size: 13px; color: #8a97a6; }
.header-actions { display: flex; gap: 8px; }
.content-card { border: 1px solid #e9edf3; border-radius: 8px; }
.permission-card { margin-top: 16px; }
.card-header { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.card-title { font-size: 15px; font-weight: 600; color: #1f2d3d; }
.card-subtitle { margin-left: 10px; font-size: 12px; color: #8a97a6; }
.form-hint { margin-top: 4px; font-size: 12px; color: #909399; }
.dialog-hint { margin-bottom: 12px; padding: 8px 12px; background: #fdf6ec; border-radius: 4px; font-size: 12px; color: #e6a23c; }
.permission-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px 16px; max-height: 440px; overflow-y: auto; }
.permission-item { display: flex !important; align-items: center; gap: 6px; margin-right: 0 !important; }
.perm-name { font-size: 13px; color: #303133; }
.perm-code { font-size: 11px; color: #909399; }
.perm-path { font-size: 11px; color: #c0c4cc; }
</style>
