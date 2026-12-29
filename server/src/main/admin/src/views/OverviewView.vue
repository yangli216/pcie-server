<template>
  <div class="page-surface overview-page">
    <section class="page-section overview-summary">
      <div class="overview-actions">
        <h2 class="section-title">平台资源</h2>
        <el-button type="primary" icon="el-icon-refresh" @click="loadData">刷新</el-button>
        <router-link class="el-button el-button--default overview-link-button" to="/users">
          <i class="el-icon-user" aria-hidden="true"></i>
          <span>用户管理</span>
        </router-link>
      </div>
      <div class="overview-grid" v-loading="loading">
        <metric-card
          v-for="item in statCards"
          :key="item.key"
          :label="item.label"
          :value="item.value"
          clickable
          :to="item.path"
        />
      </div>
    </section>

    <section class="page-section page-section--padded quick-panel">
      <h2 class="section-title">快速入口</h2>
      <div class="quick-links">
        <router-link
          v-for="item in quickLinks"
          :key="item.path"
          class="quick-link"
          :to="item.path"
        >
          <span>{{ item.label }}</span>
          <i class="el-icon-arrow-right quick-link__arrow" aria-hidden="true"></i>
        </router-link>
      </div>
    </section>
  </div>
</template>

<script>
import http from '../api/http'
import { MetricCard } from '../components/ui'
import { adminPageMeta } from '../router/navigation'

const statDefinitions = [
  { key: 'regionCount', path: '/regions' },
  { key: 'orgCount', path: '/orgs' },
  { key: 'deviceCount', path: '/devices' },
  { key: 'configCount', path: '/configs' },
  { key: 'symptomTemplateCount', path: '/symptom-templates' },
  { key: 'logCount', path: '/logs' }
]

export default {
  components: {
    MetricCard
  },
  data() {
    return {
      loading: false,
      stats: {},
      quickLinks: ['/users', '/roles', '/configs', '/symptom-templates', '/logs']
        .map(path => ({ path, label: adminPageMeta(path).title }))
    }
  },
  computed: {
    statCards() {
      return statDefinitions.map(item => ({
        key: item.key,
        label: adminPageMeta(item.path).title,
        path: item.path,
        value: this.normalizeCount(this.stats[item.key])
      }))
    }
  },
  mounted() {
    this.loadData()
  },
  methods: {
    normalizeCount(value) {
      const numberValue = Number(value)
      return Number.isFinite(numberValue) ? numberValue : 0
    },
    async loadData() {
      this.loading = true
      try {
        this.stats = await http.get('/admin/api/stats/overview')
      } catch (error) {
        this.$message.error((error && error.message) || '加载失败')
      } finally {
        this.loading = false
      }
    }
  }
}
</script>

<style scoped>
.overview-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  flex-wrap: wrap;
}

.overview-actions .section-title {
  margin-right: auto;
}

.overview-actions .overview-link-button {
  margin-left: 0;
}

.overview-link-button {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  text-decoration: none;
}

.overview-summary {
  overflow: hidden;
}

.overview-grid {
  grid-template-columns: repeat(3, minmax(0, 1fr));
  border-width: 1px 0 0;
  border-radius: 0;
}

.quick-panel {
  display: grid;
  gap: 12px;
}

.section-title {
  margin: 0;
}

.quick-links {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
}

.quick-link {
  height: 38px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 0 12px;
  border-radius: var(--radius-control);
  background: var(--background-color-base);
  color: var(--color-text-regular);
  font-size: 13px;
  text-decoration: none;
}

.quick-link:hover {
  background: var(--color-primary-soft);
  color: var(--color-primary-hover);
}

.quick-link__arrow {
  color: var(--color-text-secondary);
  font-size: 12px;
}

@media (max-width: 960px) {
  .overview-grid,
  .quick-links {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

</style>
