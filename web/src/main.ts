import "@fontsource/noto-sans-sc/chinese-simplified-400.css";
import "@fontsource/noto-sans-sc/chinese-simplified-700.css";
import "@fontsource/noto-sans-sc/latin-400.css";
import "@fontsource/noto-serif-sc/chinese-simplified-700.css";
import "@fontsource/noto-serif-sc/latin-700.css";
import "@fontsource/ibm-plex-mono/latin-400.css";
import "@fontsource/ibm-plex-mono/latin-700.css";
import "element-plus/dist/index.css";
import "@/styles/tokens.css";
import { VueQueryPlugin, QueryClient } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { createApp } from "vue";
import { createPinia } from "pinia";
import App from "@/app/App.vue";
import { registerAuthDirective } from "@/app/directives/auth";
import { router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";

const pinia = createPinia();
const queryClient = new QueryClient({
  defaultOptions: {
    queries: { retry: 0, staleTime: 10_000, refetchOnWindowFocus: false },
  },
});

const app = createApp(App);
app.use(pinia);
app.use(router);
app.use(ElementPlus);
app.use(VueQueryPlugin, { queryClient });
registerAuthDirective(app);
window.addEventListener("eam:unauthorized", () => {
  const auth = useAuthStore(pinia);
  const currentRoute = router.currentRoute.value;
  auth.clear();
  if (currentRoute.name !== "login") {
    void router.replace({ name: "login", query: { redirect: currentRoute.fullPath } });
  }
});
app.mount("#app");
