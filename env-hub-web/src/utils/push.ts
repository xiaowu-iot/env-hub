import { t } from '@/locales'
import type { BreakerState, PushOutboxStatus, PushTargetConfig, SiteScope } from '@/types/push'

type Tag = 'primary' | 'success' | 'warning' | 'danger' | 'info'

const BREAKER_TAG: Record<BreakerState, Tag> = { CLOSED: 'success', HALF_OPEN: 'warning', OPEN: 'danger' }

export function breakerOf(s: BreakerState | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`push.breaker.${s}`), type: BREAKER_TAG[s] ?? 'info' }
}

export const PUSH_OUTBOX_STATUSES: PushOutboxStatus[] = ['PENDING', 'FAILED', 'DEAD', 'SENT']

const OUTBOX_TAG: Record<PushOutboxStatus, Tag> = {
  PENDING: 'warning',
  SENT: 'success',
  FAILED: 'danger',
  DEAD: 'danger',
}

export function pushStatusOf(s: PushOutboxStatus | null | undefined): { label: string; type: Tag } {
  if (!s) return { label: '—', type: 'info' }
  return { label: t(`push.outboxStatus.${s}`), type: OUTBOX_TAG[s] ?? 'info' }
}

export const TARGET_TYPE_NAMES: Record<PushTargetConfig['type'], string> = {
  webhook: 'HTTP Webhook',
  mqtt: 'MQTT',
  kafka: 'Kafka',
}

/** 目标地址摘要 */
export function targetAddress(c: PushTargetConfig | null | undefined): string {
  if (!c) return '—'
  if (c.type === 'webhook') return c.url
  if (c.type === 'mqtt') return `${c.brokerUrl} · ${c.topicTemplate ?? ''}`
  return `${c.bootstrapServers} · ${c.topic}`
}

export const allScope = (): SiteScope => ({ type: 'ALL', ids: [], includeUnregistered: false })

export function scopeText(scope: SiteScope | null | undefined, orgName: (id: string) => string): string {
  if (!scope) return '—'
  switch (scope.type) {
    case 'ORG':
      return scope.ids.map(orgName).join(t('push.sep')) || '—'
    case 'SITE':
      return t('push.scope.siteCount', { n: scope.ids.length })
    default:
      return scope.includeUnregistered ? t('push.scope.allWithUnregistered') : t('push.scope.allSites')
  }
}
