// 页面名称与可见性在这里维护，路由和导航共同使用。
export const adminMenu = [
  { path: '/overview', label: '首页概览', icon: 'house' },
  {
    id: 'analytics', label: '统计分析', icon: 'chart-no-axes-combined',
    children: [
      { path: '/analytics', label: '统计概览', icon: 'chart-pie', organizationStatistics: true },
      { path: '/function-usage', label: '辅诊功能统计', icon: 'chart-column', organizationStatistics: true },
      { path: '/user-activity', label: '用户活跃统计', icon: 'activity', organizationStatistics: true },
      { path: '/client-usage', label: '客户端使用统计', icon: 'monitor' },
      { path: '/recommendation-preferences', label: '推荐偏好分析', icon: 'sliders-horizontal' }
    ]
  },
  {
    id: 'clinical', label: '临床业务', icon: 'pcie-kit',
    children: [
      { path: '/emr-qc', label: '门诊病历质控', icon: 'pcie-outpatient', bbpOnly: true, containedLayout: true, outpatientQc: true },
      { path: '/inpatient-qc', label: '住院病历质控', icon: 'pcie-inpatient', bbpOnly: true, containedLayout: true, inpatientQc: true },
      { path: '/exam-result-entry', label: '检验检查回写', icon: 'pcie-lab' },
      { path: '/patient-memories', label: '患者记忆', icon: 'pcie-history' }
    ]
  },
  {
    id: 'ai', label: 'AI 配置', icon: 'cpu',
    children: [
      { path: '/configs', label: '模型配置', icon: 'settings-2' },
      { path: '/prompts', label: '提示词配置', icon: 'message-square-text' },
      { path: '/symptom-templates', label: '症状模板', icon: 'pcie-stethoscope' },
      { path: '/emr-templates', label: '病历模板', icon: 'pcie-record' }
    ]
  },
  {
    id: 'audit', label: '日志审计', icon: 'notebook-tabs',
    children: [
      { path: '/user-logs', label: '问诊日志', icon: 'message-square' },
      { path: '/inpatient-emr-logs', label: '住院病历日志', icon: 'file-clock' },
      { path: '/medical-assistant-logs', label: '医学助手日志', icon: 'messages-square' },
      { path: '/logs', label: '操作日志', icon: 'scroll-text' },
      { path: '/emr-qc-logs', label: 'AI 门诊病历质控日志', icon: 'clipboard-pen-line', bbpOnly: true, outpatientQc: true },
      { path: '/inpatient-qc-logs', label: 'AI 住院病历质控日志', icon: 'clipboard-clock', bbpOnly: true, inpatientQc: true }
    ]
  },
  {
    id: 'operations', label: '系统运维', icon: 'wrench',
    children: [
      { path: '/releases', label: '客户端发布', icon: 'cloud-upload' },
      { path: '/feedbacks', label: '用户反馈', icon: 'message-square-warning' },
      { path: '/business-workflow-debug', label: '业务流程调试', icon: 'workflow' },
      { path: '/security-rejections', label: '安全拦截记录', icon: 'shield-alert' },
      { path: '/security-analytics', label: '安全风险分析', icon: 'shield-check' }
    ]
  },
  {
    id: 'administration', label: '基础管理', icon: 'building-2',
    children: [
      { path: '/users', label: '用户管理', icon: 'users' },
      { path: '/roles', label: '角色管理', icon: 'contact-round' },
      { path: '/ai-user-permissions', label: 'AI 使用权限', icon: 'user-round-check', bbpOnly: true },
      { path: '/regions', label: '区域管理', icon: 'map-pin' },
      { path: '/orgs', label: '机构管理', icon: 'pcie-hospital' },
      { path: '/devices', label: '设备令牌', icon: 'key-round' }
    ]
  }
]

const pages = adminMenu.flatMap(item => item.children || [item])

export function adminPageMeta(path) {
  const page = pages.find(item => item.path === path)
  if (!page) throw new Error(`未配置管理端页面：${path}`)
  const { label, path: pagePath, icon, ...meta } = page
  return { title: label, ...meta }
}

export function visibleAdminMenu(canSee) {
  return adminMenu.reduce((result, item) => {
    if (item.children) {
      const children = item.children.filter(canSee)
      if (children.length) result.push({ ...item, children })
    } else if (canSee(item)) {
      result.push(item)
    }
    return result
  }, [])
}
