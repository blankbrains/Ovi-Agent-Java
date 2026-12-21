import { describe, expect, it } from 'vitest'
import { approvalFacts, approvalTitle, permissionScopeLabel } from './approvalPresentation'

describe('approval presentation', () => {
  it('turns protocol data into a human-readable action', () => {
    expect(approvalTitle({tool_name:'write_file',arguments:{path:'reports/final.md'}})).toContain('reports/final.md')
    expect(approvalFacts({text:'x'.repeat(100)})[0][1]).toHaveLength(78)
    expect(permissionScopeLabel('conversation')).toBe('当前会话')
  })

  it('labels shell, http and MCP tool approvals', () => {
    expect(approvalTitle({tool_name:'shell',arguments:{command:'echo hello-ovi'}})).toBe('运行命令：echo hello-ovi')
    expect(approvalTitle({tool_name:'http_request',arguments:{host:'example.com'}})).toContain('发起网络请求')
    expect(approvalTitle({tool_name:'mcp__fixture__lookup',arguments:{}})).toBe('mcp fixture lookup')
    expect(approvalTitle({tool_name:'write_file',arguments:{}})).toBe('写入工作区文件')
  })

  it('maps known fact keys and skips nested values', () => {
    const facts=approvalFacts({command:'ls -la',tool_name:'shell',nested:{a:1},count:3})
    expect(facts).toEqual([['命令','ls -la'],['工具','shell'],['count','3']])
    expect(approvalFacts({text:'y'.repeat(200)})[0][1]).toBe('y'.repeat(77)+'…')
    expect(permissionScopeLabel('global')).toBe('始终允许')
    expect(permissionScopeLabel('once')).toBe('仅本次')
  })
})
