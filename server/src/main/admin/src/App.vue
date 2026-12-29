<template>
  <div class="app-root">
    <router-view v-if="isLoginPage" />
    <admin-layout
      v-else
      :menu-items="visibleMenuItems"
      :route-title="$route.meta.title || '管理端'"
      :visited-tags="visitedTags"
      :current-user-name="currentUserName"
      :current-user-initial="currentUserInitial"
      :can-change-password="canChangePassword"
      @open-password-dialog="openPasswordDialog"
      @logout="handleLogout"
      @close-tag="closeTag"
    >
      <router-view />
    </admin-layout>

    <el-dialog
      v-if="passwordDialogVisible"
      v-dialog-focus
      title="修改密码"
      :visible.sync="passwordDialogVisible"
      width="420px"
      @closed="resetPasswordForm"
    >
      <el-form
        ref="passwordFormRef"
        :model="passwordForm"
        :rules="passwordRules"
        label-position="top"
        @submit.native.prevent="submitPasswordForm"
      >
        <el-form-item label="当前密码" prop="oldPassword">
          <el-input
            v-model="passwordForm.oldPassword"
            type="password"
            show-password
            autocomplete="current-password"
            placeholder="请输入当前密码…"
            @keyup.enter.native="submitPasswordForm"
          />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input
            v-model="passwordForm.newPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="请输入至少 6 位的新密码…"
            @keyup.enter.native="submitPasswordForm"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="passwordForm.confirmPassword"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="请再次输入新密码…"
            @keyup.enter.native="submitPasswordForm"
          />
        </el-form-item>
      </el-form>
      <span slot="footer" class="dialog-footer">
        <el-button @click="passwordDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="passwordSubmitting" @click="submitPasswordForm">保存</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import http from './api/http'
import { visibleAdminMenu } from './router/navigation'
import AdminLayout from './components/layout/AdminLayout.vue'
import dialogFocus from './utils/dialogFocus'
import {
  AUTH_CHANGE_EVENT,
  clearAdminAuth,
  getAdminToken,
  getAdminUser,
  setAdminUser
} from './utils/auth'
import {
  canUseInpatientQc,
  canUseOutpatientQc,
  defaultAdminLandingPath,
  resolveAdminRouteRedirect
} from './utils/access'

