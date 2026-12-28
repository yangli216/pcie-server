<template>
  <main class="login-page">
    <section class="login-shell" aria-labelledby="login-title">
      <div class="login-context">
        <div class="brand-row">
          <span class="brand-mark" aria-hidden="true">医</span>
          <div class="brand-copy">
            <h1 id="login-title">全医慧助（PCIE）</h1>
            <p>Primary Care Intelligent Expert</p>
          </div>
        </div>
        <div class="system-facts" aria-label="系统范围">
          <span>区域配置</span>
          <span>机构令牌</span>
          <span>安全审计</span>
        </div>
      </div>

      <div class="login-form-panel">
        <el-form
          ref="formRef"
          :model="form"
          :rules="rules"
          label-position="top"
          @submit.native.prevent="submitForm"
        >
          <h2 class="form-title">{{ canSwitchLogin ? '账号登录' : bbpMode ? 'BBP 统一账号登录' : '管理员登录' }}</h2>
          <segmented-switch
            v-if="canSwitchLogin"
            class="login-switch"
            role="group"
            aria-label="登录方式"
            :options="loginOptions"
            :value="useLocalAdmin"
            :disabled="submitting"
            @input="switchLogin"
          />
          <el-form-item v-if="bbpMode && tenantRequired" label="租户 ID" prop="tenantId">
            <el-input
              v-model.trim="form.tenantId"
              spellcheck="false"
              placeholder="输入 BBP 租户 ID…"
            />
          </el-form-item>
          <el-form-item label="账号" prop="username">
            <el-input
              v-model.trim="form.username"
              name="username"
              autocomplete="username"
              spellcheck="false"
              :placeholder="bbpMode ? '输入 BBP 统一账号…' : '输入 PCIE 本地管理员账号…'"
              @keyup.enter.native="submitForm"
            />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              name="password"
              type="password"
              show-password
              autocomplete="current-password"
              placeholder="输入登录密码…"
              @keyup.enter.native="submitForm"
            />
          </el-form-item>
          <el-button type="primary" class="submit-button" :loading="submitting" :disabled="!ready" @click="submitForm">
            {{ submitting ? '登录中…' : loginLabel }}
          </el-button>
        </el-form>
      </div>
    </section>
  </main>
</template>

<script>
import { isNavigationFailure, NavigationFailureType } from 'vue-router'
import http from '../api/http'
import { SegmentedSwitch } from '../components/ui'
import { defaultAdminLandingPath, resolveAdminRouteRedirect } from '../utils/access'
import { setAdminAuth } from '../utils/auth'
import { isPreloadFailure } from '../utils/pageLoad'

export default {
  components: { SegmentedSwitch },
  data() {
    return {
      submitting: false,
      ready: false,
      useLocalAdmin: false,
      loginOptions: [
        { value: false, label: 'BBP 统一账号' },
        { value: true, label: 'PCIE 本地管理员' }
      ],
      capabilities: { mode: 'local', bbpEnabled: false, tenantRequired: false, tenantId: '' },
      form: {
        username: '',
        password: '',
        tenantId: ''
      },
      rules: {
        username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
        password: [{ required: true, message: '请输入密码', trigger: 'blur' }],
        tenantId: [{ required: true, message: '请输入租户 ID', trigger: 'blur' }]
      }
    }
  },
  computed: {
    canSwitchLogin() {
      return this.capabilities.mode === 'bbp' && this.capabilities.localAdminEnabled === true
    },
    bbpMode() {
      return this.capabilities.mode === 'bbp' && !(this.canSwitchLogin && this.useLocalAdmin)
    },
    loginLabel() {
      if (!this.canSwitchLogin) return '登录'
      return this.bbpMode ? '使用 BBP 登录' : '使用本地管理员登录'
    },
    tenantRequired() {
      return Boolean(this.capabilities.tenantRequired)
    }
  },
  async mounted() {
    try {
      const data = await http.get('/admin/api/auth/capabilities')
      if (!data || !['bbp', 'local'].includes(data.mode)) throw new Error('读取登录配置失败')
      this.capabilities = data
      this.form.tenantId = this.capabilities.tenantId || ''
      this.ready = true
    } catch (error) {
      this.$message.error((error && error.message) || '读取登录配置失败')
    }
  },
  methods: {
    switchLogin(local) {
      if (!this.canSwitchLogin || this.submitting || local === this.useLocalAdmin) return
      this.useLocalAdmin = local
      this.form = { username: '', password: '', tenantId: this.capabilities.tenantId || '' }
      this.$refs.formRef.clearValidate()
    },
    async completeLogin(data) {
      if (!data || !data.token) {
        throw new Error('登录响应缺少 token')
      }
      const currentUser = data.user || null
      setAdminAuth({
        token: data.token,
        expiresAt: data.expiresAt,
        user: currentUser
      })
      const redirect = this.$route.query.redirect
      const requested = typeof redirect === 'string' && /^\/(?!\/)/.test(redirect)
        ? redirect : defaultAdminLandingPath(currentUser)
      const targetPath = resolveAdminRouteRedirect(this.$router.match(requested), currentUser) || requested
      try {
        await this.$router.replace(targetPath)
        this.$message.success('登录成功')
      } catch (error) {
        if (isPreloadFailure(error)) return
        const expectedRedirect = isNavigationFailure(error, NavigationFailureType.redirected)
        const duplicateNavigation = isNavigationFailure(error, NavigationFailureType.duplicated)
        if (!expectedRedirect && !duplicateNavigation) {
          throw error
        }
      }
    },
    async submitBbpLogin() {
      const data = await http.post('/admin/api/auth/bbp/login', {
        username: this.form.username,
        password: this.form.password,
        tenantId: this.form.tenantId || undefined
      })
      await this.completeLogin(data)
    },
    submitForm() {
      if (!this.ready || this.submitting) return
      this.$refs.formRef.validate(async valid => {
        if (!valid) {
          return
        }

        this.submitting = true
        try {
          if (this.bbpMode) {
            await this.submitBbpLogin()
            return
          }
          const data = await http.post('/admin/api/auth/login', {
            username: this.form.username,
            password: this.form.password
          })

          await this.completeLogin(data)
        } catch (error) {
          this.$message.error((error && error.message) || '登录失败，请检查账号或密码')
        } finally {
          this.submitting = false
        }
      })
    }
  }
}
</script>

