<template>
  <div class="ipqc ipqc-workbench">
    <qc-execution-logs v-if="logsOpen" embedded :simulation="session.simulation" :admission-id="selectedId"
      :refresh="generation" @close="logsOpen = false" />
    <div v-show="!logsOpen" class="page-surface emr-qc-page">
      <el-alert v-if="error" type="error" :title="error" show-icon @close="error = ''" />
      <template v-if="session && session.enabled">
        <qc-task-progress v-if="task" :task="task" :visible.sync="taskDialogVisible" :loading="polling"
          :failed-to-load="pollFailed" :running="running" @refresh="poll" @retry="start(failures, { retry: true })" />
        <qc-standard v-if="standardOpen" class="ipqc-standards" :simulation="session.simulation"
          :can-edit="session.canEdit" :from-record="!!selectedId" @close="closeStandard" />
        <qc-record v-else-if="selectedId" :id="selectedId" :refresh="generation" :running="running"
          :simulation="session.simulation" @close="closeDetail" @start="start([selectedId], { row: $event })" @logs="logsOpen = true"
          @standard="standardOpen = true">
          <button v-if="task" type="button" class="emr-qc-page__task-summary" title="查看质控进度" @click="taskDialogVisible = true">
            {{ taskSummary }} <i class="el-icon-arrow-right" aria-hidden="true" />
          </button>
        </qc-record>
        <template v-else>
          <admin-filter-bar>
            <div class="filter-row">
              <div class="filter-item">
                <div class="filter-label">入院日期</div>
                <time-range-filter v-model="preset" :options="timeOptions" :date-from.sync="dateFrom" :date-to.sync="dateTo"
                  @input="changePreset" @custom-change="changeCustom" />
              </div>
              <div v-for="field in searchFields" :key="field.key" class="filter-item">
                <label :for="'qc-' + field.key" class="filter-label">{{ field.label }}</label>
                <el-input :id="'qc-' + field.key" v-model="filters[field.key]" size="small" clearable
                  :placeholder="field.placeholder || '输入关键词…'" @keyup.enter.native="search" />
              </div>
              <div v-for="field in options" :key="field.key" class="filter-item">
                <label :for="'qc-' + field.key" class="filter-label">{{ field.label }}</label>
                <el-select :id="'qc-' + field.key" v-model="filters[field.key]" :aria-label="field.label" size="small" clearable placeholder="全部">
                  <el-option v-for="opt in field.values" :key="opt" :label="opt" :value="opt" />
                </el-select>
              </div>
              <div class="filter-actions">
                <el-button size="small" type="primary" @click="search">查询</el-button>
                <el-button size="small" @click="reset">重置</el-button>
              </div>
            </div>
          </admin-filter-bar>
          <section class="page-section page-section--table emr-qc-page__list">
            <div class="page-section__header">
              <h2 class="page-section__title" :title="session.orgName">住院病历质控</h2>
              <div class="page-section__meta">
                <button v-if="task" type="button" class="emr-qc-page__task-summary" title="查看质控进度" @click="taskDialogVisible = true">
                  {{ taskSummary }} <i class="el-icon-arrow-right" aria-hidden="true" />
                </button>
                <strong v-if="session.simulation" class="ipqc-warn">模拟环境</strong>
                <el-button size="small" icon="el-icon-tickets" title="我的质控记录" @click="logsOpen = true">质控记录</el-button>
                <el-button size="small" icon="el-icon-notebook-2" @click="standardOpen = true">评分标准</el-button>
                <el-button size="small" icon="el-icon-magic-stick" :loading="starting" title="仅限已出院患者，每次最多选择 50 次住院"
                  :disabled="!selected.length || selected.length > 50 || running || loading" @click="start(selected)">
                  批量质控{{ selected.length ? '（' + selected.length + '）' : '' }}
                </el-button>
              </div>
            </div>
            <div class="emr-qc-page__table-body">
              <el-table v-loading="loading" height="100%" :data="rows" aria-label="住院病历质控列表"
                empty-text="当前条件下没有住院病历" @selection-change="select">
                <el-table-column type="selection" width="44" :selectable="selectable" />
                <el-table-column label="患者 / 住院号" min-width="146">
                  <template #default="{row}">
                    <div class="ipqc-pair">
                      <span>{{ row.record.name || '姓名未记录' }}</span>
                      <span v-if="row.record.inpatientNo">{{ row.record.inpatientNo }}</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column :label="session.simulation ? '科室 / 医生' : '科室 ID'" min-width="104">
                  <template #default="{row}">
                    <div class="ipqc-pair">
                      <span>{{ row.record.department || '未记录' }}</span>
                      <span v-if="row.record.doctor">{{ row.record.doctor }}</span>
                    </div>
                  </template>
                </el-table-column>
                <el-table-column label="住院状态" width="82">
                  <template #default="{row}"><status-pill :tone="row.record.stage === '已出院' ? 'success' : 'muted'" :label="row.record.stage" /></template>
                </el-table-column>
                <el-table-column label="入院时间" min-width="122" class-name="ipqc-time" prop="record.admitted" show-overflow-tooltip />
                <el-table-column label="出院时间" min-width="122" class-name="ipqc-time" show-overflow-tooltip>
                  <template #default="{row}">{{ row.record.discharged || (row.record.stage === '已出院' ? '时间未提供' : '--') }}</template>
                </el-table-column>
                <el-table-column label="质控状态" min-width="90">
                  <template #default="{row}">
                    <status-pill :tone="row.status === '已质控' ? 'success' : row.reviewed ? 'warning' : 'muted'" :label="row.status" />
                    <div v-if="row.draftCount" class="ipqc-warn">{{ row.draftCount }} 份草稿</div>
                    <div v-if="row.outdated" class="ipqc-warn">评分标准已更新</div>
                  </template>
                </el-table-column>
                <el-table-column label="已评文书" width="76" align="center">
                  <template #default="{row}">{{ row.reviewed }} 份</template>
                </el-table-column>
                <el-table-column label="问题" width="52">
                  <template #default="{row}">{{ row.reviewed ? row.issues : '--' }}</template>
                </el-table-column>
                <el-table-column label="操作" width="148" fixed="right">
                  <template #default="{row}">
                    <span class="emr-qc-page__row-actions">
                      <el-button type="text" size="small" @click="selectedId = row.record.admissionId">查看病历</el-button>
                      <el-button type="text" size="small" :title="stayAction(row).title" :disabled="running || !row.canAnalyze"
                        @click="start([row.record.admissionId], { row })">{{ stayAction(row).list }}</el-button>
                    </span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
            <div class="page-footer"><admin-pagination :current.sync="current" :size.sync="size" :total="total" @change="load" /></div>
          </section>
        </template>
      </template>
    </div>
  </div>
