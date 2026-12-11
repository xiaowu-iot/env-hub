// 全局报警规则判断的单元测试：npm run test:unit
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { isGlobalRule } from '../../src/utils/globalRule.ts'

const top = (id) => id === '1'

test('forward-down rules are always global', () => {
  assert.equal(isGlobalRule({ type: 'FORWARD_DOWN', scope: 'ALL', ownerOrgId: '5' }, top), true)
})

test('ALL scope owned by a top-level organization is global', () => {
  assert.equal(isGlobalRule({ type: 'OVER_LIMIT', scope: 'ALL', ownerOrgId: '1' }, top), true)
})

test('ALL scope owned by a child organization is not global', () => {
  assert.equal(isGlobalRule({ type: 'OVER_LIMIT', scope: 'ALL', ownerOrgId: '5' }, top), false)
})

test('site or DAU scope is never global', () => {
  assert.equal(isGlobalRule({ type: 'OFFLINE', scope: 'SITE', ownerOrgId: '1' }, top), false)
  assert.equal(isGlobalRule({ type: 'OFFLINE', scope: 'DAU', ownerOrgId: '1' }, top), false)
})

test('unknown owner is left to the backend', () => {
  assert.equal(isGlobalRule({ type: 'OVER_LIMIT', scope: 'ALL', ownerOrgId: null }, top), false)
})
