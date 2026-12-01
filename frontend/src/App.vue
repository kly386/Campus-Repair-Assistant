<template>
  <el-config-provider :message="messageConfig">
    <router-view />
  </el-config-provider>
</template>

<script setup>
import { ElConfigProvider } from 'element-plus';

// 全局消息提示配置：默认 3 秒偏短，延长到 5 秒并允许手动关闭，错误信息更易读
const messageConfig = {
  duration: 5000,
  showClose: true
};
</script>

<style>
:root {
  --el-color-primary: #4b9be6;
  --el-color-primary-light-3: #75b4ed;
  --el-color-primary-light-5: #9ccbef;
  --el-color-primary-light-7: #c5e1f6;
  --el-color-primary-light-9: #edf7ff;
  --el-border-radius-base: 8px;
}
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}
html, body, #app {
  width: 100%;
  min-height: 100%;
}
body {
  font-family: 'PingFang SC', 'Microsoft YaHei', 'Noto Sans SC', 'Source Han Sans SC', 'Helvetica Neue', Arial, sans-serif;
  color: #304d66;
  background: #f4f9fe;
  -webkit-font-smoothing: antialiased;
}
button, input, textarea { font-family: inherit; }
</style>