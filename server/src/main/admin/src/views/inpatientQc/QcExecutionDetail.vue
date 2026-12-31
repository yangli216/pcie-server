<script>
import api from '../../api/inpatientQc'
import { reviewOrder } from './inpatientResults'
import QcDocumentScore from './QcDocumentScore.vue'
import { ChartPanel, CodeTag, StatusPill } from '../../components/ui'

export default {
  name: 'QcExecutionDetail',
  components: { ChartPanel, CodeTag, StatusPill, QcDocumentScore },
  props: { simulation: Boolean, executionId: { type: String, required: true } },
  data() { return { detail: null, error: '', loading: false, sequence: 0 } },
  computed: {
    row() { return this.detail.summary },
    result() { return this.detail.result },
    documents() {
      return this.detail.documents.map(doc => ({
        ...doc,
        checks: reviewOrder(doc.checks),
        findings: doc.checks.filter(c => c.defect || c.verdict === '待核实').length
      }))
    }
  },
  watch: { executionId: 'load' },
  created() { this.load() },
  mounted() { this.$refs.back.$el.focus() },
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
  <div class="page-surface emr-qc-page ipqc ipqc-log-detail">
    <section v-loading="loading" class="emr-qc-page__detail" aria-label="住院质控日志详情">
      <div class="emr-qc-page__bar">
        <el-button ref="back" size="small" icon="el-icon-arrow-left" @click="$emit('close')">返回列表</el-button>
        <h1>质控记录详情</h1>
        <span class="ipqc-muted">{{ simulation ? '模拟环境 · ' : '' }}质控时的结果 · 只读</span>
      </div>
      <div v-if="error" role="alert">
        <el-alert :title="error" type="error" show-icon :closable="false" />
        <el-button type="text" @click="load">重新加载</el-button>
      </div>
      <template v-if="detail">
        <div class="page-section page-section--padded emr-qc-page__meta">
          <div><span>患者</span><strong>{{ row.name || '未记录' }}</strong></div>
          <div><span>住院号</span><strong>{{ row.inpatientNo || '未记录' }}</strong></div>
          <div><span>执行方式</span><strong>{{ row.batch ? '批量 · ' : '' }}{{ row.operation }}</strong></div>
          <div><span>执行人</span><strong>{{ row.actor }}</strong></div>
          <div><span>开始时间</span><strong>{{ row.startedAt }}</strong></div>
          <div><span>耗时</span><strong>{{ row.durationMs }} ms</strong></div>
        </div>
        <el-alert v-if="detail.reason" :type="row.status === '失败' ? 'error' : 'warning'" :title="detail.reason" show-icon :closable="false" />
        <div class="emr-qc-page__columns">
          <chart-panel title="本次质控的文书" class="emr-qc-page__panel">
            <span slot="actions" class="ipqc-muted">判读完成 {{ row.completed }} 份 · 失败 {{ row.failed }} 份</span>
            <div class="emr-qc-page__panel-body" tabindex="0" aria-label="执行文书与条款">
              <p v-if="!documents.length" class="ipqc-muted">未进入文书判读。</p>
              <section v-for="doc in documents" :key="doc.documentId" class="ipqc-check">
                <details v-if="doc.checks.length" :open="documents.length === 1 || doc.findings > 0">
                  <summary>
                    <strong>{{ doc.type }}</strong>
                    <status-pill v-if="doc.state === '草稿'" tone="warning">草稿</status-pill>
                    <code-tag :value="doc.documentId" />
                    <div class="ipqc-muted">{{ doc.time || '无完成时间' }} · {{ doc.checks.length }} 条</div>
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
                  <strong>{{ doc.type }}</strong>
                  <status-pill v-if="doc.state === '草稿'" tone="warning">草稿</status-pill>
                  <code-tag :value="doc.documentId" />
                  <span class="ipqc-muted">{{ doc.time || '无完成时间' }}</span>
                  <span :class="{ 'ipqc-warn': doc.failure }">{{ doc.failure || '判读完成，结果未发布' }}</span>
                </div>
              </section>
            </div>
          </chart-panel>
          <chart-panel title="质控后的住院汇总" class="emr-qc-page__panel">
            <status-pill slot="actions" :tone="row.status === '成功' ? 'success' : row.status === '失败' ? 'danger' : 'warning'">{{ row.status }}</status-pill>
            <div class="emr-qc-page__panel-body" tabindex="0" aria-label="质控后的住院汇总">
              <div v-if="result" class="snapshot">
                <div class="ipqc-bar">
                  <span>试扣 <strong>{{ result.deductions }}</strong> 分</span>
                  <span>问题 <b>{{ result.unresolved }}</b></span>
                  <span>待核实 <b>{{ result.pending }}</b></span>
                </div>
                已质控 {{ result.reviewed }} 份<span v-if="result.untested"> · {{ result.untested }} 条次未模拟</span>
              </div>
              <p v-else class="ipqc-muted">本次未发布质控结果。</p>
              <p>浙江省 2021 版 · 修订 {{ row.revision }}</p>
              <p v-if="row.admissionId">住院编号 <code-tag :value="row.admissionId" /></p>
              <p>执行编号 <code-tag :value="row.executionId" /></p>
              <p v-if="detail.taskId">任务编号 <code-tag :value="detail.taskId" /></p>
            </div>
          </chart-panel>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.snapshot { padding-bottom: 8px; border-bottom: 1px solid var(--border-color-base); font-size: 12px; color: var(--color-text-secondary); }
.snapshot .ipqc-bar { align-items: baseline; }
.snapshot strong, .snapshot b { font-size: 16px; color: var(--color-text-primary); }
.snapshot strong { font-size: 30px; line-height: 1.1; }
.clause { display: grid; grid-template-columns: 58px minmax(0, 1fr) minmax(0, 1fr); gap: 10px;
  align-items: center; padding: 6px 12px; font-size: 13px; }
.clause .code-tag { justify-self: start; }
.clause.flagged { background: var(--color-warning-soft); color: #854f0b; }
</style>
