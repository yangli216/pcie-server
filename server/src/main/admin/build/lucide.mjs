import { medicalPaths } from './medical.mjs'
import { icons } from '@iconify-json/lucide'

// Element UI 通过 icon 属性或控件内部的 i 元素渲染。保留原元素、点击区域和旋转动画。
export const elementIcons = {
  search: 'search', plus: 'plus', minus: 'minus', close: 'x', check: 'check',
  'circle-close': 'circle-x', 'circle-close-outline': 'circle-x', 'circle-check': 'circle-check',
  success: 'circle-check', error: 'circle-x', info: 'info', warning: 'triangle-alert',
  'warning-outline': 'triangle-alert', question: 'circle-question-mark', loading: 'loader-circle',
  delete: 'trash-2', edit: 'pencil', 'edit-outline': 'square-pen', view: 'eye',
  'view-off': 'eye-off', 'magic-stick': 'sparkles', 'video-play': 'play', more: 'ellipsis',
  'full-screen': 'maximize', 's-fold': 'panel-left-close', 's-unfold': 'panel-left-open',
  'arrow-down': 'chevron-down', 'arrow-up': 'chevron-up', 'arrow-left': 'chevron-left',
  'arrow-right': 'chevron-right', 'd-arrow-left': 'chevrons-left', 'd-arrow-right': 'chevrons-right',
  'caret-bottom': 'chevron-down', 'caret-right': 'chevron-right', top: 'arrow-up', bottom: 'arrow-down',
  refresh: 'refresh-cw', 'refresh-left': 'rotate-ccw', 'refresh-right': 'rotate-cw',
  date: 'calendar-days', time: 'clock', link: 'link', connection: 'workflow',
  download: 'download', upload: 'upload', 'upload2': 'upload',
  document: 'file-text', 'document-copy': 'copy', 'document-checked': 'file-check',
  'notebook-2': 'notebook-text', tickets: 'clipboard-list', reading: 'book-open'
}

function maskUrl(body) {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">${body}</svg>`
  return `url("data:image/svg+xml,${encodeURIComponent(svg)}")`
}

function lucideMask(name) {
  const icon = icons.icons[name]
  if (!icon) throw new Error(`缺少 Lucide 图标 ${name}`)
  return maskUrl(icon.body)
}

function medicalMask(path) {
  return maskUrl(`<path d="${path}" fill="none" stroke="black" stroke-width="1.85" stroke-linecap="round" stroke-linejoin="round"/>`)
}

// 按蒙版合并规则。只把菜单和控件使用的路径写入 CSS。
export function adminIconCss(menu) {
  const selectors = new Map()
  function add(url, selector) {
    if (!selectors.has(url)) selectors.set(url, new Set())
    selectors.get(url).add(selector)
  }
  for (const { icon } of menu.flatMap(group => [group, ...(group.children || [])])) {
    const selector = '.nav-icon-' + icon
    if (icon.startsWith('pcie-')) {
      const paths = medicalPaths[icon.slice('pcie-'.length)]
      if (!paths) throw new Error(`缺少 PCIE 医疗图标 ${icon}`)
      add(medicalMask(paths[0]), selector + '::before')
      add(medicalMask(paths[1]), selector + '::after')
    } else {
      add(lucideMask(icon), selector + '::before')
    }
  }
  add(lucideMask('minimize'), '.lucide-minimize::before')
  for (const [key, name] of Object.entries(elementIcons)) add(lucideMask(name), `.el-icon-${key}::before`)

  const rules = Array.from(selectors, ([url, classes]) =>
    `${[...classes].join(', ')} { --admin-icon: ${url}; }`
  )
  const all = Array.from(selectors.values(), classes => [...classes].join(', ')).join(',\n')
  return `
    ${rules.join('\n')}
    ${all} {
      content: "";
      display: inline-block;
      width: 1em;
      height: 1em;
      vertical-align: -0.125em;
      background-color: currentColor;
      -webkit-mask: var(--admin-icon) center / contain no-repeat;
      mask: var(--admin-icon) center / contain no-repeat;
    }
  `
}
