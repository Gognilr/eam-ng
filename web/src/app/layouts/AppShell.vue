<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { useRoute, useRouter } from "vue-router";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree, localRegisteredRoute } from "@/app/router";
import PageHelp from "@/modules/knowledge/PageHelp.vue";
import CommandPalette from "@/components/CommandPalette/CommandPalette.vue";
import MaintenanceNoticeBanner from "@/modules/ops/components/MaintenanceNoticeBanner.vue";
import { beginFeedback, clearFeedbackContext } from "@/modules/ops/feedback-context";
import { ref } from "vue";

type AuthMenuItem = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];
const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const queryClient = useQueryClient();
const menus = computed(() =>
  flattenMenuTree(auth.user?.menus).map((menu) => ({
    ...menu,
    safeRoute: localRegisteredRoute(menu.routePath),
  })),
);
let stream: EventSource | undefined;
const preparingFeedback = ref(false);
const paletteOpen = ref(false);
async function openFeedback(): Promise<void> {
  preparingFeedback.value = true;
  try {
    await beginFeedback(route.path);
    await router.push("/ops");
  } finally {
    preparingFeedback.value = false;
  }
}

function isActive(menu: AuthMenuItem & { safeRoute?: string }): boolean {
  return Boolean(menu.safeRoute && route.path.startsWith(menu.safeRoute));
}

async function signOut(): Promise<void> {
  clearFeedbackContext();
  try {
    await auth.signOut();
  } finally {
    await router.replace("/login");
  }
}

onMounted(() => {
  stream = new EventSource("/api/v1/notify/stream");
  const refresh = (): void => {
    void queryClient.invalidateQueries({ queryKey: ["notify", "messages"] });
    void queryClient.invalidateQueries({ queryKey: ["approval", "todo"] });
    void queryClient.invalidateQueries({ queryKey: ["lifecycle", "todos"] });
  };
  stream.addEventListener("notify.message", refresh);
  stream.addEventListener("notify.browser", (event) => {
    refresh();
    if (!("Notification" in window) || Notification.permission !== "granted") return;
    try {
      const data = JSON.parse((event as MessageEvent<string>).data) as {
        payload?: { title?: string; body?: string };
      };
      new Notification(data.payload?.title ?? "设备资产管理系统", {
        body: data.payload?.body ?? "您有一条新通知。",
      });
    } catch {
      // 浏览器通知内容无法解析时仍保留站内消息，不中断 SSE 连接。
    }
  });
  stream.addEventListener("todo.changed", refresh);
});

onBeforeUnmount(() => stream?.close());
</script>

<template>
  <div class="app-shell">
    <aside class="sidebar">
      <router-link
        to="/"
        class="brand"
        aria-label="返回工作台"
      >
        <div
          class="brand-mark"
          aria-hidden="true"
        >
          E
        </div>
        <div>
          <div class="brand-name">
            EAM
          </div>
          <div class="brand-caption">
            设备资产管理
          </div>
        </div>
      </router-link>
      <nav
        class="menu"
        aria-label="主菜单"
      >
        <template
          v-for="menu in menus"
          :key="menu.code"
        >
          <router-link
            v-if="menu.safeRoute"
            :to="menu.safeRoute"
            class="menu-link"
            :class="{ active: isActive(menu) }"
            :style="{ paddingLeft: `${10 + menu.depth * 14}px` }"
          >
            <span
              class="menu-indicator"
              aria-hidden="true"
            />
            <span>{{ menu.name }}</span>
          </router-link>
          <div
            v-else
            class="menu-heading"
            :style="{ paddingLeft: `${10 + menu.depth * 14}px` }"
          >
            {{ menu.name }}
          </div>
        </template>
        <p
          v-if="menus.length === 0"
          class="menu-empty"
        >
          当前账号没有可用菜单
        </p>
      </nav>
      <div class="sidebar-footer">
        本地部署 · 内网访问
      </div>
    </aside>

    <section class="workspace">
      <header class="topbar">
        <div class="topbar-context">
          设备资产管理系统
        </div>
        <div class="account-area">
          <PageHelp v-if="auth.user && !auth.user.mustChangePassword" />
          <el-button
            text
            @click="paletteOpen = true"
          >
            全局搜索 <kbd>Ctrl K</kbd>
          </el-button>
          <el-button
            text
            :loading="preparingFeedback"
            @click="openFeedback"
          >
            问题反馈
          </el-button>
          <span class="account-name">{{ auth.user?.username }}</span>
          <el-button
            text
            @click="signOut"
          >
            退出
          </el-button>
        </div>
      </header>
      <MaintenanceNoticeBanner />
      <main class="page-area">
        <router-view />
      </main>
    </section>
    <CommandPalette
      v-model="paletteOpen"
      :menus="auth.user?.menus ?? []"
    />
  </div>
