/** Integration: open API tokens and docs, key-value editor (forwarding and push have their own files) */
export default {
  kv: {
    name: 'Name',
    value: 'Value',
    add: 'Add row',
  },
  token: {
    ruleName: 'Please enter a name',
    confirmRegen:
      'Regenerate the token for "{name}"? The old token stops working immediately and the integrator must switch to the new one.',
    confirmTitle: 'Please confirm',
    confirmRemove: 'Delete token "{name}"?',
    create: 'Create token',
    edit: 'Edit token',
    intro:
      'Send the header Authorization: Bearer YOUR_TOKEN (or X-Api-Token) when calling. API docs: the "Open API" group in /swagger-ui.html',
    token: 'Token',
    scope: 'Permission',
    readOnlyCommand: 'Read-only + commands',
    readOnly: 'Read-only',
    readOnlyCommandLong: 'Read-only + send commands',
    org: 'Visible organization',
    creatorScope: "Creator's visible scope",
    rateLimit: 'Rate limit',
    perSecond: '{n} req/s',
    expires: 'Expires',
    forever: 'Never',
    lastUsed: 'Last used',
    regenerate: 'Regenerate',
    namePlaceholder: 'Integrator or purpose',
    orgPlaceholder: 'Includes sub-organizations; leave blank for everything the creator can see',
    expiresAt: 'Expiry time',
    expiresPlaceholder: 'Leave blank for no expiry',
    ipWhitelist: 'IP allowlist',
    ipPlaceholder: 'Comma-separated, CIDR supported; leave blank for no limit',
    perSecondUnit: 'req / s',
    generated: 'Token generated',
    onceOnly:
      'The token is shown in plain text only this once. Copy and store it now; if lost, it must be regenerated.',
    saved: 'I have saved it',
  },
}
