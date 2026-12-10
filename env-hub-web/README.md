简体中文 | [English](README.en.md)

# env-hub-web

env-hub 的管理后台前端，前后端分离：开发时独立运行，发布时由后端 `-Pweb` 打进 jar（单个 jar 开箱即用）。

技术栈：Vite + Vue 3（`<script setup>`）+ TypeScript（strict）+ Element Plus + Pinia + Vue Router + vue-i18n；图表 ECharts（按需引入）；地图 Leaflet。

## 开发

需要 Node.js 22.12+，依赖从官方源 registry.npmjs.org 安装。

```bash
npm install
npm run dev          # http://localhost:5173
```

开发服务器把 `/api`、`/ws`、`/open`、`/mcp` 代理到 `http://localhost:8087`。后端地址不同时用环境变量覆盖：

```bash
VITE_BACKEND=http://192.168.1.10:8087 npm run dev
```

后端第一次启动会生成 admin 的随机密码，写在数据目录的 `initial-admin-password.txt` 里（改密码后自动删除）；也可以启动时指定 `--eh.platform.security.bootstrap-admin-password=...`。

## 构建与检查

```bash
npm run lint         # ESLint + Prettier 检查
npm run type-check   # vue-tsc 类型检查
npm run i18n:check   # 中英文键一一对应、代码里没有漏翻的中文
npm run build        # 类型检查 + 打包到 dist/
npm run preview      # 本地预览打包结果（同样走代理）
```

打进后端：先 `npm run build`，再在仓库根目录 `mvn -B verify -Pweb`，`dist/` 会被复制到 jar 的 `static/`。

## 路由和部署路径

- 打包用相对 base（`./`），**所有页面都是一级路由**（`/realtime`、`/daus`、`/open-tokens`……），参数走查询串或单段路径参数。
  这样资源、接口、WebSocket 都能基于当前地址拼（`src/utils/url.ts`），挂在反向代理的子路径下也不用改代码。
- 路由是 history 模式，刷新页面由后端的单页回退返回 `index.html`。
- 菜单按详细设计的页面清单排好，还没实现的页面先用占位页（`views/common/PlaceholderView.vue`）。

## 目录

```
src/
  api/            接口层，一个模块一个文件；http.ts 统一解包 {code,message,data}、401 自动刷新令牌（并发只刷新一次）
  types/          接口类型（ID 一律 string，见 utils/json.ts）
  stores/         Pinia：登录态与权限、标签页、主题、公共设置、组织树
  router/         路由表和菜单（menu.ts，按权限点过滤）
  layouts/        后台框架：侧边菜单、顶栏（语言、主题、全屏）、标签页（keep-alive 按路由名缓存）
  composables/    可复用逻辑：useTable（分页查询）、useFormDialog（新增 / 编辑弹窗）、useInterval、usePermission……
  components/     通用组件：组织选择、分页、统计卡片、图表
  locales/        中英文文案，一个模块一个文件
  views/<模块>/   页面
```

## 几个约定

- **ID**：后端超过 2^53 的 long 输出字符串、小的输出数字。解析响应时把 `id`、`xxxId`、`xxxIds` 统一成字符串（`utils/json.ts`）。
- **权限**：菜单按 `/api/v1/auth/me` 返回的权限点过滤；按钮用 `v-permission="'dau:manage'"` 或 `can(...)`。超级管理员拥有全部权限。
- **多语言**：界面文案全部走 i18n，代码里不写中文（注释除外）；新增文案中英文一起加，`npm run i18n:check` 检查。
- 模板里不要写带 `//` 的静态属性（如 `placeholder="tcp://..."`），vue-tsc 生成代码时会把它当注释开头导致类型检查错乱，改成绑定常量。
