[简体中文](README.md) | English

# env-hub-web

The admin console of env-hub. Frontend and backend are separate: run it on its own during development; for release the backend packs it into the jar with `-Pweb` (a single jar works out of the box).

Stack: Vite + Vue 3 (`<script setup>`) + TypeScript (strict) + Element Plus + Pinia + Vue Router + vue-i18n; charts with ECharts (on-demand imports); maps with Leaflet.

## Development

Requires Node.js 22.12+. Dependencies come from the official registry registry.npmjs.org.

```bash
npm install
npm run dev          # http://localhost:5173
```

The dev server proxies `/api`, `/ws`, `/open` and `/mcp` to `http://localhost:8087`. Override the backend address with an environment variable:

```bash
VITE_BACKEND=http://192.168.1.10:8087 npm run dev
```

On its first start the backend generates a random admin password and writes it to `initial-admin-password.txt` in the data directory (deleted automatically once the password is changed); you can also set one at startup with `--eh.platform.security.bootstrap-admin-password=...`.

## Build and checks

```bash
npm run lint         # ESLint + Prettier
npm run type-check   # vue-tsc
npm run i18n:check   # Chinese and English keys match, no untranslated Chinese in code
npm run build        # type check + bundle into dist/
npm run preview      # preview the bundle locally (also proxied)
```

To pack it into the backend: `npm run build`, then `mvn -B verify -Pweb` in the repository root; `dist/` is copied into the jar's `static/`.

## Routes and deployment path

- The bundle uses a relative base (`./`) and **every page is a first-level route** (`/realtime`, `/daus`, `/open-tokens`...); parameters go in the query string or a single path segment. Assets, API calls and WebSocket URLs are built from the current address (`src/utils/url.ts`), so it also works under a reverse-proxy sub-path without code changes.
- Routing uses history mode; on refresh the backend's SPA fallback returns `index.html`.
- The menu follows the page list of the design; pages not built yet show a placeholder (`views/common/PlaceholderView.vue`).

## Layout

```
src/
  api/            API layer, one file per module; http.ts unwraps {code,message,data} and refreshes the token on 401 (once for concurrent calls)
  types/          API types (IDs are always strings, see utils/json.ts)
  stores/         Pinia: session and permissions, tabs, theme, public settings, organization tree
  router/         routes and menu (menu.ts, filtered by permission)
  layouts/        admin shell: side menu, top bar (language, theme, full screen), tabs (keep-alive by route name)
  composables/    reusable logic: useTable (paged queries), useFormDialog (create / edit dialogs), useInterval, usePermission...
  components/     shared components: organization picker, pager, stat cards, charts
  locales/        Chinese and English text, one file per module
  views/<module>/ pages
```

## Conventions

- **IDs**: the backend writes longs above 2^53 as strings and small ones as numbers. Responses are normalized so `id`, `xxxId` and `xxxIds` are always strings (`utils/json.ts`).
- **Permissions**: the menu is filtered by the permissions from `/api/v1/auth/me`; buttons use `v-permission="'dau:manage'"` or `can(...)`. Super admins have every permission.
- **i18n**: all UI text goes through i18n and code contains no Chinese (comments excepted); add Chinese and English together and run `npm run i18n:check`.
- Do not write static attributes containing `//` in templates (such as `placeholder="tcp://..."`): vue-tsc treats it as a comment start when generating code and type checking breaks. Bind a constant instead.
