<template>
  <div class="login-wrap">
    <div class="decor decor-one"></div>
    <div class="decor decor-two"></div>

    <el-card class="login-card" shadow="never">
      <div class="brand">
        <div class="brand-icon"><el-icon><Tools /></el-icon></div>
        <div>
          <h1>校园快修服务助手</h1>
          <p>创建学生账号 · 开始报修</p>
        </div>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="doRegister"
      >
        <el-form-item prop="username">
          <el-input v-model.trim="form.username" size="large" placeholder="请输入用户名（4~50 位）" clearable>
            <template #prefix><el-icon><User /></el-icon></template>
          </el-input>
        </el-form-item>
        <el-form-item prop="studentNo">
          <el-input v-model.trim="form.studentNo" size="large" placeholder="请输入学号" clearable>
            <template #prefix><el-icon><Tickets /></el-icon></template>
          </el-input>
        </el-form-item>
        <el-form-item prop="realName">
          <el-input v-model.trim="form.realName" size="large" placeholder="请输入真实姓名（仅中文）" clearable>
            <template #prefix><el-icon><EditPen /></el-icon></template>
          </el-input>
        </el-form-item>
        <el-form-item prop="password">
          <el-input v-model="form.password" size="large" type="password" placeholder="请输入密码（6~32 位）" show-password>
            <template #prefix><el-icon><Key /></el-icon></template>
          </el-input>
        </el-form-item>
        <el-form-item prop="confirmPassword">
          <el-input v-model="form.confirmPassword" size="large" type="password" placeholder="请再次输入密码" show-password
                    @keyup.enter="doRegister">
            <template #prefix><el-icon><Lock /></el-icon></template>
          </el-input>
        </el-form-item>
        <el-form-item prop="captchaCode">
          <div class="captcha-row">
            <el-input
              v-model.trim="form.captchaCode"
              size="large"
              maxlength="4"
              placeholder="图形验证码"
              @keyup.enter="doRegister"
            />
            <button class="captcha-button" type="button" title="点击刷新验证码" @click="refreshCaptcha">
              <img v-if="captcha.image" :src="captcha.image" alt="图形验证码" />
              <span v-else>加载中</span>
            </button>
          </div>
        </el-form-item>

        <el-button
          class="submit-button"
          type="primary"
          size="large"
          native-type="submit"
          :loading="submitting"
        >
          注 册
        </el-button>
      </el-form>

      <el-alert
        v-if="errorMsg"
        class="error-alert"
        :title="errorMsg"
        type="error"
        :closable="false"
        show-icon
      />

      <div class="switch-entry">
        已有账号？<router-link class="switch-link" to="/login">返回登录</router-link>
      </div>
      <div class="login-footer">注册即表示同意校园快修服务使用规范</div>
    </el-card>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { EditPen, Key, Lock, Tickets, Tools, User } from '@element-plus/icons-vue';
import { formatApiError } from '../api/http';
import { getCaptcha, register } from '../api/auth';

const router = useRouter();
const formRef = ref(null);
const submitting = ref(false);
const errorMsg = ref('');

const form = reactive({
  username: '',
  studentNo: '',
  realName: '',
  password: '',
  confirmPassword: '',
  captchaId: '',
  captchaCode: ''
});

const captcha = reactive({ image: '', loading: false });

const rules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 4, max: 50, message: '用户名长度需在 4~50 位之间', trigger: 'blur' }
  ],
  studentNo: [
    { required: true, message: '请输入学号', trigger: 'blur' },
    { pattern: /^[0-9A-Za-z]{4,30}$/, message: '学号需为 4~30 位字母或数字', trigger: 'blur' }
  ],
  realName: [
    { required: true, message: '请输入真实姓名', trigger: 'blur' },
    { pattern: /^[\u4e00-\u9fa5·]{2,20}$/, message: '真实姓名需为 2~20 个中文字符', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度需在 6~32 位之间', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'));
        } else {
          callback();
        }
      },
      trigger: 'blur'
    }
  ],
  captchaCode: [{ required: true, message: '请输入图形验证码', trigger: 'blur' }]
};

async function refreshCaptcha() {
  if (captcha.loading) return;
  captcha.loading = true;
  try {
    const result = await getCaptcha();
    captcha.image = result.image;
    form.captchaId = result.captchaId;
    form.captchaCode = '';
  } catch (error) {
    errorMsg.value = `验证码加载失败（${formatApiError(error)}）`;
  } finally {
    captcha.loading = false;
  }
}

