import axios, { type AxiosError, type AxiosRequestConfig, type AxiosResponse } from 'axios'
import { ElMessage } from 'element-plus'
import type { ApiResult } from '@/types/common'
import { parseJson } from '@/utils/json'
import { backendUrl, toQueryString } from '@/utils/url'
import { tokenHolder } from './token'
import { currentLocale, t } from '@/locales'

/** 业务错误：后端返回 code != 0，或网络 / HTTP 错误 */
export class ApiError extends Error {
  constructor(
    readonly code: number,
    message: string,
    readonly status?: number,
  ) {
    super(message)
    this.name = 'ApiError'
  }
}

export interface RequestOptions extends AxiosRequestConfig {
  /** 出错时不弹提示（调用方自己处理） */
  silent?: boolean
  /** 内部用：已经刷新过令牌重试过一次 */
  _retried?: boolean
}

const UNAUTHORIZED = 401
/** AI 模块关闭时 /api/v1/ai/** 统一返回这个码（HTTP 503） */
export const AI_DISABLED = 50001
/** AI 未启用的提示（按当前语言翻译，所以是函数） */
export const aiDisabledMessage = () => t('common.error.aiDisabled')

const instance = axios.create({
  baseURL: backendUrl('/api/v1'),
  timeout: 30_000,
  // ID 字段统一转字符串，见 utils/json.ts
  transformResponse: [(data: unknown) => (typeof data === 'string' && data ? safeParse(data) : data)],
  paramsSerializer: { serialize: (params: Record<string, unknown>) => toQueryString(params) },
})

function safeParse(text: string): unknown {
  try {
    return parseJson(text)
  } catch {
    return text
  }
}

instance.interceptors.request.use((config) => {
  // 后端按它返回对应语言的错误信息
  config.headers.set('Accept-Language', currentLocale())
  const token = tokenHolder.accessToken()
  if (token && !config.headers.has('Authorization')) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

/** 判断响应是否为「访问令牌过期 / 无效」：登录、刷新接口本身的 401 不算 */
function isTokenExpired(error: AxiosError<ApiResult<unknown>>): boolean {
  const url = error.config?.url ?? ''
  return (
    error.response?.status === UNAUTHORIZED &&
    error.response.data?.code === UNAUTHORIZED &&
    !url.includes('/auth/login') &&
    !url.includes('/auth/refresh')
  )
}

function toApiError(error: unknown): ApiError {
  if (error instanceof ApiError) return error
  if (axios.isAxiosError<ApiResult<unknown>>(error)) {
    const body = error.response?.data
    if (body && typeof body === 'object' && typeof body.code === 'number') {
      const message =
        body.code === AI_DISABLED ? aiDisabledMessage() : body.message || t('common.error.requestFailed')
      return new ApiError(body.code, message, error.response?.status)
    }
    if (error.code === 'ECONNABORTED') return new ApiError(-1, t('common.error.timeout'))
    if (!error.response) return new ApiError(-1, t('common.error.network'))
    return new ApiError(
      error.response.status,
      t('common.error.httpStatus', { status: error.response.status }),
      error.response.status,
    )
  }
  return new ApiError(-1, error instanceof Error ? error.message : String(error))
}

async function send<T>(config: RequestOptions): Promise<AxiosResponse<T>> {
  try {
    return await instance.request<T>(config)
  } catch (e) {
    if (axios.isAxiosError<ApiResult<unknown>>(e) && isTokenExpired(e) && !config._retried) {
      // 访问令牌过期：刷新一次（并发请求共用同一次刷新）后重试
      const refreshed = await tokenHolder.refresh()
      if (refreshed) {
        const headers = { ...(config.headers ?? {}) } as Record<string, string>
        delete headers.Authorization
        return send<T>({ ...config, headers, _retried: true })
      }
      tokenHolder.expired()
    }
    throw e
  }
}

/** 发请求并解包 `{code, message, data}`，返回 data */
export async function request<T>(config: RequestOptions): Promise<T> {
  try {
    const resp = await send<ApiResult<T>>(config)
    const body = resp.data
    if (body.code !== 0) throw new ApiError(body.code, body.message, resp.status)
    return body.data as T
  } catch (e) {
    const err = toApiError(e)
    if (!config.silent && err.code !== UNAUTHORIZED) ElMessage.error(err.message)
    throw err
  }
}

export const http = {
  get: <T>(url: string, params?: object, options?: RequestOptions) =>
    request<T>({ ...options, method: 'GET', url, params }),
  post: <T = void>(url: string, data?: unknown, options?: RequestOptions) =>
    request<T>({ ...options, method: 'POST', url, data }),
  put: <T = void>(url: string, data?: unknown, options?: RequestOptions) =>
    request<T>({ ...options, method: 'PUT', url, data }),
  delete: <T = void>(url: string, options?: RequestOptions) =>
    request<T>({ ...options, method: 'DELETE', url }),
  /** multipart 上传，字段名默认 file */
  upload: <T>(url: string, file: File, params?: object, field = 'file') => {
    const form = new FormData()
    form.append(field, file)
    return request<T>({ method: 'POST', url, data: form, params, timeout: 120_000 })
  },
}

/** 带令牌下载二进制（导出、附件、照片）。失败时把后端 JSON 错误读出来 */
export async function fetchBlob(url: string, params?: object): Promise<{ blob: Blob; fileName?: string }> {
  try {
    const resp = await send<Blob>({ method: 'GET', url, params, responseType: 'blob', timeout: 300_000 })
    return {
      blob: resp.data,
      fileName: fileNameOf(resp.headers['content-disposition'] as string | undefined),
    }
  } catch (e) {
    if (axios.isAxiosError(e) && e.response?.data instanceof Blob) {
      try {
        const body = JSON.parse(await e.response.data.text()) as ApiResult<unknown>
        throw new ApiError(body.code, body.message, e.response.status)
      } catch (inner) {
        if (inner instanceof ApiError) throw inner
      }
    }
    throw toApiError(e)
  }
}

function fileNameOf(disposition?: string): string | undefined {
  if (!disposition) return undefined
  const star = /filename\*=UTF-8''([^;]+)/i.exec(disposition)
  if (star?.[1]) return decodeURIComponent(star[1])
  const plain = /filename="?([^";]+)"?/i.exec(disposition)
  return plain?.[1]
}

/** 下载并保存为文件 */
export async function downloadFile(url: string, params?: object, fallbackName = 'download'): Promise<void> {
  try {
    const { blob, fileName } = await fetchBlob(url, params)
    const href = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = href
    a.download = fileName ?? fallbackName
    a.click()
    setTimeout(() => URL.revokeObjectURL(href), 10_000)
  } catch (e) {
    ElMessage.error(toApiError(e).message)
    throw e
  }
}
