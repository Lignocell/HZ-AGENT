const HTML_ESCAPE: Record<string, string> = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
}

function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, ch => HTML_ESCAPE[ch] || ch)
}

type TokenKind = 'comment' | 'string' | 'keyword' | 'type' | 'number' | 'func' | 'attr' | 'tag' | 'punct'

interface LangSpec {
  keywords: Set<string>
  types?: Set<string>
  lineComment?: string
  hashComment?: boolean
  sqlComment?: boolean
  blockComment?: boolean
  decorators?: boolean
  caseInsensitive?: boolean
}

const C_LIKE_KEYWORDS = new Set([
  'abstract', 'as', 'async', 'await', 'break', 'case', 'catch', 'class', 'const', 'continue',
  'debugger', 'default', 'delete', 'do', 'else', 'enum', 'export', 'extends', 'false', 'final',
  'finally', 'for', 'from', 'function', 'if', 'implements', 'import', 'in', 'instanceof',
  'interface', 'let', 'new', 'null', 'of', 'package', 'private', 'protected', 'public', 'readonly',
  'record', 'return', 'sealed', 'static', 'super', 'switch', 'synchronized', 'this', 'throw',
  'throws', 'true', 'try', 'type', 'typeof', 'undefined', 'var', 'void', 'while', 'yield',
])

const C_LIKE_TYPES = new Set([
  'Array', 'BigInt', 'Boolean', 'Date', 'Error', 'Integer', 'List', 'Long', 'Map', 'Number',
  'Object', 'Optional', 'Promise', 'Record', 'Response', 'Set', 'Stream', 'String', 'Symbol',
  'boolean', 'byte', 'char', 'double', 'float', 'int', 'long', 'never', 'number', 'object',
  'short', 'string', 'unknown',
])

const SPECS: Record<string, LangSpec> = {
  js: { keywords: C_LIKE_KEYWORDS, types: C_LIKE_TYPES, lineComment: '//', blockComment: true, decorators: true },
  java: { keywords: C_LIKE_KEYWORDS, types: C_LIKE_TYPES, lineComment: '//', blockComment: true, decorators: true },
  py: {
    keywords: new Set([
      'False', 'None', 'True', 'and', 'as', 'assert', 'async', 'await', 'break', 'class', 'continue',
      'def', 'del', 'elif', 'else', 'except', 'finally', 'for', 'from', 'global', 'if', 'import',
      'in', 'is', 'lambda', 'match', 'nonlocal', 'not', 'or', 'pass', 'raise', 'return', 'try',
      'while', 'with', 'yield',
    ]),
    types: new Set(['bool', 'bytes', 'dict', 'float', 'int', 'list', 'object', 'set', 'str', 'tuple']),
    hashComment: true,
    decorators: true,
  },
  go: {
    keywords: new Set([
      'break', 'case', 'chan', 'const', 'continue', 'default', 'defer', 'else', 'fallthrough',
      'false', 'for', 'func', 'go', 'goto', 'if', 'import', 'interface', 'map', 'nil', 'package',
      'range', 'return', 'select', 'struct', 'switch', 'true', 'type', 'var',
    ]),
    types: new Set(['any', 'bool', 'byte', 'error', 'float32', 'float64', 'int', 'int32', 'int64', 'rune', 'string', 'uint']),
    lineComment: '//',
    blockComment: true,
  },
  rust: {
    keywords: new Set([
      'as', 'async', 'await', 'break', 'const', 'continue', 'crate', 'dyn', 'else', 'enum', 'extern',
      'false', 'fn', 'for', 'if', 'impl', 'in', 'let', 'loop', 'match', 'mod', 'move', 'mut', 'pub',
      'ref', 'return', 'self', 'Self', 'static', 'struct', 'super', 'trait', 'true', 'type', 'unsafe',
      'use', 'where', 'while',
    ]),
    types: new Set(['Box', 'Option', 'Result', 'String', 'Vec', 'bool', 'char', 'f32', 'f64', 'i32', 'i64', 'str', 'u32', 'u64', 'usize']),
    lineComment: '//',
    blockComment: true,
  },
  sql: {
    keywords: new Set([
      'add', 'all', 'alter', 'and', 'as', 'asc', 'between', 'by', 'case', 'column', 'constraint',
      'create', 'default', 'delete', 'desc', 'distinct', 'drop', 'else', 'end', 'exists', 'false',
      'foreign', 'from', 'group', 'having', 'in', 'index', 'inner', 'insert', 'into', 'is', 'join',
      'key', 'left', 'like', 'limit', 'not', 'null', 'offset', 'on', 'or', 'order', 'outer',
      'primary', 'references', 'right', 'select', 'set', 'table', 'then', 'true', 'union', 'unique',
      'update', 'values', 'when', 'where', 'with',
    ]),
    types: new Set(['bigint', 'boolean', 'char', 'date', 'decimal', 'int', 'integer', 'json', 'jsonb', 'numeric', 'serial', 'text', 'timestamp', 'uuid', 'varchar']),
    sqlComment: true,
    blockComment: true,
    caseInsensitive: true,
  },
  bash: {
    keywords: new Set([
      'case', 'do', 'done', 'elif', 'else', 'esac', 'export', 'fi', 'for', 'function', 'if', 'in',
      'local', 'readonly', 'return', 'set', 'then', 'unset', 'until', 'while',
    ]),
    hashComment: true,
  },
}

