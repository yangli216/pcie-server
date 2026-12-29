<template>
  <header class="admin-topbar">
    <div class="admin-topbar__leading">
      <button
        type="button"
        class="admin-topbar__icon-button"
        :aria-label="sidebarButtonLabel"
        :aria-expanded="String(narrowViewport ? mobileSidebarOpen : !sidebarCollapsed)"
        aria-controls="admin-sidebar"
        @click="$emit('toggle-sidebar')"
      >
        <i :class="sidebarIcon" aria-hidden="true"></i>
      </button>
      <span class="admin-topbar__title">{{ title || '管理端' }}</span>
    </div>

    <div class="admin-topbar__actions">
      <button
        type="button"
        class="admin-topbar__icon-button"
        :aria-label="fullscreenActive ? '退出全屏' : '切换全屏'"
        @click="$emit('toggle-fullscreen')"
      >
        <i :class="fullscreenActive ? 'lucide-minimize' : 'el-icon-full-screen'" aria-hidden="true"></i>
      </button>
      <div
        class="admin-user-menu"
        @mouseenter="menuOpen = true"
        @mouseleave="leaveMenu"
        @focusout="blurMenu"
        @keydown.esc="onEscape"
      >
        <button
          type="button"
          class="admin-user-menu__trigger"
          aria-label="打开账号菜单"
          ref="accountButton"
          aria-haspopup="menu"
          :aria-expanded="String(menuOpen)"
          @click="menuOpen = true"
          @keydown.down.prevent="focusMenuItem(0)"
          @keydown.up.prevent="focusMenuItem(-1)"
        >
          <span class="admin-user-menu__avatar">{{ currentUserInitial }}</span>
          <i class="el-icon-arrow-down admin-user-menu__chevron" aria-hidden="true"></i>
        </button>
        <div
          v-show="menuOpen"
          ref="accountItems"
          class="admin-user-menu__panel"
          role="menu"
          @keydown.down.prevent="moveMenu(1)"
          @keydown.up.prevent="moveMenu(-1)"
          @click.capture="dismissMenu"
        >
          <div class="admin-user-menu__name">{{ currentUserName }}</div>
          <button v-if="canChangePassword" type="button" role="menuitem" @click="$emit('open-password-dialog')">修改密码</button>
          <button type="button" role="menuitem" @click="$emit('logout')">退出登录</button>
        </div>
      </div>
    </div>
  </header>
</template>

<script>
export default {
  name: 'AdminTopbar',
  props: {
    title: {
      type: String,
      default: ''
    },
    currentUserName: {
      type: String,
      default: '管理员'
    },
    currentUserInitial: {
      type: String,
      default: '管'
    },
    canChangePassword: {
      type: Boolean,
      default: true
    },
    sidebarCollapsed: {
      type: Boolean,
      default: false
    },
    mobileSidebarOpen: {
      type: Boolean,
      default: false
    },
    narrowViewport: {
      type: Boolean,
      default: false
    },
    fullscreenActive: {
      type: Boolean,
      default: false
    }
  },
  data() {
    return { menuOpen: false }
  },
  methods: {
    leaveMenu() {
      if (!this.$refs.accountItems.contains(document.activeElement)) this.menuOpen = false
    },
    blurMenu(event) {
      if (!event.currentTarget.contains(event.relatedTarget)) this.menuOpen = false
    },
    onEscape(event) {
      if (!this.menuOpen) return
      event.stopPropagation()
      event.preventDefault()
      this.dismissMenu()
    },
    dismissMenu() {
      this.menuOpen = false
      this.$refs.accountButton.focus({ preventScroll: true })
    },
    focusMenuItem(index) {
      this.menuOpen = true
      this.$nextTick(() => {
        if (!this.menuOpen || !this.$refs.accountItems) return
        const items = this.$refs.accountItems.querySelectorAll('button')
        items[(index + items.length) % items.length].focus()
      })
    },
    moveMenu(step) {
      const items = Array.from(this.$refs.accountItems.querySelectorAll('button'))
      this.focusMenuItem(items.indexOf(document.activeElement) + step)
    }
  },
  computed: {
    sidebarIcon() {
      if (this.mobileSidebarOpen) {
        return 'el-icon-close'
      }
      return this.sidebarCollapsed ? 'el-icon-s-unfold' : 'el-icon-s-fold'
    },
    sidebarButtonLabel() {
      if (this.mobileSidebarOpen) {
        return '关闭侧边导航'
      }
      if (this.narrowViewport) {
        return '打开侧边导航'
      }
      return this.sidebarCollapsed ? '展开侧边导航' : '收起侧边导航'
    }
  }
}
</script>
