/**
 * 报警规则里哪些是全平台共用的（只有不受组织范围限制的用户能建、改、删、启停）：
 * 转发链路中断规则（判断的是全平台的转发链路），以及顶级组织下范围为「全部」的规则（对没挂站点的数采仪也生效）。
 * 和后端 RuleService 的判断一致；判断不了归属组织是不是顶级时按不是处理，由后端兜底。
 */
export interface RuleScopeInfo {
  type: string
  scope: string
  ownerOrgId?: string | null
}

export function isGlobalRule(rule: RuleScopeInfo, isTopOrg: (orgId: string) => boolean): boolean {
  if (rule.type === 'FORWARD_DOWN') return true
  return rule.scope === 'ALL' && !!rule.ownerOrgId && isTopOrg(rule.ownerOrgId)
}
