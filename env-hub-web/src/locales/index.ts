import { createI18n } from 'vue-i18n'
import dayjs from 'dayjs'
import 'dayjs/locale/zh-cn'
import 'dayjs/locale/en'
import { storage } from '@/utils/storage'

/**
 * 多语言。文案按模块分文件放在 `locales/<语言>/<模块>.ts`，每个文件 `export default { ... }`，
 * 文件名就是命名空间：`locales/zh-CN/menu.ts` 里的 `group.ledger` 用 `t('menu.group.ledger')` 取。
 * 新增模块只要在两个语言目录下各加一个同名文件，这里自动收集，不用改别的地方。
 *
 * - 组件里：`const { t } = useI18n()`，模板里直接 `t('…')`（或 `$t`）。
 * - 普通 TS 模块（字典、工具函数）里：`import { t } from '@/locales'`；常量表不要在模块加载时就翻译，
 *   存键名或写成函数，用的时候再取，否则切换语言不会变。
 * - `npm run i18n:check` 检查两种语言的键是否一致、代码里还有没有漏翻的中文。
 */
export const LOCALES = [
  { value: 'zh-CN', label: '简体中文' },
  { value: 'en-US', label: 'English' },
] as const

export type AppLocale = (typeof LOCALES)[number]['value']

/** 文案树：叶子是字符串 */
interface Dict {
  [key: string]: string | Dict
}

const files = import.meta.glob<{ default: Dict }>('./*/*.ts', { eager: true })
const messages: Record<AppLocale, Dict> = { 'zh-CN': {}, 'en-US': {} }
for (const [path, mod] of Object.entries(files)) {
  const [, lang, name] = path.match(/^\.\/([^/]+)\/([^/]+)\.ts$/) ?? []
  if (!lang || !name) continue
  if (lang in messages) messages[lang as AppLocale][name] = mod.default
}

const STORAGE_KEY = 'eh.locale'

function initialLocale(): AppLocale {
  const saved = storage.get<string | null>(STORAGE_KEY, null)
  if (saved && LOCALES.some((l) => l.value === saved)) return saved as AppLocale
  return navigator.language.toLowerCase().startsWith('zh') ? 'zh-CN' : 'en-US'
}

export const i18n = createI18n({
  legacy: false,
  globalInjection: true,
  locale: initialLocale(),
  fallbackLocale: 'en-US',
  messages,
  // 缺键时在开发环境提示，生产环境安静地显示键名
  missingWarn: import.meta.env.DEV,
  fallbackWarn: false,
})

export const t = i18n.global.t

export function currentLocale(): AppLocale {
  return i18n.global.locale.value as AppLocale
}

const DAYJS_LOCALE: Record<AppLocale, string> = { 'zh-CN': 'zh-cn', 'en-US': 'en' }

function apply(locale: AppLocale): void {
  i18n.global.locale.value = locale
  dayjs.locale(DAYJS_LOCALE[locale])
  document.documentElement.lang = locale
}

export function setLocale(locale: AppLocale): void {
  storage.set(STORAGE_KEY, locale)
  apply(locale)
}

apply(currentLocale())
