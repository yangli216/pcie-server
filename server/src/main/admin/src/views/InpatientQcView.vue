<template>
  <div class="page-surface ipqc">
    <el-alert v-if="error" type="error" :title="error" show-icon @close="error = ''" />
    <template v-if="session && session.enabled">
      <div class="ipqc-bar">
        <strong>{{ session.orgName }} · 浙江省 2021 版</strong>
        <status-pill :tone="session.simulation ? 'warning' : 'success'">{{ session.simulation ? '模拟环境' : 'PHIS · AI 判读' }}</status-pill>
        <span class="ipqc-muted">{{ session.simulation ? '合成病历 · 预设判读' : '仅供复核 · 结果按版本保存' }} · 不定级，不回写</span>
        <span class="ipqc-spacer" />
        <el-button v-if="!standardOpen" size="small" icon="el-icon-tickets" @click="logsOpen = true">执行日志</el-button>
        <el-button v-if="!standardOpen" size="small" icon="el-icon-notebook-2" @click="standardOpen = true">评分标准</el-button>
      </div>
      <qc-execution-logs v-if="logsOpen" :simulation="session.simulation" :admission-id="selectedId" :refresh="generation" @close="logsOpen = false" />
      <qc-standard v-if="standardOpen" :simulation="session.simulation" :can-edit="session.canEdit" @close="closeStandard" />
      <template v-else>
        <div v-if="task" class="ipqc-bar task" role="status">
          <status-pill :tone="failures.length ? 'warning' : 'success'">{{ taskLabel }}</status-pill>
          已处理 {{ task.finished }} / {{ task.total }} 次住院
          <span v-for="id in failures" :key="id">{{ id }} · {{ task.failed[id] }}</span>
          <el-button v-if="failures.length" type="text" :disabled="running" @click="start(failures)">{{ task.status === 'interrupted' ? '重试未完成项' : '重试失败项' }}</el-button>
          <el-button v-if="pollFailed" type="text" @click="poll">刷新进度</el-button>
          <el-button v-if="!running" type="text" @click="task = null">收起</el-button>
        </div>
        <qc-record v-if="selectedId" :id="selectedId" :refresh="generation" :running="running"
          @close="closeDetail" @start="start([selectedId])" />
        <div v-else>
          <admin-filter-bar>
            <div class="filter-row">
              <div class="filter-item">
                <span class="filter-label">入院日期</span>
                <el-date-picker v-model="dates" type="daterange" size="small" value-format="yyyy-MM-dd"
                  start-placeholder="开始日期" end-placeholder="结束日期" range-separator="至" :clearable="false" />
              </div>
              <div v-for="field in searchFields" :key="field.key" class="filter-item">
                <label :for="'qc-' + field.key" class="filter-label">{{ field.label }}</label>
                <el-input :id="'qc-' + field.key" v-model="filters[field.key]" size="small" clearable
                  :placeholder="field.placeholder || '输入关键词…'" @keyup.enter.native="search" />
              </div>
              <div v-for="field in options" :key="field.key" class="filter-item">
                <span class="filter-label">{{ field.label }}</span>
                <el-select v-model="filters[field.key]" :aria-label="field.label" size="small" clearable placeholder="全部">
                  <el-option v-for="opt in field.values" :key="opt" :label="opt" :value="opt" />
                </el-select>
              </div>
              <div class="filter-actions">
                <el-button size="small" type="primary" @click="search">查询</el-button>
                <el-button size="small" @click="reset">重置</el-button>
              </div>
            </div>
          </admin-filter-bar>
          <section class="page-section page-section--table">
            <div class="page-section__header">
              <div class="ipqc-bar">
                <h1 class="page-section__title">住院病历</h1>
                <span class="ipqc-muted">共 {{ total }} 次住院 · 仅已出院记录可批量质控</span>
              </div>
              <el-button size="small" type="primary" :disabled="!selected.length || selected.length > 50 || running"
                @click="start(selected)">批量质控（{{ selected.length }}）</el-button>
            </div>
            <el-table v-loading="loading" :data="rows" empty-text="所选条件下暂无住院记录" @selection-change="select">
              <el-table-column type="selection" width="44" :selectable="selectable" />
              <el-table-column label="患者 / 住院号" min-width="130">
                <template #default="{row}">{{ row.record.name }}<br><code-tag :value="row.record.inpatientNo" /></template>
              </el-table-column>
              <el-table-column :label="session.simulation ? '科室 / 医生' : '科室 ID'" min-width="110">
                <template #default="{row}">{{ row.record.department }}<template v-if="row.record.doctor"><br><span class="ipqc-muted">{{ row.record.doctor }}</span></template></template>
              </el-table-column>
              <el-table-column label="入院 / 出院" min-width="158">
                <template #default="{row}">{{ row.record.admitted }}<br><span class="ipqc-muted">{{ row.record.discharged || (row.record.stage === '已出院' ? '出院时间未提供' : row.record.stage) }}</span></template>
              </el-table-column>
              <el-table-column label="阶段" width="86" prop="record.stage" />
              <el-table-column label="质控状态" min-width="138">
                <template #default="{row}">
                  <status-pill :tone="row.status === '已质控' ? 'success' : row.reviewed ? 'warning' : 'muted'">{{ row.status }}</status-pill>
                  <span v-if="row.expected">{{ row.reviewed }}/{{ row.expected }}</span>
                  <div v-if="row.draftCount" class="ipqc-warn">{{ row.draftCount }} 份草稿待定稿</div>
                  <div v-if="row.outdated" class="ipqc-warn">评分标准已更新</div>
                </template>
              </el-table-column>
              <el-table-column label="问题" width="70">
                <template #default="{row}">{{ row.reviewed ? row.issues : '—' }}</template>
              </el-table-column>
              <el-table-column label="操作" width="178" fixed="right">
                <template #default="{row}">
                  <el-button type="text" @click="selectedId = row.record.admissionId">查看</el-button>
                  <el-button type="text" :disabled="running || !row.canAnalyze" @click="start([row.record.admissionId])">{{ row.canResume ? '补评文书' : row.reviewed ? '重新质控' : '整次质控' }}</el-button>
                </template>
              </el-table-column>
            </el-table>
            <div class="page-footer"><admin-pagination :current.sync="current" :size.sync="size" :total="total" @change="load" /></div>
          </section>
        </div>
      </template>
    </template>
  </div>