</template>

<style scoped>
.app-shell {
  display: grid;
  min-height: 100vh;
  grid-template-columns: 224px minmax(0, 1fr);
}

.sidebar {
  display: flex;
  min-height: 100vh;
  flex-direction: column;
  background: var(--c-frame);
  color: #f8f7f3;
}

.brand {
  display: flex;
  color: inherit;
  text-decoration: none;
  min-height: 68px;
  align-items: center;
  gap: 12px;
  padding: 0 18px;
  border-bottom: 1px solid #454641;
}

.brand-mark {
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  border: 1px solid #9a988f;
  color: #f8f7f3;
  font-family: var(--font-mono);
  font-size: 16px;
}

.brand-name {
  font-family: var(--font-mono);
  font-size: 15px;
  letter-spacing: 0.08em;
}

.brand-caption {
  margin-top: 2px;
  color: #c1bfb7;
  font-size: 12px;
}

.menu {
  display: grid;
  gap: 3px;
  padding: 16px 10px;
}

.menu-link {
  display: flex;
  min-height: 40px;
  align-items: center;
  gap: 11px;
  padding: 0 10px;
  border: 1px solid transparent;
  color: #e8e6e0;
  text-decoration: none;
}

.menu-heading {
  padding-top: 12px;
  padding-right: 10px;
  padding-bottom: 5px;
  color: #c1bfb7;
  font-size: 11px;
}

.menu-link:hover {
  background: #2a2b27;
}

.menu-link.active {
  border-color: #565751;
  background: #32332f;
  color: #fff;
}

.menu-indicator {
  width: 7px;
  height: 7px;
  border: 1px solid #b9b7af;
  transform: rotate(45deg);
}

.menu-link.active .menu-indicator {
  background: #e3eaf2;
  border-color: #e3eaf2;
}

.menu-empty {
  padding: 0 10px;
  color: #c1bfb7;
  font-size: 12px;
}

.sidebar-footer {
  margin-top: auto;
  padding: 14px 18px;
  border-top: 1px solid #454641;
  color: #c1bfb7;
  font-size: 11px;
}

.workspace {
  min-width: 0;
}

.topbar {
  display: flex;
  min-height: 56px;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-surface);
}

.topbar-context {
  color: var(--c-text-2);
  font-size: 13px;
}

.account-area {
  display: flex;
  align-items: center;
  gap: 14px;
}

.account-name {
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 12px;
}

kbd {
  margin-left: 5px;
  border: 1px solid var(--c-line);
  padding: 1px 4px;
  color: var(--c-text-2);
  font: 10px var(--font-mono);
}

.page-area {
  padding: 26px 30px 40px;
}

@media (max-width: 760px) {
  .app-shell {
    grid-template-columns: minmax(0, 1fr);
  }

  .sidebar {
    min-width: 0;
    min-height: auto;
  }

  .brand {
    min-height: 56px;
  }

  .menu {
    display: flex;
    min-width: 0;
    max-width: 100%;
    overflow-x: auto;
    padding: 8px;
  }

  .menu-link {
    flex: 0 0 auto;
  }

  .topbar {
    padding: 0 10px;
  }

  .topbar-context,
  .account-name {
    display: none;
  }

  .account-area {
    gap: 4px;
  }

  .sidebar-footer {
    display: none;
  }

  .page-area {
    padding: 20px 14px 30px;
  }
}
</style>
