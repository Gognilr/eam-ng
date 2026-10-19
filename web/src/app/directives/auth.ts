import type { App, Directive } from "vue";
import { useAuthStore } from "@/app/stores/auth";

const authDirective: Directive<HTMLElement, string> = {
  mounted(element, binding) {
    if (!useAuthStore().can(binding.value)) element.remove();
  },
};

export function registerAuthDirective(app: App): void {
  app.directive("auth", authDirective);
}
