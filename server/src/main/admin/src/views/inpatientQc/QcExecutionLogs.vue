<script>
import api from '../../api/inpatientQc'
import { CodeTag, StatusPill } from '../../components/ui'
import QcExecutionDetail from './QcExecutionDetail.vue'

export default {
  name: 'QcExecutionLogs',
  components: { CodeTag, StatusPill, QcExecutionDetail },
  props: { simulation: Boolean, admissionId: String, refresh: Number },
  data() {
    return {
      keyword: '', status: '', current: 1, size: 10, total: 0, rows: [],
      selectedId: '', loading: false, error: '', sequence: 0
    }
  },
  computed: {
    title() {
      if (this.selectedId) return '质控执行详情'
      return this.admissionId ? '本次住院的执行日志' : '病历质控执行日志'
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
    search() { this.current = 1; this.load() },
    async load() {
      const seq = ++this.sequence
      this.loading = true
      this.error = ''
      try {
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
      this.$nextTick(() => this.$refs.back?.$el.focus())
    }
  }
}
</script>

<template>
  <el-dialog :title="title" visible append-to-body width="min(1020px, 96vw)" top="6vh"
    class="ipqc execution-logs" @close="$emit('close')">
    <div slot="title" class="ipqc-bar">
      <el-button v-if="selectedId" ref="back" size="small" icon="el-icon-arrow-left" @click="selectedId = ''">返回日志</el-button>
      <strong class="el-dialog__title">{{ title }}</strong>
      <status-pill :tone="simulation ? 'warning' : 'success'">{{ simulation ? '模拟环境' : 'PHIS · AI 判读' }}</status-pill>
      <span v-if="!selectedId" class="ipqc-muted">仅显示本人执行记录 · 按完成时间倒序</span>
    </div>
    <qc-execution-detail v-if="selectedId" :execution-id="selectedId" />
    <section v-else>
      <div class="ipqc-bar log-filters">
        <code-tag v-if="admissionId" :value="admissionId" />
        <el-input v-else v-model="keyword" aria-label="患者或住院号" size="small" clearable prefix-icon="el-icon-search"
          placeholder="搜索患者或住院号…" @keyup.enter.native="search" @clear="search" />
        <el-select v-model="status" aria-label="执行状态" clearable size="small" placeholder="全部状态" @change="search">
          <el-option v-for="value in ['成功', '部分成功', '失败']" :key="value" :label="value" :value="value" />
        </el-select>
        <el-button v-if="!admissionId" type="primary" size="small" @click="search">查询</el-button>
        <span class="ipqc-spacer" />
        <el-button size="small" icon="el-icon-refresh" @click="load">刷新</el-button>
      </div>
      <el-alert v-if="error" type="error" :title="error" show-icon :closable="false" />
      <el-table v-loading="loading" :data="rows" row-key="executionId" :max-height="536" @row-click="open"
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
            <el-button type="text" class="log-action" @click.stop="open(row)">查看详情</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="page-footer">
        <admin-pagination :current.sync="current" :size.sync="size" :total="total" @change="load" />
      </div>
    </section>
  </el-dialog>
</template>

<style scoped>
.execution-logs :deep(.el-dialog__header) { padding-right: 54px; }
.execution-logs :deep(.el-dialog__body) { padding: 18px 22px; max-height: calc(88vh - 78px); overflow: auto; }
.execution-logs :deep(.el-table__row) { cursor: pointer; }
.execution-logs :deep(td.el-table__cell) { padding: 5px 0; }
.log-action { padding: 0 6px; }
.log-filters { margin-bottom: 10px; }
.log-filters .el-input { width: 215px; }
.log-filters .el-select { width: 124px; }
</style>
