import { createApp } from "vue";
import App from "./App.vue";
import router from "./router";
import { createPinia } from "pinia";
import "element-plus/es/components/message/style/css";
import "element-plus/es/components/message-box/style/css";
import { installMonitoring } from "./monitoring";
import "./styles/main.css";
import "./platform/platform.css";

const app = createApp(App);
installMonitoring(app);
app.use(createPinia());
app.use(router);
app.mount("#app");