function normalizeLanguage(language: string): string {
  const key = language.trim().toLowerCase()
  if (['js', 'jsx', 'javascript', 'mjs', 'cjs', 'ts', 'tsx', 'typescript'].includes(key)) return 'js'
  if (['java', 'kotlin', 'kt', 'csharp', 'cs', 'c', 'cpp', 'c++', 'swift', 'dart'].includes(key)) return 'java'
  if (['py', 'python'].includes(key)) return 'py'
  if (['go', 'golang'].includes(key)) return 'go'
  if (['rs', 'rust'].includes(key)) return 'rust'
  if (['sql', 'postgres', 'postgresql', 'mysql', 'sqlite'].includes(key)) return 'sql'
  if (['sh', 'bash', 'zsh', 'shell', 'powershell', 'ps1'].includes(key)) return 'bash'
  if (['json', 'jsonc'].includes(key)) return 'json'
  if (['html', 'xml', 'svg', 'vue'].includes(key)) return 'html'
  if (['css', 'scss', 'less'].includes(key)) return 'css'
  if (['yaml', 'yml', 'toml', 'properties', 'ini', 'env'].includes(key)) return 'yaml'
  return ''
}

function span(kind: TokenKind, text: string): string {
  return `<span class="hl-${kind}">${escapeHtml(text)}</span>`
}

function highlightJson(code: string): string {
  const pattern = /("(?:\\.|[^"\\])*")(\s*:)?|\b(true|false|null)\b|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g
  let out = ''
  let last = 0
  for (const match of code.matchAll(pattern)) {
    const index = match.index ?? 0
    if (index > last) out += escapeHtml(code.slice(last, index))
    const [full, str, colon, literal] = match
    if (str) {
      out += span(colon ? 'attr' : 'string', str)
      if (colon) out += escapeHtml(colon)
    } else if (literal) {
      out += span('keyword', literal)
    } else {
      out += span('number', full)
    }
    last = index + full.length
  }
  return out + escapeHtml(code.slice(last))
}