export default {
  directives: { dialogFocus },
  components: {
    AdminLayout
  },
  data() {
    return {
      hasToken: false,
      currentUser: null,
      inpatientQcEnabled: false,
      outpatientQcEnabled: false,
      qcIdentity: null,
      syncingCurrentUser: false,
      visitedTags: [],
      passwordDialogVisible: false,
      passwordSubmitting: false,
      passwordForm: {
        oldPassword: '',
        newPassword: '',
        confirmPassword: ''
      },
      passwordRules: {
        oldPassword: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
        newPassword: [{ required: true, message: '请输入新密码', trigger: 'blur' }],
        confirmPassword: [{ required: true, message: '请再次输入新密码', trigger: 'blur' }]
      }
    }
  },
  computed: {
    isLoginPage() {
      return this.$route.path === '/login'
    },
    currentUserName() {
      if (!this.currentUser) {
        return '管理员'
      }
      return this.currentUser.naUser || this.currentUser.cdUser || '管理员'
    },
    currentUserInitial() {
      return this.currentUserName.slice(0, 1)
    },
    canChangePassword() {
      return !this.currentUser || this.currentUser.authProvider !== 'BBP'
    },
    landingPath() {
      return defaultAdminLandingPath(this.currentUser)
    },
    visibleMenuItems() {
      return visibleAdminMenu(item => {
        const route = this.$router.match(item.path)
        if (resolveAdminRouteRedirect(route, this.currentUser)) return false
        if (route.meta.inpatientQc) return this.inpatientQcEnabled
        if (route.meta.outpatientQc) return this.outpatientQcEnabled
        return true
      })
    }
  },
  created() {
    this.syncAuthState()
    if (typeof window !== 'undefined') {
      window.addEventListener(AUTH_CHANGE_EVENT, this.syncAuthState)
    }
  },
  beforeDestroy() {
    if (typeof window !== 'undefined') {
      window.removeEventListener(AUTH_CHANGE_EVENT, this.syncAuthState)
    }
  },
  watch: {
    '$route.fullPath': {
      immediate: true,
      handler() {
        this.syncAuthState()
        this.ensureCurrentUser()
        this.addVisitedTag()
      }
    }
  },
  methods: {
    syncAuthState() {
      this.hasToken = Boolean(getAdminToken())
      this.currentUser = getAdminUser()
      const identity = this.currentUser ? getAdminToken() : null
      if (this.qcIdentity !== identity) {
        this.qcIdentity = identity
        this.visitedTags = []
        this.inpatientQcEnabled = false
        this.outpatientQcEnabled = false
        if (identity) {
          const probe = (path, flag) => {
            http.get(path).then(session => {
              if (identity === this.qcIdentity) this[flag] = Boolean(session && session.enabled)
            }).catch(() => {
              if (identity === this.qcIdentity) this[flag] = false
            })
          }
          if (canUseInpatientQc(this.currentUser)) probe('/admin/api/emr-qc/inpatient/session', 'inpatientQcEnabled')
          if (canUseOutpatientQc(this.currentUser)) probe('/admin/api/emr-qc/session', 'outpatientQcEnabled')
        }
      }
    },
    addVisitedTag() {
      if (this.isLoginPage) {
        return
      }
      const path = this.$route.path === '/' ? this.landingPath : (this.$route.path || this.landingPath)
      if (resolveAdminRouteRedirect(this.$route, this.currentUser)) return
      const landingTitle = this.$router.match(this.landingPath).meta.title
      const title = this.$route.meta.title || landingTitle
      if (!this.visitedTags.some(tag => tag.path === this.landingPath)) {
        this.visitedTags.push({ path: this.landingPath, title: landingTitle, pinned: true })
      }
      if (!this.visitedTags.some(tag => tag.path === path)) {
        this.visitedTags.push({ path, title })
      }
    },
    closeTag(path) {
      const index = this.visitedTags.findIndex(tag => tag.path === path)
      if (index === -1 || path === this.landingPath) {
        return
      }
      this.visitedTags.splice(index, 1)
      if (this.$route.path === path) {
        const fallback = this.visitedTags[index - 1] || this.visitedTags[index] || this.visitedTags[0]
        this.$router.push(fallback ? fallback.path : this.landingPath)
      }
    },
    async ensureCurrentUser() {
      if (this.isLoginPage || !this.hasToken || this.currentUser || this.syncingCurrentUser) {
        return
      }
      this.syncingCurrentUser = true
      const token = getAdminToken()
      try {
        const data = await http.get('/admin/api/auth/me')
        const user = data && data.user ? data.user : data
        if (user && token === getAdminToken()) {
          setAdminUser(user)
          const redirect = resolveAdminRouteRedirect(this.$route, user)
          if (redirect) await this.$router.replace(redirect)
          else this.addVisitedTag()
        }
      } catch (error) {
        if (error && error.message && error.message.indexOf('登录已失效') > -1) {
          return
        }
        this.$message.error((error && error.message) || '获取当前管理员信息失败')
      } finally {
        this.syncingCurrentUser = false
        this.syncAuthState()
      }
    },
    openPasswordDialog() {
      if (!this.canChangePassword) {
        this.$message.info('BBP统一账号的密码请在 PHIS 门户中修改')
        return
      }
      this.passwordDialogVisible = true
    },
    resetPasswordForm() {
      this.passwordSubmitting = false
      if (this.$refs.passwordFormRef) {
        this.$refs.passwordFormRef.resetFields()
      } else {
        this.passwordForm = {
          oldPassword: '',
          newPassword: '',
          confirmPassword: ''
        }
      }
    },
    submitPasswordForm() {
      this.$refs.passwordFormRef.validate(async valid => {
        if (!valid) {
          return
        }
        if (this.passwordForm.newPassword.length < 6) {
          this.$message.error('新密码至少 6 位')
          return
        }
        if (this.passwordForm.newPassword !== this.passwordForm.confirmPassword) {
          this.$message.error('两次输入的新密码不一致')
          return
        }
        if (this.passwordForm.oldPassword === this.passwordForm.newPassword) {
          this.$message.error('新密码不能与当前密码相同')
          return
        }

        this.passwordSubmitting = true
        try {
          await http.put('/admin/api/auth/password', {
            oldPassword: this.passwordForm.oldPassword,
            newPassword: this.passwordForm.newPassword,
            confirmPassword: this.passwordForm.confirmPassword
          })
          this.$message.success('密码修改成功')
          this.passwordDialogVisible = false
        } catch (error) {
          this.$message.error((error && error.message) || '密码修改失败')
        } finally {
          this.passwordSubmitting = false
        }
      })
    },
    async handleLogout() {
      this.passwordDialogVisible = false
      try {
        await http.post('/admin/api/auth/logout')
      } catch (error) {
        // 无状态退出时允许忽略接口失败。
      }
      clearAdminAuth()
      this.visitedTags = []
      this.$router.replace('/login')
    }
  }
}
</script>

<style scoped>
.app-root {
  min-height: 100vh;
}
</style>
