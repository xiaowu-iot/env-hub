/**
 * 解析后端 JSON，把 ID 字段统一成字符串。
 *
 * 后端对超过 2^53 的 long 输出字符串、小的输出数字，同一个字段在不同记录里类型可能不同，
 * 下拉框、Map 键、=== 比较都会出问题。这里在解析时按字段名规整：`id`、`xxxId`、`xxxIds`。
 * 协议里的数值型编号（消息 ID 之类）不是档案 ID，排除在外。
 */
const ID_KEY = /^(id|.+Id)$/
const IDS_KEY = /^.+Ids$/
const NUMERIC_ID_KEYS = new Set(['messageId', 'requestMessageId', 'replyMessageId', 'mediaId', 'lensId'])

function normalize(this: unknown, key: string, value: unknown): unknown {
  if (NUMERIC_ID_KEYS.has(key)) return value
  if (typeof value === 'number' && ID_KEY.test(key)) return String(value)
  if (Array.isArray(value) && IDS_KEY.test(key)) {
    return value.map((v: unknown) => (typeof v === 'number' ? String(v) : v))
  }
  return value
}

export function parseJson(text: string): unknown {
  return JSON.parse(text, normalize)
}
