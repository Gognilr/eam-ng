import vue from "@vitejs/plugin-vue";
import { defineConfig } from "vitest/config";
import packageMetadata from "./package.json" with { type: "json" };
const packageVersion = packageMetadata.version;

const sourceDirectory = decodeURIComponent(new URL("./src", import.meta.url).pathname).replace(
  /^\/([A-Za-z]:\/)/,
  "$1",
);

export default defineConfig({
  define: { __APP_VERSION__: JSON.stringify(packageVersion) },
  plugins: [vue()],
  resolve: {
    alias: {
      "@": sourceDirectory,
    },
  },
  server: {
    host: "127.0.0.1",
    proxy: {
      "/api": { target: "http://127.0.0.1:8080", changeOrigin: false },
    },
  },
  preview: { host: "127.0.0.1" },
  test: {
    environment: "jsdom",
    include: ["tests/**/*.spec.ts"],
  },
});
