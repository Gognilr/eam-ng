import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { currentUser, type CurrentUser } from "@/api/auth";
import { logout as logoutRequest } from "@/api/auth";
import { hasPermission } from "@/utils/permissions";
import { clearRecentActions } from "@/api/recent-actions";

export const useAuthStore = defineStore("auth", () => {
  const user = ref<CurrentUser | null>(null);
  const isAuthenticated = computed(() => user.value !== null);

  function setUser(value: CurrentUser): void {
    user.value = value;
  }

  async function loadCurrentUser(): Promise<CurrentUser> {
    const value = await currentUser();
    user.value = value;
    return value;
  }

  function can(permission: string): boolean {
    return hasPermission(user.value?.permissions, permission);
  }

  async function signOut(): Promise<void> {
    try {
      await logoutRequest();
    } finally {
      user.value = null;
      clearRecentActions();
    }
  }

  function clear(): void {
    user.value = null;
    clearRecentActions();
  }

  return { user, isAuthenticated, setUser, loadCurrentUser, can, signOut, clear };
});
