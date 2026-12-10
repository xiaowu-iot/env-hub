// 多语言检查：npm run i18n:check [-- --keys-only]
// 1. locales/zh-CN 和 locales/en-US 每个模块文件的键必须一一对应
// 2. 英文文案里不能有中文
// 3. src 下（locales 除外）代码里不能有漏翻的中文；注释不算，确实要保留的行末尾加 `i18n-ignore`
import { readdirSync, readFileSync, statSync } from 'node:fs'
import { join, relative } from 'node:path'
import { pathToFileURL } from 'node:url'

const root = new URL('..', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1')
const src = join(root, 'src')
const localesDir = join(src, 'locales')
const keysOnly = process.argv.includes('--keys-only')
const CJK = /[㐀-鿿＀-￯　-〿]/
const problems = []

function flatten(obj, prefix = '', out = {}) {
  for (const [k, v] of Object.entries(obj)) {
    const key = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === 'object' && !Array.isArray(v)) flatten(v, key, out)
    else out[key] = v
  }
  return out
}

async function load(lang) {
  const dir = join(localesDir, lang)
  const result = {}
  for (const f of readdirSync(dir).filter((f) => f.endsWith('.ts'))) {
    const mod = await import(pathToFileURL(join(dir, f)).href)
    result[f.replace(/\.ts$/, '')] = flatten(mod.default)
  }
  return result
}

const zh = await load('zh-CN')
const en = await load('en-US')
for (const name of new Set([...Object.keys(zh), ...Object.keys(en)])) {
  if (!zh[name]) problems.push(`locales/zh-CN/${name}.ts 不存在（en-US 有）`)
  if (!en[name]) problems.push(`locales/en-US/${name}.ts 不存在（zh-CN 有）`)
  if (!zh[name] || !en[name]) continue
  for (const k of Object.keys(zh[name])) if (!(k in en[name])) problems.push(`en-US 缺 ${name}.${k}`)
  for (const k of Object.keys(en[name])) if (!(k in zh[name])) problems.push(`zh-CN 缺 ${name}.${k}`)
  for (const [k, v] of Object.entries(en[name]))
    if (typeof v === 'string' && CJK.test(v)) problems.push(`en-US ${name}.${k} 里有中文：${v}`)
}

function walk(dir, out = []) {
  for (const f of readdirSync(dir)) {
    const p = join(dir, f)
    if (statSync(p).isDirectory()) {
      if (p !== localesDir) walk(p, out)
    } else if (/\.(vue|ts)$/.test(f) && !f.endsWith('.d.ts')) out.push(p)
  }
  return out
}

/** 去掉注释：块注释（含跨行）、行注释（前面是空白或行首，避开字符串里的 http://）、HTML 注释 */
function codeLines(text) {
  const stripped = text
    .replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/<!--[\s\S]*?-->/g, (m) => m.replace(/[^\n]/g, ' '))
  return stripped.split('\n').map((l) => l.replace(/(^|\s)\/\/.*$/, '$1'))
}

if (!keysOnly) {
  for (const file of walk(src)) {
    const raw = readFileSync(file, 'utf8').split('\n')
    codeLines(readFileSync(file, 'utf8')).forEach((line, i) => {
      if (CJK.test(line) && !raw[i].includes('i18n-ignore'))
        problems.push(`${relative(root, file).replace(/\\/g, '/')}:${i + 1} 未翻译：${raw[i].trim()}`)
    })
  }
}

if (problems.length) {
  console.error(problems.join('\n'))
  console.error(`\n共 ${problems.length} 处问题`)
  process.exit(1)
}
// eslint-disable-next-line no-console
console.log('多语言检查通过')
