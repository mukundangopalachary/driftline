import { TEMPLATES } from './templates.js'

/**
 * Matches what the app called against the vendor's spec paths (decisions/0034), so the library sends the template
 * (`/repos/:id/:id/issues/:id`) and never the real values: repository names, ids and the like cannot leak because
 * they are never kept. `:id` in a template matches any one segment; `:id:action` matches a segment ending in
 * `:action`. The most specific template wins (`/v1/charges/search` over `/v1/charges/:id`).
 */

const VERSION_SEGMENT = /^v\d{1,3}(alpha|beta)?\d{0,2}$/

type Part = { kind: 'literal'; text: string } | { kind: 'any' } | { kind: 'action'; suffix: string }
type Route = { parts: Part[]; score: number; template: string }

const compiled = new Map<string, Map<number, Route[]>>()

function compile(template: string): Route {
  const parts: Part[] = template
    .split('/')
    .slice(1)
    .map((segment): Part => {
      if (segment === ':id') return { kind: 'any' }
      if (segment.startsWith(':id:')) return { kind: 'action', suffix: segment.slice(3) }
      return { kind: 'literal', text: segment }
    })
  const score = parts.reduce((sum, p) => sum + (p.kind === 'literal' ? 2 : p.kind === 'action' ? 1 : 0), 0)
  return { parts, score, template }
}

function routesFor(vendor: string, length: number): Route[] {
  let byLength = compiled.get(vendor)
  if (!byLength) {
    byLength = new Map()
    for (const template of TEMPLATES[vendor] ?? []) {
      const route = compile(template)
      const list = byLength.get(route.parts.length) ?? []
      list.push(route)
      byLength.set(route.parts.length, list)
    }
    for (const list of byLength.values()) list.sort((a, b) => b.score - a.score)
    compiled.set(vendor, byLength)
  }
  return byLength.get(length) ?? []
}

function matches(route: Route, segments: string[]): boolean {
  return route.parts.every((part, i) => {
    const segment = segments[i]!
    if (part.kind === 'literal') return segment === part.text
    if (part.kind === 'action') return segment.length > part.suffix.length && segment.endsWith(part.suffix)
    return segment !== ''
  })
}

function find(vendor: string, segments: string[]): string | null {
  for (const route of routesFor(vendor, segments.length)) {
    if (matches(route, segments)) return route.template
  }
  return null
}

/** The vendor's spec path for this request path, or null when the spec has none like it. */
export function routeFor(vendor: string, pathname: string): string | null {
  const bare = (pathname.split(/[?#]/, 1)[0] ?? '').replace(/\/+$/, '')
  if (!bare.startsWith('/')) return null
  const segments = bare.split('/').slice(1)
  const direct = find(vendor, segments)
  if (direct) return direct
  // Some specs leave out the version the API is served under (OpenAI: /v1).
  const first = segments[0]
  if (first !== undefined && VERSION_SEGMENT.test(first)) {
    const rest = find(vendor, segments.slice(1))
    if (rest) return `/${first}${rest}`
  }
  return null
}

const ACTION_SUFFIX = /^:[A-Za-z]{1,40}$/
const vocabulary = new Map<string, Set<string>>()

function wordsOf(vendor: string): Set<string> {
  let words = vocabulary.get(vendor)
  if (!words) {
    words = new Set()
    for (const template of TEMPLATES[vendor] ?? []) {
      for (const segment of template.split('/')) if (segment !== '' && !segment.startsWith(':')) words.add(segment)
    }
    vocabulary.set(vendor, words)
  }
  return words
}

/**
 * The path to send: the vendor's spec path when there is one, otherwise the request path with every segment the
 * vendor's specs do not use replaced by `:id` (an unknown endpoint, or a name only the app knows).
 */
export function pathFor(vendor: string, pathname: string): string {
  const routed = routeFor(vendor, pathname)
  if (routed) return routed
  const words = wordsOf(vendor)
  const bare = (pathname.split(/[?#]/, 1)[0] ?? '').replace(/\/+$/, '')
  const cleaned = bare
    .split('/')
    .map((segment) => {
      if (segment === '' || segment === ':id' || VERSION_SEGMENT.test(segment) || words.has(segment)) return segment
      const colon = segment.indexOf(':')
      const action = colon > 0 && ACTION_SUFFIX.test(segment.slice(colon)) ? segment.slice(colon) : ''
      return ':id' + action
    })
    .join('/')
  return cleaned === '' ? '/' : cleaned
}
