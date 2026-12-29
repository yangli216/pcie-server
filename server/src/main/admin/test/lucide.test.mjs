import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
import test from 'node:test'
import { elementIcons, adminIconCss } from '../build/lucide.mjs'
import { medicalPaths } from '../build/medical.mjs'
import { adminMenu } from '../src/router/navigation.js'

test('每个导航项都能生成离线图标，未知名称会中止构建', () => {
  const css = adminIconCss(adminMenu)
  const collapsed = new Set()
  for (const group of adminMenu) {
    for (const entry of [group, ...(group.children || [])]) {
      const selector = '.nav-icon-' + entry.icon
      assert.ok(css.includes(selector + '::before'), entry.label)
      assert.equal(css.includes(selector + '::after'), entry.icon.startsWith('pcie-'), entry.label)
      if (entry.path) {
        assert.ok(!collapsed.has(entry.icon), '折叠导航中图标重复 ' + entry.label)
        collapsed.add(entry.icon)
      }
    }
  }
  assert.match(css, /url\("data:image\/svg\+xml,/)
  assert.doesNotMatch(css, /url\(["']?https?:/)
  assert.throws(() => adminIconCss([{ icon: 'missing-icon' }]), /missing-icon/)
  assert.throws(() => adminIconCss([{ icon: 'pcie-unknown' }]), /pcie-unknown/)
})

test('业务模板中的 Element 图标都有线框映射', () => {
  const src = fileURLToPath(new URL('../src/', import.meta.url))
  const missing = []
  for (const file of readdirSync(src, { recursive: true })) {
    if (!/\.(vue|js)$/.test(file)) continue
    const source = readFileSync(join(src, file), 'utf8')
    for (const [, name] of source.matchAll(/\bel-icon-([a-z0-9-]+)/g)) {
      if (!elementIcons[name]) missing.push(file + ' — ' + name)
    }
  }
  assert.deepEqual(missing, [])
})

test('临床导航在展开和折叠时保留独立的轮廓与细节蒙版', () => {
  const css = adminIconCss(adminMenu)
  for (const [name, [outline, detail]] of Object.entries(medicalPaths)) {
    assert.notEqual(outline, detail)
    for (const [part, path] of [['before', outline], ['after', detail]]) {
      const rule = css.split('\n').find(line => line.includes(`.nav-icon-pcie-${name}::${part} {`))
      assert.ok(rule && decodeURIComponent(rule).includes(`d="${path}"`), name + ' ' + part)
    }
  }
})
