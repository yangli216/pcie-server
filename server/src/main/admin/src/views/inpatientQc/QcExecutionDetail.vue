<script>
import api from '../../api/inpatientQc'
import QcDocumentScore from './QcDocumentScore.vue'
import { CodeTag, StatusPill } from '../../components/ui'

export default {
  name: 'QcExecutionDetail',
  components: { CodeTag, StatusPill, QcDocumentScore },
  props: { executionId: { type: String, required: true } },
  data() { return { detail: null, error: '', loading: false, sequence: 0 } },
  computed: {
    row() { return this.detail.summary },
    result() { return this.detail.result },
    documents() {
      return this.detail.documents.map(doc => ({
        ...doc,
        findings: doc.checks.filter(c => c.defect || c.verdict === '待核实').length
      }))
    }
  },
  watch: { executionId: 'load' },
  created() { this.load() },
  beforeDestroy() { this.sequence++ },
  methods: {
    async load() {
      const seq = ++this.sequence
      this.detail = null
      this.error = ''
      this.loading = true
      try {
        const detail = await api.executionLog(this.executionId)
        if (seq === this.sequence) this.detail = detail
      } catch (e) { if (seq === this.sequence) this.error = e.message }
      finally { if (seq === this.sequence) this.loading = false }
    }
  }
}
</script>

<template>
  <section v-loading="loading" class="execution-detail">
    <div v-if="error" role="alert">
      <el-alert :title="error" type="error" show-icon :closable="false" />
      <el-button type="text" @click="load">重新加载详情</el-button>
    </div>
    <template v-if="detail">
      <div class="ipqc-bar">
        <strong v-if="row.name">{{ row.name }}</strong>
        <code-tag v-if="row.inpatientNo" :value="row.inpatientNo" />
        <span>{{ row.batch ? '批量 · ' : '' }}{{ row.operation }}</span>
        <status-pill :tone="row.status === '成功' ? 'success' : row.status === '失败' ? 'danger' : 'warning'">{{ row.status }}</status-pill>
        <span class="ipqc-spacer" />
        <span>浙江省 2021 版 · 修订 {{ row.revision }}</span>
      </div>
      <p class="ipqc-muted">执行人 {{ row.actor }}　开始于 {{ row.startedAt }}　耗时 {{ row.durationMs }} ms</p>
      <el-alert v-if="detail.reason" :type="row.status === '失败' ? 'error' : 'warning'" :title="detail.reason" show-icon :closable="false" />
      <div v-if="result" class="ipqc-note ipqc-bar outcome">
        <strong>执行后整次结果</strong>
        <span>覆盖 {{ result.reviewed }} / {{ result.expected }} 份</span>
        <span>{{ result.unresolved }} 个问题</span>
        <span>{{ result.pending }} 项待核实</span>
        <span>试扣 {{ result.deductions }} 分</span>
        <span v-if="result.untested" class="ipqc-muted">{{ result.untested }} 条次未模拟</span>
      </div>
      <p v-else class="ipqc-muted">本次未发布质控结果。</p>
      <div class="ipqc-bar">
        <h3>本次执行文书</h3>
        <span class="ipqc-muted">判读完成 {{ row.completed }} 份 · 失败 {{ row.failed }} 份</span>
      </div>
      <p v-if="!documents.length" class="ipqc-muted">未进入文书判读。</p>
      <section v-for="doc in documents" :key="doc.documentId" class="ipqc-check">
        <details v-if="doc.checks.length" :open="documents.length === 1 || doc.findings > 0">
          <summary>
            <strong>{{ doc.type }}</strong> <code-tag :value="doc.documentId" />
            <span class="ipqc-muted">{{ doc.time || '无完成时间' }} · {{ doc.checks.length }} 条</span>
            <qc-document-score v-if="doc.score" :value="doc.score" />
            <span v-else-if="doc.findings" class="ipqc-warn"> · {{ doc.findings }} 条有问题或待核实</span>
          </summary>
          <div v-for="(check, index) in doc.checks" :key="index" class="clause"
            :class="{ flagged: check.defect || check.verdict === '待核实' }">
            <code-tag :value="check.clause" />
            <span>{{ check.label }}</span>
            <span>{{ check.verdict }}{{ check.defect ? ' · ' + check.defect : '' }}</span>
          </div>
        </details>
        <div v-else class="ipqc-bar">
          <strong>{{ doc.type }}</strong><code-tag :value="doc.documentId" />
          <span class="ipqc-muted">{{ doc.time || '无完成时间' }}</span>
          <span :class="{ 'ipqc-warn': doc.failure }">{{ doc.failure || '判读完成，结果未发布' }}</span>
        </div>
      </section>
      <div class="ipqc-muted identifiers">
        <span v-if="row.admissionId">住院编号 <code-tag :value="row.admissionId" /></span>
        <span>执行编号 <code-tag :value="row.executionId" /></span>
        <span v-if="detail.taskId">任务编号 <code-tag :value="detail.taskId" /></span>
      </div>
    </template>
  </section>
</template>

<style scoped>
.execution-detail { min-height: 145px; overflow-wrap: anywhere; }
.outcome { margin: 14px 0 8px; }
.execution-detail summary { padding: 6px 0; }
.execution-detail summary .code-tag { margin: 0 8px; }
.clause { display: grid; grid-template-columns: 58px minmax(0, 1fr) minmax(0, 1fr); gap: 10px;
  align-items: center; padding: 6px 12px; font-size: 13px; }
.clause .code-tag { justify-self: start; }
.clause.flagged { background: var(--color-warning-soft); color: #854f0b; }
.identifiers { display: flex; flex-wrap: wrap; gap: 8px 20px; margin-top: 16px; }
</style>
