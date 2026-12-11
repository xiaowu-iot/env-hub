import type { CrcResult, FrameBuildRequest, FrameBuildResult, ParseResult, Sm4Result } from '@/types/tools'
import { http } from './http'

/** 报文工具。密钥、密码只用于本次计算，后端不记日志 */
export const toolApi = {
  parse: (frame: string, key?: string) =>
    http.post<ParseResult>('/tools/parse', { frame, key: key || undefined }),
  frame: (req: FrameBuildRequest) => http.post<FrameBuildResult>('/tools/frame', req),
  crc: (text: string) => http.post<CrcResult>('/tools/crc', { text }),
  sm4Encrypt: (key: string, plaintext: string) =>
    http.post<Sm4Result>('/tools/sm4/encrypt', { key, plaintext }),
  sm4Decrypt: (key: string, ciphertext: string) =>
    http.post<Sm4Result>('/tools/sm4/decrypt', { key, ciphertext }),
}
