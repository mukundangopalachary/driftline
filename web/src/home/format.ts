export function daysUntil(date: string, today = new Date()): number {
  const start = Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate())
  return Math.round((Date.parse(`${date}T00:00:00Z`) - start) / 86_400_000)
}

/** "today", "in 5 days", "3 days ago" for a deadline. */
export function deadline(date: string): string {
  const days = daysUntil(date)
  if (days === 0) return 'today'
  if (days === 1) return 'tomorrow'
  if (days > 1) return `in ${days} days`
  if (days === -1) return 'yesterday'
  return `${-days} days ago`
}
