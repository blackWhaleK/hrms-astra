export function traceFault(value) {
  const failedResponse = value?.status === 409 && value.code === 'E_LEDGER_INTEGRITY'
  const failedProjection = Object.hasOwn(value ?? {}, 'integrityStatus') && value.integrityStatus !== 'VERIFIED'
  if (!failedProjection && !failedResponse) return null
  const seq = value.faultSeq
  return { faultSeq: Number.isSafeInteger(seq) && seq > 0 ? seq : null }
}

export function verifiedTrace(value, sessionKey) {
  return value?.integrityStatus === 'VERIFIED' && value.sessionKey === sessionKey &&
    Array.isArray(value.entries) && value.head ? value : null
}
