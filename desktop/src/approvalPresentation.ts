import type { Approval, PermissionScope } from './types'

const toolLabels: Record<string, string> = {
  computer_click: '点击界面元素',
  computer_type: '向应用输入文字',
  computer_key: '发送键盘按键',
  computer_open_app: '打开应用',
  computer_focus_window: '切换窗口',
  write_file: '写入工作区文件',
  shell: '运行命令',
  shell_execute: '运行命令',
  http_request: '发起网络请求',
  publish_file: '发布交付物',
  mcp_tool: '调用外部工具',
}

const scopeLabels: Record<PermissionScope, string> = {
  once: '仅本次',
  run: '本次运行',
  conversation: '当前会话',
  global: '始终允许',
}

// 将工具名和目标整理成人能直接核对的审批标题。
export function approvalTitle(approval: Pick<Approval, 'tool_name'|'arguments'>): string {
  const base = toolLabels[approval.tool_name] || approval.tool_name.replaceAll('_', ' ').replace(/\s+/g, ' ').trim()
  const target = approval.arguments.path || approval.arguments.command || approval.arguments.app || approval.arguments.host || approval.arguments.url_origin || approval.arguments.url
  return target ? `${base}：${String(target)}` : base
}

export function approvalFacts(argumentsValue: Record<string, unknown>): Array<[string, string]> {
  const friendly: Record<string, string> = { path:'路径', app:'应用', host:'主机', method:'方式', text:'输入内容', key:'按键', url:'网址', url_origin:'来源', server_name:'服务', command:'命令', tool_name:'工具', content:'内容', title:'标题', artifact_title:'交付物' }
  return Object.entries(argumentsValue)
    .filter(([,value]) => ['string','number','boolean'].includes(typeof value))
    .slice(0, 8)
    .map(([key,value]) => [friendly[key] || key, key === 'text' ? redactText(String(value)) : String(value)])
}

export function permissionScopeLabel(scope: PermissionScope): string {
  return scopeLabels[scope]
}

function redactText(value: string): string {
  if (value.length <= 80) return value
  return `${value.slice(0, 77)}…`
}
