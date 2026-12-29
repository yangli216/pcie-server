# 管理端 UED 与组件规则

1. 管理端面向医疗 IT 运维和平台管理员，默认采用高信息密度、低装饰、状态明确的后台体验，不做营销式首屏、说明型大卡片或单一色系装饰。
2. 公共布局组件放在 `server/src/main/admin/src/components/layout/`，公共 UI 组件放在 `server/src/main/admin/src/components/ui/`；页面内仅保留业务编排和少量页面专属样式。
3. 新增或重构统计、分析、活跃度、安全运营页面时，优先复用 `AdminFilterBar`、`TimeRangeFilter`、`MetricCard`、`ChartPanel`，避免重复手写筛选行、指标卡和图表卡片样式。
4. 新增或重构列表 CRUD 页时，分页统一使用 `AdminPagination`（每页 `10 / 20 / 50 / 100` 条），状态统一使用 `StatusPill`，编码/ID/密钥掩码统一使用 `CodeTag`，二选一启停类输入优先使用 `SegmentedSwitch`；页面不得直接重复拼装 `el-pagination`。
5. Element UI 表格继续保持弱分隔线、无竖线、无 `border/stripe`；如页面历史代码仍保留 `border/stripe`，改造该页面时必须同步移除。
6. 自定义动作必须使用 `button`，导航使用 `router-link`；不得用无 `href` 的 `<a>` 承载动作。图标按钮必须有 `aria-label`，自定义可点击卡片必须有键盘焦点与回车/空格触发。
7. 管理端文案与样式必须遵守 Web Interface Guidelines：保留可见 `:focus-visible`，占位/加载文案使用 `…`，长文本可截断或折行，禁用 `transition: all` 和无替代焦点样式的 `outline: none`。
8. 系统大框层固定使用 `admin-shell -> admin-shell__sidebar + admin-shell__main -> admin-shell__topbar + admin-shell__tabs + admin-shell__content`，不得在业务页面重写同义外框 div；侧栏、顶栏、页签栏分别维护在 `AdminSidebar`、`AdminTopbar`、`AdminTabBar`。
9. 侧栏按统计分析、临床业务、AI 配置、日志审计、系统运维和基础管理分组。切换页面或授权菜单加载后展开当前组。收起侧栏时保留页面图标、名称提示和当前页标记。侧栏、页签、浏览器标题和概览快捷入口共用页面名称。
10. 需要列表与详情分区滚动的工作台在路由声明 `containedLayout`，由公共布局提供可用高度。其他页面沿用内容区滚动。

## 医疗青绿管理端的视觉验收

- 主操作、选中页签与当前导航使用医疗青绿。保留深色侧栏和原品牌标记，风险、异常、停用与成功均显示状态文字。状态标签和只读编码与可操作的按钮分开处理。
- 工作区优先展示筛选条件和结果。通用筛选、指标、图表及表格沿同一边线排布，数字和日期使用等宽数字。表格行高随内容增长，宽表在表体内滚动，保留固定操作列。质控工作台保留独立滚动和常驻分页。
- 以桌面 1440 × 860、窄窗 1024 × 700 和 390 像素宽的浏览器检查。核对展开与折叠导航、筛选、长名称、空列表、弹窗、分页和键盘焦点。小屏登录和表单应能滚动到提交按钮。