function highlightTag(token: string): string {
  const open = /^<(\/?)([a-zA-Z][\w:-]*)/.exec(token)
  if (!open) return escapeHtml(token)
  let out = `${escapeHtml('<' + open[1])}${span('tag', open[2])}`
  const rest = token.slice(open[0].length)
  const attrPattern = /(\s+)([@:#a-zA-Z_][\w:.-]*)(=)("[^"]*"|'[^']*')/g
  let last = 0
  for (const match of rest.matchAll(attrPattern)) {
    const index = match.index ?? 0
    if (index > last) out += escapeHtml(rest.slice(last, index))
    out += `${escapeHtml(match[1])}${span('attr', match[2])}${escapeHtml(match[3])}${span('string', match[4])}`
    last = index + match[0].length
  }
  return out + escapeHtml(rest.slice(last))
}

function highlightHtml(code: string): string {
  const pattern = /<!--[\s\S]*?-->|<\/?[a-zA-Z][\w:-]*(?:\s+[^<>]*)?\/?>/g
  let out = ''
  let last = 0
  for (const match of code.matchAll(pattern)) {
    const index = match.index ?? 0
    if (index > last) out += escapeHtml(code.slice(last, index))
    const token = match[0]
    out += token.startsWith('<!--') ? span('comment', token) : highlightTag(token)
    last = index + token.length
  }
  return out + escapeHtml(code.slice(last))
}

function highlightCss(code: string): string {
  const pattern = /\/\*[\s\S]*?\*\/|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|@[a-zA-Z-]+|#[0-9a-fA-F]{3,8}\b|\b\d+(?:\.\d+)?(?:px|rem|em|vh|vw|dvh|%|ms|s|deg|fr)?\b|--[a-zA-Z0-9-]+|([a-zA-Z-]+)(?=\s*:)/g
  let out = ''
  let last = 0
  for (const match of code.matchAll(pattern)) {
    const index = match.index ?? 0
    if (index > last) out += escapeHtml(code.slice(last, index))
    const full = match[0]
    if (full.startsWith('/*')) out += span('comment', full)
    else if (full.startsWith('"') || full.startsWith("'")) out += span('string', full)
    else if (full.startsWith('@')) out += span('keyword', full)
    else if (full.startsWith('--')) out += span('attr', full)
    else if (full.startsWith('#') || /^\d/.test(full)) out += span('number', full)
    else if (match[1]) out += span('attr', full)
    else out += escapeHtml(full)
    last = index + full.length
  }
  return out + escapeHtml(code.slice(last))
}

function highlightYaml(code: string): string {
  return code.split('\n').map(line => {
    const trimmed = line.trimStart()
    if (trimmed.startsWith('#')) return span('comment', line)
    const kv = /^(\s*-?\s*)([^#:=]+?)(\s*[:=]\s*)(.*)$/.exec(line)
    if (!kv) return escapeHtml(line)
    const [, lead, key, sep, value] = kv
    let renderedValue = escapeHtml(value)
    if (/^(true|false|null|yes|no)$/i.test(value.trim())) renderedValue = span('keyword', value)
    else if (/^-?\d+(?:\.\d+)?$/.test(value.trim())) renderedValue = span('number', value)
    else if (/^["'].*["']$/.test(value.trim())) renderedValue = span('string', value)
    return `${escapeHtml(lead)}${span('attr', key)}${escapeHtml(sep)}${renderedValue}`
  }).join('\n')
}

function highlightSpec(code: string, spec: LangSpec): string {
  const parts: string[] = []
  if (spec.blockComment) parts.push('/\\*[\\s\\S]*?\\*/')
  if (spec.lineComment) parts.push('//[^\\n]*')
  if (spec.sqlComment) parts.push('--[^\\n]*')
  if (spec.hashComment) parts.push('#[^\\n]*')
  parts.push('"(?:\\\\.|[^"\\\\\\n])*"', "'(?:\\\\.|[^'\\\\\\n])*'", '`(?:\\\\.|[^`\\\\])*`')
  if (spec.decorators) parts.push('@[A-Za-z_][\\w.]*')
  parts.push('\\b0[xX][0-9a-fA-F_]+\\b|\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?\\b')
  parts.push('\\b[A-Za-z_][A-Za-z0-9_]*\\b')

  const regex = new RegExp(parts.join('|'), 'g')
  let out = ''
  let last = 0
  for (const match of code.matchAll(regex)) {
    const index = match.index ?? 0
    if (index > last) out += escapeHtml(code.slice(last, index))
    const token = match[0]
    const first = token[0]
    if (
      (spec.blockComment && token.startsWith('/*'))
      || (spec.lineComment && token.startsWith('//'))
      || (spec.sqlComment && token.startsWith('--'))
      || (spec.hashComment && first === '#')
    ) {
      out += span('comment', token)
    } else if (first === '"' || first === "'" || first === '`') {
      out += span('string', token)
    } else if (first === '@') {
      out += span('attr', token)
    } else if (first >= '0' && first <= '9') {
      out += span('number', token)
    } else {
      const lookup = spec.caseInsensitive ? token.toLowerCase() : token
      if (spec.keywords.has(lookup)) {
        out += span('keyword', token)
      } else if (spec.types?.has(lookup)) {
        out += span('type', token)
      } else if (code[index + token.length] === '(') {
        out += span('func', token)
      } else {
        out += escapeHtml(token)
      }
    }
    last = index + token.length
  }
  return out + escapeHtml(code.slice(last))
}

/**
 * 零依赖、XSS 安全的暖色调代码高亮。
 * 保证渲染结果文本内容与原代码逐字符一致，超长代码自动降级为纯转义。
 */
export function highlightCode(code: string, language: string): string {
  if (!code || code.length > 40_000) return escapeHtml(code)
  const normalized = normalizeLanguage(language)
  if (!normalized) return escapeHtml(code)
  if (normalized === 'json') return highlightJson(code)
  if (normalized === 'html') return highlightHtml(code)
  if (normalized === 'css') return highlightCss(code)
  if (normalized === 'yaml') return highlightYaml(code)
  const spec = SPECS[normalized]
  return spec ? highlightSpec(code, spec) : escapeHtml(code)
}
