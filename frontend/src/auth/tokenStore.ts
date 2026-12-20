// 控制台登录 token 存储：优先放 sessionStorage（刷新保持、关闭标签页失效），绝不写 localStorage
// 额外保留一份内存副本：浏览器禁用 sessionStorage 时，当前页面生命周期内请求仍能带上 token（刷新即失效）
const TOKEN_KEY = 'console_token'

let memoryToken: string | null = null

export function getConsoleToken(): string | null {
  if (memoryToken !== null) return memoryToken
  try {
    return sessionStorage.getItem(TOKEN_KEY)
  } catch {
    return null
  }
}

export function setConsoleToken(token: string | null): void {
  memoryToken = token
  try {
    if (token) sessionStorage.setItem(TOKEN_KEY, token)
    else sessionStorage.removeItem(TOKEN_KEY)
  } catch {
    // 浏览器禁用 storage 时静默失败，本次会话仍可依靠内存副本工作
  }
}