async function doRegister() {
  if (submitting.value) return;
  errorMsg.value = '';
  try {
    await formRef.value?.validate();
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await register({
      username: form.username,
      studentNo: form.studentNo,
      realName: form.realName,
      password: form.password,
      confirmPassword: form.confirmPassword,
      captchaId: form.captchaId,
      captchaCode: form.captchaCode
    });
    ElMessage.success(`注册成功，用户名：${form.username}，请登录`);
    router.replace({ path: '/login', query: { username: form.username } });
  } catch (error) {
    errorMsg.value = formatApiError(error);
    await refreshCaptcha();
  } finally {
    submitting.value = false;
  }
}

onMounted(refreshCaptcha);
</script>

<style scoped>
.login-wrap {
  position: relative;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  padding: 24px;
  background:
    radial-gradient(circle at 18% 16%, rgba(126, 190, 255, .34), transparent 28%),
    radial-gradient(circle at 84% 82%, rgba(116, 221, 210, .24), transparent 28%),
    linear-gradient(135deg, #eef7ff 0%, #f7fbff 48%, #edf8f8 100%);
}
.decor { position: absolute; border-radius: 50%; filter: blur(2px); pointer-events: none; }
.decor-one { width: 280px; height: 280px; left: -90px; bottom: -100px; background: rgba(83, 159, 226, .13); }
.decor-two { width: 220px; height: 220px; right: -70px; top: -70px; border: 28px solid rgba(91, 193, 184, .12); }
.login-card {
  position: relative;
  z-index: 1;
  width: 480px;
  max-width: 100%;
  border: 1px solid rgba(255, 255, 255, .86);
  border-radius: 22px;
  background: rgba(255, 255, 255, .93);
  box-shadow: 0 24px 60px rgba(58, 111, 158, .16);
  backdrop-filter: blur(12px);
}
.login-card :deep(.el-card__body) { padding: 30px 34px 24px; }
.brand { display: flex; align-items: center; gap: 13px; margin-bottom: 22px; }
.brand-icon {
  width: 54px; height: 54px; border-radius: 14px; display: grid; place-items: center;
  color: #fff; font-size: 28px; background: linear-gradient(135deg, #4c9be8, #63c5c0);
  box-shadow: 0 8px 18px rgba(76, 155, 232, .28);
}
.brand h1 { margin: 0; color: #24445f; font-size: 26px; letter-spacing: .5px; }
.brand p { margin: 5px 0 0; color: #8a9caf; font-size: 14px; }
:deep(.el-form-item) { margin-bottom: 18px; }
:deep(.el-input__wrapper) { border-radius: 10px; box-shadow: 0 0 0 1px #dbe8f3 inset; }
:deep(.el-input__wrapper.is-focus) { box-shadow: 0 0 0 1px #4c9be8 inset; }
:deep(.el-input--large .el-input__wrapper) { min-height: 46px; font-size: 15px; }
.captcha-row { display: flex; gap: 10px; width: 100%; }
.captcha-row .el-input { flex: 1; }
.captcha-button {
  width: 124px; height: 46px; padding: 0; border: 1px solid #dbe8f3; border-radius: 10px;
  background: #f7fbff; color: #91a1b2; cursor: pointer; overflow: hidden;
}
.captcha-button img { display: block; width: 100%; height: 100%; object-fit: cover; }
.submit-button {
  width: 100%; height: 48px; border: none; border-radius: 11px; font-size: 16px; letter-spacing: 3px;
  background: linear-gradient(90deg, #4d9ee8, #55b9c3); box-shadow: 0 9px 20px rgba(74, 158, 220, .24);
}
.error-alert { margin-top: 14px; border-radius: 9px; }
.switch-entry { margin-top: 18px; text-align: center; color: #70859a; font-size: 13px; }
.switch-link { color: #3d8fda; font-weight: 600; text-decoration: none; }
.switch-link:hover { text-decoration: underline; }
.login-footer { margin-top: 10px; text-align: center; color: #a0adba; font-size: 12px; }
@media (max-width: 640px) {
  .login-card :deep(.el-card__body) { padding: 22px 18px 20px; }
  .brand h1 { font-size: 19px; }
}
</style>
