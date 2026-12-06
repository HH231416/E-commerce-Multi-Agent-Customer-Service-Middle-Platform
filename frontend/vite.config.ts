import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";
import Components from "unplugin-vue-components/vite";
import { ElementPlusResolver } from "unplugin-vue-components/resolvers";

// 构建 ID 用于前端版本探测：产物里的 __BUILD_ID__ 与 version.json 比对，
// 不一致说明页面加载的是旧资源，提示用户刷新。
const buildId = Date.now().toString(36);

// Java API 通过同源代理访问；旧原型可显式设置 VITE_PROXY_TARGET 与 VITE_BASE_PATH。
export default defineConfig(() => ({
  base: process.env.VITE_BASE_PATH || "/",
  define: {
    __BUILD_ID__: JSON.stringify(buildId),
  },
  plugins: [
    vue(),
    Components({ resolvers: [ElementPlusResolver()], dts: false }),
    {
      name: "emit-version-file",
      apply: "build",
      generateBundle() {
        this.emitFile({
          type: "asset",
          fileName: "version.json",
          source: JSON.stringify({ buildId }),
        });
      },
    },
  ],
  server: {
    port: 5173,
    proxy: {
      "/api": {
        target: process.env.VITE_PROXY_TARGET || "http://127.0.0.1:8080",
        // 保留原始 Host：后端 Cookie 鉴权会用 Origin 与 Host 做同源校验，
        // 改写 Host 会让本地开发被判定为跨站请求。
        changeOrigin: false,
      },
    },
  },
  preview: {
    port: 4173,
    proxy: {
      "/api": {
        target: process.env.VITE_PROXY_TARGET || "http://127.0.0.1:8080",
        changeOrigin: false,
      },
    },
  },
  build: {
    outDir: "dist",
    emptyOutDir: true,
    // 目标基线：现代常青浏览器；低于该基线不做降级承诺
    target: "es2020",
    cssTarget: "safari16",
  },
}));
