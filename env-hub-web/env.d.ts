/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 开发时代理的后端地址 */
  readonly VITE_BACKEND?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
