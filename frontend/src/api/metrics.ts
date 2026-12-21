// 五期运行质量监控接口封装：走 /agent-api 代理到主工程 GET /api/metrics/overview
import { requestJson } from './http'
import type { MetricsOverview, MetricsRange } from '../types'

// 拉取监控总览：range 必须是后端支持的 24h/7d/all，返回值全部是数据库真实统计
export function getMetricsOverview(range: MetricsRange): Promise<MetricsOverview> {
  const query = new URLSearchParams({ range })
  return requestJson<MetricsOverview>(`/agent-api/api/metrics/overview?${query.toString()}`)
}