</template>

<script>
import api from '../api/inpatientQc'
import { AdminFilterBar, CodeTag, StatusPill } from '../components/ui'
import QcExecutionLogs from './inpatientQc/QcExecutionLogs.vue'
import QcRecord from './inpatientQc/QcRecord.vue'
import QcStandard from './inpatientQc/QcStandard.vue'
import './inpatientQc/workbench.css'

function lastWeek() {
  const date = new Date()
  const local = () => [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-')
  const end = local()
  date.setDate(date.getDate() - 6)
  return [local(), end]
}

export default {
  name: 'InpatientQcView',
  components: { AdminFilterBar, CodeTag, StatusPill, QcRecord, QcStandard, QcExecutionLogs },
  data() {
    return {
      session: null, standardOpen: false, logsOpen: false, selectedId: '', dates: lastWeek(), filters: {},
      fields: [{key: 'name', label: '患者', placeholder: '姓名前缀…'}, {key: 'inpatientNo', label: '住院号', placeholder: '精确查询…'},
        {key: 'department', label: '科室'}, {key: 'doctor', label: '医生'}],
      options: [{key: 'stage', label: '阶段', values: ['在院', '已出院']}, {key: 'status', label: '质控状态', values: ['待质控', '部分质控', '已质控', '另评', '暂无文书', '仅有佐证', '仅有草稿']}],
      rows: [], current: 1, size: 10, total: 0, selected: [], loading: false, error: '', sequence: 0,
      task: null, timer: null, starting: false, generation: 0, pollFailed: false, disposed: false
    }
  },
  computed: {
    searchFields() {
      if (!this.session || this.session.simulation) return this.fields
      return this.fields.filter(field => field.key !== 'doctor').map(field =>
        field.key === 'department' ? { ...field, label: '科室 ID' } : field)
    },
    running() { return this.starting || Boolean(this.task && this.task.running) },
    taskLabel() {
      if (this.running) return '质控中'
      const labels = { interrupted: '任务中断', failed: '任务失败', partial: '部分完成' }
      return labels[this.task && this.task.status] || '任务完成'
    },
    failures() { return Object.keys((this.task && this.task.failed) || {}) }
  },
  async created() {
    try {
      this.session = await api.session()
      if (!this.session.enabled) { this.error = '当前服务未开放住院质控'; return }
      this.load()
      const task = await api.task()
      if (this.disposed || this.task || !task) return
      this.task = task
      if (task.running) this.poll()
    } catch (e) { this.error = e.message }
  },
  beforeDestroy() { this.disposed = true; clearTimeout(this.timer) },
  methods: {
    search() { this.current = 1; this.load() },
    reset() { this.dates = lastWeek(); this.filters = {}; this.search() },
    closeDetail() { this.selectedId = ''; this.load() },
    closeStandard() { this.standardOpen = false; this.generation++; this.load() },
    select(rows) { this.selected = rows.map(row => row.record.admissionId) },
    selectable(row) { return Boolean(row.record.stage === '已出院' && row.canAnalyze) },
    async load() {
      const seq = ++this.sequence
      this.loading = true
      this.selected = []
      try {
        const page = await api.list({ ...this.filters, from: this.dates[0], to: this.dates[1], current: this.current, size: this.size })
        if (seq !== this.sequence) return
        this.rows = page.records
        this.total = page.total
        if (!page.records.length && this.current > 1) this.search()
      } catch (e) { if (seq === this.sequence) { this.error = e.message; this.rows = []; this.total = 0 } }
      finally { if (seq === this.sequence) this.loading = false }
    },
    async start(ids) {
      if (this.running) return
      this.starting = true
      try {
        await this.$confirm('将按当前标准试评 ' + ids.length + ' 次住院，同版有待评文书时仅补评，其余整次重评并重置复核决定。操作记录保留。', '整次质控', { confirmButtonText: '开始质控' })
        this.task = await api.start(ids)
        this.poll()
      } catch (e) { if (e.message) this.error = e.message }
      finally { this.starting = false }
    },
    async poll() {
      this.pollFailed = false
      try {
        const result = await api.task(this.task.taskId)
        if (this.disposed) return
        this.task = result
        if (result.running) this.timer = setTimeout(this.poll, 800)
        else { this.generation++; this.load() }
      } catch (e) { this.error = e.message; this.pollFailed = true }
    }
  }
}
</script>
