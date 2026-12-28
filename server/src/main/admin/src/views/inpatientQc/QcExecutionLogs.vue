<script>
import '../../styles/qc-log.css'
import '../../styles/qc-workbench.css'
import api from '../../api/inpatientQc'
import './workbench.css'
import { AdminFilterBar, AdminPagination, CodeTag, StatusPill } from '../../components/ui'
import QcExecutionDetail from './QcExecutionDetail.vue'

export default {
  name: 'QcExecutionLogs',
  components: { AdminFilterBar, AdminPagination, CodeTag, StatusPill, QcExecutionDetail },
  props: { embedded: Boolean, simulation: Boolean, admissionId: String, refresh: Number },
  data() {
    return {
      simulated: this.simulation, available: this.embedded, keyword: '', status: '', current: 1, size: 10, total: 0, rows: [],
      selectedId: '', loading: false, error: '', sequence: 0
    }
  },
  computed: {
    title() {
      return this.admissionId ? '本次住院的执行日志' : 'AI 住院病历质控日志'
    }
  },
  watch: {
    admissionId() {
      this.selectedId = this.keyword = ''
      this.rows = []
      this.total = 0
      this.search()
    },
    refresh: 'load'
  },
  created() { this.load() },
  beforeDestroy() { this.sequence++ },
  methods: {
    reset() { this.keyword = this.status = ''; this.search() },
    search() { this.current = 1; this.load() },
    async load() {
      const seq = ++this.sequence
      this.loading = true
      this.error = ''
      try {
        if (!this.available) {
          const session = await api.session()
          if (seq !== this.sequence) return
          if (!session.enabled) { this.error = '当前服务未开放住院质控'; return }
          this.simulated = session.simulation
          this.available = true
        }
        const page = await api.executionLogs({
          admissionId: this.admissionId || undefined, keyword: this.keyword.trim(), status: this.status,
          current: this.current, size: this.size
        })
        if (seq !== this.sequence) return
        this.rows = page.records
        this.total = page.total
        if (!page.records.length && this.current > 1) this.search()
      } catch (e) {
        if (seq !== this.sequence) return
        this.error = e.message
        this.rows = []
        this.total = 0
      } finally { if (seq === this.sequence) this.loading = false }
    },
    open(row) {
      this.selectedId = row.executionId
    }
  }
}
</script>

<template>
  <qc-execution-detail v-if="selectedId" :execution-id="selectedId" :simulation="simulated" @close="selectedId = ''" />
  <div v-else class="page-surface qc-log-page ipqc" :class="{ 'ipqc-embedded-logs': embedded }">
    <admin-filter-bar>
      <div class="qc-log-page__filters">
        <el-button v-if="embedded" size="small" icon="el-icon-arrow-left" @click="$emit('close')">{{ admissionId ? '返回病历' : '返回工作台' }}</el-button>
        <div v-if="admissionId"><span class="filter-label">本次住院编号</span><code-tag :value="admissionId" /></div>
        <div v-else>
          <label for="ipqc-log-patient" class="filter-label">患者姓名 / 住院号</label>
          <el-input id="ipqc-log-patient" v-model="keyword" size="small" clearable placeholder="搜索患者或住院号…" @keyup.enter.native="search" />
        </div>
        <div>
          <label for="ipqc-log-status" class="filter-label">执行状态</label>
          <el-select id="ipqc-log-status" v-model="status" clearable size="small" placeholder="全部状态">
            <el-option v-for="value in ['成功', '部分成功', '失败']" :key="value" :label="value" :value="value" />
          </el-select>
        </div>
        <div class="qc-log-page__actions">
          <el-button type="primary" size="small" @click="search">查询</el-button>
          <el-button size="small" @click="reset">重置</el-button>
        </div>
      </div>
    </admin-filter-bar>
    <section class="page-section page-section--table" :aria-label="title">
      <div class="page-section__header">
        <h2 class="page-section__title">{{ title }}</h2>
        <span class="page-section__meta">{{ simulated ? '模拟环境 · ' : '' }}仅供复核，不定级、不回写</span>
      </div>
      <p class="qc-log-page__hint">仅显示本人的执行记录，按完成时间倒序排列。详情保留执行当时的结果。</p>
      <div v-if="error" role="alert">
        <el-alert type="error" :title="error" show-icon :closable="false" />
        <el-button size="small" @click="load">重试</el-button>
      </div>
      <el-table v-else v-loading="loading" :data="rows" row-key="executionId" aria-label="住院质控日志列表" @row-click="open"
        :empty-text="error ? '日志加载失败，请刷新' : keyword || status ? '没有匹配的执行记录' : '暂无执行日志，质控结束后将在这里显示'">
        <el-table-column label="开始时间 / 耗时" min-width="168">
          <template #default="{row}">{{ row.startedAt }}<br><span class="ipqc-muted">{{ row.durationMs }} ms</span></template>
        </el-table-column>
        <el-table-column label="患者 / 住院号" min-width="123">
          <template #default="{row}">{{ row.name || '—' }}<br><code-tag :value="row.inpatientNo || row.admissionId" /></template>
        </el-table-column>
        <el-table-column label="执行方式" min-width="116">
          <template #default="{row}">{{ row.operation }}<br><span class="ipqc-muted">{{ row.batch ? '批量 · ' : '' }}修订 {{ row.revision }}</span></template>
        </el-table-column>
        <el-table-column label="执行人" prop="actor" min-width="100" />
        <el-table-column label="完成 / 失败（份）" width="134" align="center">
          <template #default="{row}">{{ row.completed }} / <span :class="{ 'ipqc-warn': row.failed }">{{ row.failed }}</span></template>
        </el-table-column>
        <el-table-column label="执行状态" width="110">
          <template #default="{row}">
            <status-pill :tone="row.status === '成功' ? 'success' : row.status === '失败' ? 'danger' : 'warning'">{{ row.status }}</status-pill>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="100" align="center" fixed="right">
          <template #default="{row}">
            <el-button type="text" size="small" @click.stop="open(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="page-footer">
        <admin-pagination :current.sync="current" :size.sync="size" :total="total" @change="load" />
      </div>
    </section>
  </div>
</template>

<style scoped>
.ipqc-embedded-logs { min-height: 0; overflow: auto; flex: 1; }
.ipqc-embedded-logs > section { flex-shrink: 0; }
.qc-log-page :deep(.el-table__row) { cursor: pointer; }
</style>
