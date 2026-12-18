/**
 * Pure integer-cents currency helpers — zero floating-point arithmetic so monetary display
 * and user input conversion never suffer IEEE-754 rounding drift.
 */

function toSafeIntCents(cents: number | string | null | undefined): number | null {
  if (cents === null || cents === undefined || cents === '') {
    return null
  }
  if (typeof cents === 'number') {
    if (!Number.isFinite(cents)) return null
    return Math.trunc(cents)
  }
  const trimmed = String(cents).trim()
  if (!/^-?\d+$/.test(trimmed)) {
    const parsed = Number(trimmed)
    return Number.isFinite(parsed) ? Math.trunc(parsed) : null
  }
  const parsed = Number(trimmed)
  return Number.isSafeInteger(parsed) ? parsed : null
}

export function formatYuanFromCents(cents: number | string | null | undefined): string {
  const intCents = toSafeIntCents(cents)
  if (intCents === null) return '—'
  const sign = intCents < 0 ? '-' : ''
  const abs = Math.abs(intCents)
  const wholeYuan = Math.floor(abs / 100)
  const fen = String(abs % 100).padStart(2, '0')
  return `${sign}¥${wholeYuan.toLocaleString('zh-CN')}.${fen}`
}

export function formatYuanInputFromCents(cents: number | string | null | undefined): string {
  const intCents = toSafeIntCents(cents)
  if (intCents === null || intCents < 0) return ''
  const wholeYuan = Math.floor(intCents / 100)
  const fen = String(intCents % 100).padStart(2, '0')
  return `${wholeYuan}.${fen}`
}

export function formatCentsLabel(cents: number | string | null | undefined): string {
  const intCents = toSafeIntCents(cents)
  if (intCents === null) return '—'
  return `${intCents.toLocaleString('zh-CN')} 分`
}

/**
 * Parses a positive yuan string (e.g. "150", "150.5", "150.05") strictly into integer cents
 * using string splitting instead of float multiplication.
 */
export function parseYuanToCents(raw: string): number | null {
  const trimmed = String(raw ?? '').trim()
  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(trimmed)
  if (!match) return null
  const whole = Number(match[1])
  const fracStr = (match[2] ?? '').padEnd(2, '0')
  const frac = Number(fracStr)
  const cents = whole * 100 + frac
  return Number.isSafeInteger(cents) && cents > 0 ? cents : null
}

export function formatTimestamp(value?: string | null): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

export function truncateText(value: unknown, max: number): string {
  const text = value === null || value === undefined ? '' : String(value)
  if (text.length <= max) return text
  return `${text.slice(0, Math.max(0, max - 1))}…`
}
