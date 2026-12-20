// 4b 脱敏文本安全渲染：把后端已脱敏的文本拆成片段（不使用 v-html），对掩码片段加区分样式
// 识别标记：整段替换 [已脱敏]、手机号 138****1234、邮箱 a***@x.com、IPv4 192.168.1.*
export interface RedactSegment {
  text: string
  masked: boolean
}

const MASK_PATTERN =
  /(\[已脱敏\]|\d{3}\*{4}\d{4}|[A-Za-z0-9._%+-]\*{3}@[A-Za-z0-9.-]+\.[A-Za-z]{2,}|\d{1,3}\.\d{1,3}\.\d{1,3}\.\*)/g

export function splitRedacted(text: string | null | undefined): RedactSegment[] {
  if (!text) return []
  const segments: RedactSegment[] = []
  let lastIndex = 0
  MASK_PATTERN.lastIndex = 0
  let match: RegExpExecArray | null
  while ((match = MASK_PATTERN.exec(text)) !== null) {
    if (match.index > lastIndex) {
      segments.push({ text: text.slice(lastIndex, match.index), masked: false })
    }
    segments.push({ text: match[0], masked: true })
    lastIndex = match.index + match[0].length
  }
  if (lastIndex < text.length) {
    segments.push({ text: text.slice(lastIndex), masked: false })
  }
  return segments
}
