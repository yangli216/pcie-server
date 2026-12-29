// 仅挂到 v-if 创建的 el-dialog。每层记住自己的入口，关闭交回 Element 的弹窗栈。
const launchers = new WeakMap()

function keepTabInside(event) {
  if (event.key !== 'Tab' || event.defaultPrevented) return
  const controls = Array.from(event.currentTarget.querySelectorAll(
    'button:enabled, input:enabled, textarea:enabled, select:enabled, a[href], [tabindex]'
  )).filter(el => el.tabIndex >= 0 && el.getClientRects().length)
  const first = controls[0]
  const last = controls[controls.length - 1]
  if (first && document.activeElement === (event.shiftKey ? first : last)) {
    event.preventDefault()
    const next = event.shiftKey ? last : first
    next.focus()
  }
}

export default {
  inserted(wrapper) {
    launchers.set(wrapper, document.activeElement)
    wrapper.addEventListener('keydown', keepTabInside)
    const close = wrapper.querySelector('.el-dialog__headerbtn')
    if (close) {
      close.setAttribute('aria-label', '关闭')
      close.focus({ preventScroll: true })
    }
  },
  unbind(wrapper) {
    wrapper.removeEventListener('keydown', keepTabInside)
    const trigger = launchers.get(wrapper)
    if (trigger && trigger.isConnected && (wrapper.contains(document.activeElement) || document.activeElement === document.body)) {
      trigger.focus({ preventScroll: true })
    }
    launchers.delete(wrapper)
  }
}