</template>
<script>
import '../styles/qc-workbench.css'
import api from '../api/inpatientQc'
import { AdminFilterBar, AdminPagination, StatusPill, TimeRangeFilter } from '../components/ui'
import { assistantLogDateRange } from '../utils/assistantLogDates'
import { oneYearAfter, qcTimeOptions } from '../utils/emrQcDateRange'
import { stayAction, taskConfirmation } from './inpatientQc/inpatientActions'
import QcTaskProgress from './inpatientQc/QcTaskProgress.vue'
import QcExecutionLogs from './inpatientQc/QcExecutionLogs.vue'
import QcRecord from './inpatientQc/QcRecord.vue'
import QcStandard from './inpatientQc/QcStandard.vue'
import './inpatientQc/workbench.css'

export default {
  name: 'InpatientQcView',
  components: { AdminFilterBar, AdminPagination, StatusPill, TimeRangeFilter, QcTaskProgress, QcRecord, QcStandard, QcExecutionLogs },
  data() {
    return {
      session: null, standardOpen: false, logsOpen: false, selectedId: '',
      preset: 'week', timeOptions: qcTimeOptions, dateFrom: '', dateTo: '', filters: {}, applied: {},
      fields: [{key: 'name', label: '患者姓名', placeholder: '姓名前缀…'}, {key: 'inpatientNo', label: '住院号', placeholder: '精确查询…'},
        {key: 'department', label: '科室'}, {key: 'doctor', label: '医生'}],
      options: [{key: 'stage', label: '住院状态', values: ['在院', '已出院']}, {key: 'status', label: '质控状态', values: ['待质控', '部分质控', '已质控', '另评', '暂无文书', '仅有佐证']}],
      rows: [], current: 1, size: 10, total: 0, selected: [], loading: false, error: '', sequence: 0,
      task: null, taskDialogVisible: false, polling: false, timer: null, starting: false, generation: 0, pollFailed: false, disposed: false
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
      if (this.pollFailed) return '进度待刷新'
      if (this.running) return '质控中'
      const labels = { interrupted: '任务中断', failed: '任务失败', partial: '部分完成' }
      return labels[this.task && this.task.status] || '任务完成'
    },
    taskSummary() {
      const { finished, total } = this.task
      return this.taskLabel + ' ' + finished + '/' + total +
        (this.failures.length ? ' · 需重试 ' + this.failures.length : '')
    },
    failures() { return Object.keys((this.task && this.task.failed) || {}) }
  },
  async created() {
    try {
      this.session = await api.session()
      if (!this.session.enabled) { this.error = '当前服务未开放住院质控'; return }
      if (this.disposed) return
      this.search()
      const task = await api.task()
      if (this.disposed || this.task || !task) return
      this.task = task
      if (task.running) this.poll()
    } catch (e) { this.error = e.message }
  },
  beforeDestroy() { this.disposed = true; clearTimeout(this.timer) },
  methods: {
    changePreset() { if (this.preset !== 'custom') this.search() },
    changeCustom() { if (this.dateFrom && this.dateTo) this.search() },
    search() {
      const { dateFrom: from, dateTo: to } = this.preset === 'custom' ? this : assistantLogDateRange(this.preset)
      if (!from || !to || from > to || to >= oneYearAfter(from)) {
        this.$message.warning('请选择有效的入院日期范围，最长一年')
        return
      }
      this.applied = { ...this.filters, from, to }
      this.current = 1
      this.load()
    },
    reset() { this.preset = 'week'; this.dateFrom = this.dateTo = ''; this.filters = {}; this.search() },
    closeDetail() { this.selectedId = ''; this.load() },
    closeStandard() { this.standardOpen = false; this.generation++; this.load() },
    select(rows) { this.selected = rows.map(row => row.record.admissionId) },
    selectable(row) { return Boolean(row.record.stage === '已出院' && row.canAnalyze) },
    async load() {
      const seq = ++this.sequence
      this.loading = true
      this.selected = []
      this.error = ''
      try {
        const page = await api.list({ ...this.applied, current: this.current, size: this.size })
        if (this.disposed || seq !== this.sequence) return
        this.rows = page.records
        this.total = page.total
        if (!page.records.length && this.current > 1) { this.current = 1; this.load() }
      } catch (e) { if (seq === this.sequence) { this.error = e.message; this.rows = []; this.total = 0 } }
      finally { if (seq === this.sequence) this.loading = false }
    },
    stayAction,
    async start(ids, { row, retry } = {}) {
      if (this.running || this.disposed) return
      this.starting = true
      try {
        const { title, message, confirmButtonText } = taskConfirmation(ids.length, { row, retry })
        await this.$confirm(message, title, { confirmButtonText })
        if (this.disposed || (this.task && this.task.running)) return
        this.task = await api.start(ids)
        if (this.disposed) return
        this.taskDialogVisible = true
        this.poll()
      } catch (e) { if (e.message) this.error = e.message }
      finally { this.starting = false }
    },
    async poll() {
      if (this.disposed || !this.task || this.polling) return
      clearTimeout(this.timer)
      const { taskId, running } = this.task
      this.polling = true
      this.pollFailed = false
      try {
        const result = await api.task(taskId)
        if (this.disposed || this.task.taskId !== taskId) return
        if (!result || result.taskId !== taskId) throw new Error('当前任务进度不可用，请重试')
        this.task = result
        if (result.running) this.timer = setTimeout(this.poll, 800)
        else if (running) { this.generation++; this.load() }
      } catch (e) {
        if (!this.disposed && this.task.taskId === taskId) { this.error = e.message; this.pollFailed = true }
      } finally {
        this.polling = false
        if (!this.disposed && this.task.taskId !== taskId && this.task.running) this.poll()
      }
    }
  }
}
</script>
