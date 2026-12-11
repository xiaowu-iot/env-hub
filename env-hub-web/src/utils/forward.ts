import { t } from '@/locales'
import type {
  ForwardDataType,
  ForwardLinkStatus,
  ForwardOutboxStatus,
  ForwardTarget,
  ForwardTargetForm,
} from '@/types/forward'

type Tag = 'primary' | 'success' | 'warning' | 'danger' | 'info'

export const FORWARD_DATA_TYPES: ForwardDataType[] = ['RTD', 'MINUTE', 'HOUR', 'DAY', 'OTHER']

/** 数据类型对应的 CN，表格里一并显示 */
export const DATA_TYPE_CN: Record<ForwardDataType, string> = {
  RTD: '2011',
  MINUTE: '2051',
  HOUR: '2061',
  DAY: '2031',
  OTHER: '',
}

const LINK_TAG: Record<ForwardLinkStatus, Tag> = {
  CONNECTED: 'success',
  CONNECTING: 'warning',
  DOWN: 'danger',
  DISABLED: 'info',
}

export function linkStatusOf(s: ForwardLinkStatus | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`forward.linkStatus.${s}`), type: LINK_TAG[s] ?? 'info' }
}

export const LINK_COLOR: Record<ForwardLinkStatus, string> = {
  CONNECTED: '#16a34a',
  CONNECTING: '#f59e0b',
  DOWN: '#dc2626',
  DISABLED: '#9ca3af',
}

export const OUTBOX_STATUSES: ForwardOutboxStatus[] = ['PENDING', 'FAILED', 'DEAD', 'SENT', 'ACKED']

const OUTBOX_TAG: Record<ForwardOutboxStatus, Tag> = {
  PENDING: 'warning',
  SENT: 'primary',
  ACKED: 'success',
  FAILED: 'danger',
  DEAD: 'danger',
}

export function outboxStatusOf(s: ForwardOutboxStatus | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`forward.outboxStatus.${s}`), type: OUTBOX_TAG[s] ?? 'info' }
}

export const dataTypeName = (d: ForwardDataType | string | null | undefined) =>
  d ? t(`forward.dataType.${d}`) : '—'

/**
 * 心跳间隔缺省值，和后端一致：重组成 2017 的为 0（2017 没有 9015，大于 0 时长时间没有数据往来会被当成空闲断开重连），
 * 其余 60 秒
 */
export const defaultHeartbeat = (mode: string, version: string | null | undefined): number =>
  mode === 'REBUILD' && version === '2017' ? 0 : 60

/** 新增上级平台的缺省值 */
export const defaultTargetForm = (): ForwardTargetForm => ({
  name: '',
  host: '',
  port: 9001,
  mode: 'REBUILD',
  targetVersion: '2025',
  encrypt: false,
  dataTypes: ['MINUTE', 'HOUR', 'DAY'],
  waitAck: true,
  heartbeatSec: 60,
  enabled: true,
  linkMode: 'PER_DEVICE',
  ackTimeoutSec: 10,
  resendCount: 2,
  maxAttempts: 10,
  backlogLimit: 100_000,
  remark: '',
})

/** 列表里的上级平台转成表单（编辑、启停共用）；后端没给的项用缺省值 */
export function targetToForm(x: ForwardTarget, enabled = x.enabled): ForwardTargetForm {
  const d = defaultTargetForm()
  return {
    name: x.name,
    host: x.host,
    port: x.port,
    mode: x.mode,
    // 原样透传是 AUTO（跟随设备），表单里切回重组时默认 2025
    targetVersion: !x.targetVersion || x.targetVersion === 'AUTO' ? d.targetVersion : x.targetVersion,
    encrypt: x.encrypt,
    dataTypes: [...(x.dataTypes ?? [])],
    waitAck: x.waitAck,
    heartbeatSec: x.heartbeatSec ?? d.heartbeatSec,
    enabled,
    linkMode: x.linkMode ?? d.linkMode,
    ackTimeoutSec: x.ackTimeoutSec ?? d.ackTimeoutSec,
    resendCount: x.resendCount ?? d.resendCount,
    maxAttempts: x.maxAttempts ?? d.maxAttempts,
    backlogLimit: x.backlogLimit ?? d.backlogLimit,
    remark: x.remark ?? '',
  }
}

/** 提交前整理：原样透传的版本固定 AUTO、不加密；只有 2025 目标能加密 */
export function normalizeTargetForm(f: ForwardTargetForm): ForwardTargetForm {
  const raw = f.mode === 'RAW'
  const version = raw ? 'AUTO' : f.targetVersion === 'AUTO' ? '2025' : f.targetVersion
  return {
    ...f,
    host: f.host.trim(),
    targetVersion: version,
    encrypt: !raw && version === '2025' && f.encrypt,
  }
}
