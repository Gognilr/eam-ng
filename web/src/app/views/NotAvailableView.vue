<template>
  <main class="not-available">
    <p class="eyebrow">
      页面不可用
    </p>
    <h1 class="page-heading">
      功能未启用或页面不存在
    </h1>
    <p class="page-note">
      请从当前账号可见的菜单进入功能。
    </p>
    <router-link to="/">
      返回工作区
    </router-link>
  </main>
</template>

<style scoped>
.not-available {
  max-width: 720px;
  margin: 64px auto;
  padding: 32px;
}

.eyebrow {
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 12px;
  letter-spacing: 0.08em;
}
</style>
