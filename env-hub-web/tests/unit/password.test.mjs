// 登录密码规则的单元测试：npm run test:unit
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { passwordProblem, utf8Length } from '../../src/utils/password.ts'

test('a normal password passes', () => {
  assert.equal(passwordProblem('envhub2026'), null)
})

test('length is 8 to 64 characters', () => {
  assert.equal(passwordProblem('ab12'), 'length')
  assert.equal(passwordProblem('a1'.repeat(33)), 'length')
})

test('more than 72 UTF-8 bytes is rejected even within 64 characters', () => {
  const pw = '环境监测平台'.repeat(4) + 'a1' // 24 个汉字 = 72 字节，再加 2 字节
  assert.equal(pw.length, 26)
  assert.equal(utf8Length(pw), 74)
  assert.equal(passwordProblem(pw), 'bytes')
})

test('exactly 72 bytes is allowed', () => {
  const pw = '环境监测平台'.repeat(3) + 'abcdefghijklmnopq1' // 54 + 18
  assert.equal(utf8Length(pw), 72)
  assert.equal(passwordProblem(pw), null)
})

test('letters and digits are both required', () => {
  assert.equal(passwordProblem('abcdefghij'), 'letterDigit')
  assert.equal(passwordProblem('1234567890'), 'letterDigit')
})
