/**
 * 登录密码规则，和后端 PasswordPolicy 一致：8~64 位，按 UTF-8 不超过 72 字节（BCrypt 只认前 72 字节），
 * 至少包含字母和数字。前端先查一遍，提示写在输入框下面；后端照样会查。
 */
export const PASSWORD_MAX_BYTES = 72

export type PasswordProblem = 'length' | 'bytes' | 'letterDigit'

export function utf8Length(text: string): number {
  return new TextEncoder().encode(text).length
}

const MESSAGE_KEYS: Record<PasswordProblem, string> = {
  length: 'system.profile.passwordLength',
  bytes: 'system.profile.passwordBytes',
  letterDigit: 'system.profile.passwordLetterDigit',
}

/** 不合规时的提示文案键（system.profile.*），合规返回 null */
export function passwordMessageKey(password: string): string | null {
  const problem = passwordProblem(password)
  return problem ? MESSAGE_KEYS[problem] : null
}

/** 不合规的原因；合规返回 null */
export function passwordProblem(password: string): PasswordProblem | null {
  if (password.length < 8 || password.length > 64) return 'length'
  if (utf8Length(password) > PASSWORD_MAX_BYTES) return 'bytes'
  if (!/\p{L}/u.test(password) || !/\p{Nd}/u.test(password)) return 'letterDigit'
  return null
}