<style scoped>
.login-switch {
  display: flex;
  height: 40px;
  margin-bottom: 20px;
}

.login-switch ::v-deep button {
  flex: 1;
  font-size: 14px;
  padding: 0 4px;
}

.login-switch ::v-deep button.active {
  color: var(--color-primary);
  box-shadow: 0 1px 3px rgba(27, 45, 55, 0.12);
}
.login-page {
  min-height: 100vh;
  display: grid;
  place-items: center;
  padding: 32px;
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.72), rgba(255, 255, 255, 0)),
    #eef1f5;
}

.login-shell {
  width: min(920px, 100%);
  display: grid;
  grid-template-columns: minmax(0, 1fr) 420px;
  min-height: 468px;
  overflow: hidden;
  border: 1px solid var(--border-color-base);
  border-radius: 8px;
  background: #fff;
  box-shadow: 0 16px 42px rgba(27, 45, 55, 0.08);
}

.login-context {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 40px;
  background:
    linear-gradient(180deg, rgba(29, 158, 117, 0.08), rgba(39, 100, 165, 0.06)),
    #f9fcfb;
  border-right: 1px solid var(--border-color-base);
}

.brand-row {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}

.brand-mark {
  width: 42px;
  height: 42px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  border-radius: 8px;
  background: var(--color-primary);
  color: #fff;
  font-size: 17px;
  font-weight: 500;
}

.brand-copy {
  min-width: 0;
}

.brand-copy h1 {
  margin: 0;
  color: var(--color-text-primary);
  font-size: 22px;
  font-weight: 500;
  line-height: 1.3;
  text-wrap: balance;
}

.brand-copy p {
  margin: 4px 0 0;
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.system-facts {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.system-facts span {
  display: inline-flex;
  align-items: center;
  min-height: 26px;
  padding: 0 10px;
  border: 1px solid var(--border-color-base);
  border-radius: 999px;
  background: #fff;
  color: var(--color-text-secondary);
  font-size: 12px;
}

.login-form-panel {
  display: flex;
  align-items: center;
  padding: 40px;
}

.login-form-panel ::v-deep .el-form {
  width: 100%;
}

.login-form-panel ::v-deep .el-input__inner {
  height: 40px;
  line-height: 40px;
  padding: 0 14px;
}

.form-title {
  margin: 0 0 24px;
  color: var(--color-text-primary);
  font-size: 20px;
  font-weight: 500;
}

.submit-button {
  width: 100%;
  height: 40px;
  margin-top: 8px;
}

@media (max-width: 820px) {
  .login-page {
    padding: 16px;
  }

  .login-shell {
    grid-template-columns: 1fr;
  }

  .login-context {
    min-height: 180px;
    padding: 28px 24px;
    border-right: none;
    border-bottom: 1px solid var(--border-color-base);
  }

  .login-form-panel {
    padding: 28px 24px;
  }
}
</style>
