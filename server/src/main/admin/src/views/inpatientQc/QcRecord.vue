<template>
  <section v-loading="busy" class="emr-qc-page__detail" aria-label="住院病历详情与质控结果">
    <div class="emr-qc-page__bar">
      <el-button size="small" icon="el-icon-arrow-left" @click="$emit('close')">返回列表</el-button>
      <h1>住院病历详情</h1>
      <strong v-if="simulation" class="ipqc-warn">模拟环境</strong>
      <div class="emr-qc-page__bar-actions">
        <slot />
        <el-button size="small" icon="el-icon-tickets" @click="$emit('logs')">执行日志</el-button>
        <el-button size="small" icon="el-icon-notebook-2" @click="$emit('standard')">评分标准</el-button>
        <el-button v-if="canAnalyze" size="small" icon="el-icon-document-checked"
          :disabled="running || busy || detail.row.outdated" @click="analyze">{{ reviewed ? '单份重新质控' : '单份质控' }}</el-button>
        <el-button size="small" type="primary" icon="el-icon-magic-stick"
          :disabled="!detail || running || busy || !detail.row.canAnalyze" @click="$emit('start')">
          {{ detail && detail.row.canResume ? '补评待评文书' : result ? '整次重新质控' : '整次质控' }}
        </el-button>
      </div>
    </div>
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <template v-if="detail">
      <div class="page-section page-section--padded emr-qc-page__meta">
        <div><span>患者</span><strong>{{ record.name || '未记录' }}</strong></div>
        <div><span>住院号</span><strong>{{ record.inpatientNo || '未记录' }}</strong></div>
        <div><span>{{ simulation ? '科室 / 医生' : '科室 ID' }}</span><strong>{{ [record.department, record.doctor].filter(Boolean).join(' / ') || '未记录' }}</strong></div>
        <div><span>住院状态</span><strong>{{ record.stage }}</strong></div>
        <div><span>入院时间</span><strong>{{ record.admitted || '未记录' }}</strong></div>
        <div><span>出院时间</span><strong>{{ endTime }}</strong></div>
      </div>
      <div class="emr-qc-page__columns ipqc-columns" :class="{ 'directory-visible': directoryOpen && entries.length, 'show-overview': overview }">
        <qc-document-directory v-if="entries.length" v-show="directoryOpen" ref="directory"
          :entries="entries" :active-id="doc && doc.id" :overview="overview"
          @choose="choose" @overview="showOverview" @close="directoryOpen = false" />
        <chart-panel v-if="overview" title="病历总览" class="emr-qc-page__panel ipqc-overview">
          <div slot="actions" class="ipqc-controls">
            <el-button v-if="!directoryOpen" size="mini" icon="el-icon-s-fold" @click="openDirectory">文书目录</el-button>
            <el-button size="mini" icon="el-icon-reading" @click="overview = false">返回正文</el-button>
          </div>
          <div class="emr-qc-page__panel-body" tabindex="0">
            <table aria-label="住院文书总览">
              <thead><tr><th>序号</th><th>文书名称</th><th>时间</th><th>状态</th><th>本份质控</th></tr></thead>
              <tbody>
                <tr v-for="(item, index) in entries" :key="item.doc.id">
                  <td>{{ index + 1 }}</td>
                  <td><button type="button" @click="choose(item.doc)">{{ item.title }}</button></td>
                  <td>{{ item.time }}</td>
                  <td>{{ item.doc.state }}</td>
                  <td>
                    <qc-document-score v-if="item.score" compact :value="item.score" />
                    <span v-else>{{ item.status }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </chart-panel>
        <chart-panel v-show="!overview" title="病历正文" class="emr-qc-page__panel" aria-label="病历正文面板">
          <div v-if="entries.length" slot="actions" class="ipqc-controls">
            <el-button v-if="!directoryOpen" size="mini" icon="el-icon-s-fold" @click="openDirectory">文书目录</el-button>
            <el-button size="mini" icon="el-icon-arrow-left" aria-label="上一份文书" :disabled="documentIndex <= 0"
              @click="choose(record.documents[documentIndex - 1])" />
            <el-button size="mini" icon="el-icon-arrow-right" aria-label="下一份文书" :disabled="documentIndex >= entries.length - 1"
              @click="choose(record.documents[documentIndex + 1])" />
          </div>
          <p v-if="!entries.length" class="ipqc-muted">本次住院暂无文书，暂时无法质控。</p>
          <template v-else>
            <div v-if="currentEntry" class="ipqc-current">
              <strong :title="currentEntry.hint">{{ currentEntry.title }}</strong>
              <status-pill v-if="doc.state !== '已写' || currentEntry.tone === 'failed'" :tone="currentEntry.tone === 'failed' ? 'danger' : doc.state === '草稿' ? 'warning' : 'muted'">
                {{ currentEntry.tone === 'failed' ? doc.state + ' · 试评失败' : doc.state }}
              </status-pill>
            </div>
            <div ref="recordBody" class="emr-qc-page__panel-body" tabindex="0" aria-label="住院文书原文">
              <div v-loading="reading" class="ipqc-text"><template v-if="highlight">{{ body.slice(0, offset) }}<mark ref="mark">{{ highlight }}</mark>{{ body.slice(offset + highlight.length) }}</template><template v-else>{{ body }}</template></div>
            </div>
          </template>
        </chart-panel>
        <chart-panel v-show="!overview" title="AI 书写质控参考" class="emr-qc-page__panel" aria-label="质控参考面板">
          <div class="emr-qc-page__panel-body" tabindex="0" aria-label="质控参考内容">
            <qc-document-score v-if="selectedScore" :value="selectedScore" />
            <span v-else class="ipqc-muted">本份文书暂无试评结果</span>
            <div class="ipqc-bar ipqc-note ipqc-summary">
              <strong>整次住院</strong>
              <status-pill :tone="detail.row.status === '已质控' ? 'success' : 'muted'">{{ detail.row.status }}</status-pill>
              <span>已覆盖 {{ detail.row.reviewed }} 份</span>
              <span v-if="detail.row.draftCount" class="ipqc-warn">{{ detail.row.draftCount }} 份草稿</span>
              <span v-if="record.separate" class="ipqc-warn">特殊住院，需另行核对评分标准</span>
              <template v-else-if="result">
                <span v-if="detail.revision != null">修订 {{ detail.revision }}</span>
                <span v-if="detail.row.outdated" class="ipqc-warn">标准已更新，请整次重评</span>
                <strong>{{ result.unresolved }} 个问题 · {{ result.pending }} 项待核实</strong>
                <span v-if="result.untested" class="ipqc-muted">另有 {{ result.untested }} 条次未模拟</span>
                <span>{{ isDischarged ? '整次试扣' : '过程试扣' }} {{ result.deductions }} 分</span>
                <span v-if="courseProject" class="ipqc-muted">日常病程合并计分 · {{ projectScore(courseProject) }}</span>
                <span v-if="result.timingDeduction">含时限 {{ result.timingDeduction }} 分</span>
                <span v-if="result.vetoDeduction">含否决 {{ result.vetoDeduction }} 分（整次一次）</span>
              </template>
            </div>
            <el-tabs v-model="tab">
              <el-tab-pane :label="'整次问题（' + issues.length + '）'" name="issues">
                <p v-if="!issues.length" class="ipqc-muted">{{ !result ? '暂无试评结果' : '未发现计分问题，请同时查看待核实条款。' }}</p>
                <section v-for="issue in issues" :key="issue.id" class="ipqc-block">
                  <div class="ipqc-bar">
                    <strong>{{ issue.title }}</strong>
                    <status-pill :tone="issue.ignored ? 'muted' : 'warning'">{{ issueStatus(issue) }}</status-pill>
                  </div>
                  <div v-for="item in issue.evidence" :key="item.clause + item.documentId">
                    <el-button type="text" @click="locate(item)">{{ item.clause }} · {{ documentTitle(document(item.documentId)) }} · 定位原文</el-button>
                    <div>“{{ item.evidence }}”</div>
                  </div>
                  <p v-if="issue.evidence.length > 1" class="ipqc-warn">同一事件的多条依据，合并计一次。</p>
                  <p>{{ issue.evidence[0].explanation }}</p>
                  <p class="ipqc-muted">{{ issue.evidence[0].advice }}</p>
                  <p v-if="issue.decision">复核原因 · {{ issue.decision.reason }}</p>
                  <el-button v-if="issue.decision" size="mini" :disabled="running" @click="review(issue, 'restore')">恢复</el-button>
                  <template v-else>
                    <el-button size="mini" :disabled="running" @click="review(issue, 'ignore')">忽略</el-button>
                    <el-button v-if="issue.veto && isDischarged" size="mini" :disabled="running" @click="review(issue, 'confirm')">确认否决</el-button>
                  </template>
                </section>
              </el-tab-pane>
              <el-tab-pane label="本份条款" name="checks">
                <p v-if="!checks.length" class="ipqc-muted">本份文书暂无条款结果</p>
                <section v-for="p in projects" :key="p.id" class="ipqc-block">
                  <strong>{{ p.id }} {{ p.title }}</strong>
                  <p>{{ projectScore(p) }}</p>
                  <div v-for="c in checks.filter(x => x.clause.startsWith(p.id + '.'))" :key="[c.clause, c.defect, c.event].join('/')" class="ipqc-check">
                    <code-tag :value="c.clause" /> {{ c.verdict }}
                    <el-button v-if="c.evidence" type="text" @click="locate(c)">定位</el-button>
                    <strong v-if="c.issue" class="ipqc-warn">{{ c.issue.title }} · {{ issueStatus(c.issue) }}</strong>
                    <div v-if="c.defect && c.evidence">“{{ c.evidence }}”</div>
                    <div class="ipqc-muted">{{ c.explanation }}</div>
                    <div v-if="c.advice">{{ c.advice }}</div>
                  </div>
                </section>
              </el-tab-pane>
              <el-tab-pane label="操作记录" name="history">
                <p v-if="!detail.history.length">暂无操作记录</p>
                <div v-for="(entry,index) in detail.history" :key="index" class="ipqc-block">
                  <strong>{{ entry.operation }}</strong>
                  <p>{{ entry.time }} · {{ entry.actor }} · 修订 {{ entry.revision }}</p>
                  <div>{{ entry.reason }}</div>
                </div>
              </el-tab-pane>
            </el-tabs>
          </div>
        </chart-panel>
      </div>
    </template>
  </section>
</template>
<script>
import api from '../../api/inpatientQc'
import QcDocumentDirectory from './QcDocumentDirectory.vue'
import QcDocumentScore from './QcDocumentScore.vue'
import { ChartPanel, CodeTag, StatusPill } from '../../components/ui'

const narrow = () => typeof window !== 'undefined' && window.matchMedia('(max-width: 1140px)').matches

export default {
  name: 'QcRecord',
  components: { ChartPanel, CodeTag, StatusPill, QcDocumentScore, QcDocumentDirectory },
  props: { id: { type: String, required: true }, running: Boolean, refresh: Number, simulation: Boolean },
  data() {
    return {
      detail: null, busy: false, reading: false, error: '', body: '', doc: null, tab: 'issues',
      highlight: '', sequence: 0, generation: 0, overview: false, directoryOpen: !narrow()
    }
  },
  computed: {
    record() { return this.detail.row.record },
    isDischarged() { return this.record.stage === '已出院' },
    endTime() {
      if (this.record.discharged) return this.record.discharged
      if (this.isDischarged) return '出院时间未提供'
      return this.record.stage === '在院' ? '今' : '时间待核实'
    },
    result() { return this.detail && this.detail.result },
    issues() { return this.result ? this.result.issues : [] },
    scores() { return new Map(((this.result && this.result.documentScores) || []).map(s => [s.documentId, s])) },
    selectedScore() { return this.doc && this.scores.get(this.doc.id) },
    projects() { return this.selectedScore ? this.selectedScore.projects : [] },
    courseProject() { return this.result && this.result.projects && this.result.projects.find(p => p.id === '13') },
    documentIndex() { return this.doc ? this.record.documents.findIndex(d => d.id === this.doc.id) : -1 },
    currentEntry() { return this.entries[this.documentIndex] },
    reviewedIds() { return new Set(this.detail.checks.map(c => c.documentId)) },
    failedIds() { return new Set(this.detail.failedDocumentIds || []) },
    entries() {
      return this.record.documents.map(doc => {
        const title = this.documentTitle(doc)
        const time = this.documentTime(doc)
        const status = this.state(doc)
        let tone = ''
        if (this.failedIds.has(doc.id)) tone = 'failed'
        else if (doc.state === '草稿') tone = 'draft'
        else if (this.reviewedIds.has(doc.id)) tone = 'reviewed'
        else if (doc.state === '已写' && !this.record.separate) tone = 'pending'
        return {
          doc, title, time, status, tone, score: this.scores.get(doc.id), courseNumber: this.courseNumbers.get(doc.id),
          hint: [title, time, doc.state, status].join(' · ')
        }
      })
    },
    courseNumbers() {
      const courses = this.record.documents.filter(d => d.type === '日常病程记录')
      return new Map(courses.length > 1 ? courses.map((d, index) => [d.id, index + 1]) : [])
    },
    checks() {
      if (!this.doc) return []
      return this.detail.checks.filter(c => c.documentId === this.doc.id).map(c => ({
        ...c,
        issue: c.defect && this.issues.find(issue => issue.evidence.some(e =>
          e.documentId === c.documentId && e.clause === c.clause && e.defect === c.defect && e.event === c.event))
      }))
    },
    reviewed() { return this.checks.length > 0 },
    offset() { return this.body.indexOf(this.highlight) },
    canAnalyze() { return !this.overview && !!this.doc && !this.record.separate && this.detail.row.canAnalyze !== false && !['佐证', '未写'].includes(this.doc.state) }
  },
  watch: { refresh: 'load', id: 'load' },
  created() { this.load() },
  beforeDestroy() { this.generation++; this.sequence++ },
  methods: {
    showOverview() {
      this.overview = true
      if (narrow()) this.directoryOpen = false
    },
    openDirectory() {
      this.directoryOpen = true
      this.$nextTick(() => this.$refs.directory?.reveal())
    },
    document(id) { return this.record.documents.find(d => d.id === id) },
    documentTitle(doc) {
      if (!doc) return '未找到文书'
      const number = this.courseNumbers.get(doc.id)
      return (doc.originalTitle || doc.type) + (number ? ' · 第 ' + number + ' 份' : '')
    },
    documentTime(doc) {
      if (doc.time) return '完成时间 ' + doc.time
      return doc.titleTime ? '标题时间 ' + doc.titleTime : '无完成时间'
    },
    state(doc) {
      if (!doc) return
      if (this.failedIds.has(doc.id)) return '试评失败，可补评'
      if (doc.state === '佐证') return '仅供对照'
      if (doc.state === '未写') return '暂无正文'
      const score = this.scores.get(doc.id)
      if (score && score.unresolved) return score.unresolved + ' 个问题'
      if (score && score.pending) return score.pending + ' 项待核实'
      return this.reviewedIds.has(doc.id) ? '已试评' : '未试评'
    },
    issueStatus(x) {
      if (x.ignored) return '已忽略'
      if (x.confirmed) return '已确认否决'
      if (x.veto) return this.isDischarged ? '疑似否决 · 待复核' : '过程提醒'
      return x.discretionary ? '区间待复核' : '扣 ' + x.deduction + ' 分'
    },
    projectScore(p) {
      if (p.points == null) return '时限单列 · 扣 ' + p.deduction + ' 分'
      if (p.remaining != null) return p.remaining + ' / ' + p.points + ' 分'
      return '已扣 ' + p.deduction + ' 分' + (p.pending ? ' · 待核实' : '') + (p.untested ? ' · 含未模拟条款' : '')
    },
    async load() {
      const previousId = this.detail && this.record.admissionId === this.id && this.doc && this.doc.id
      const generation = ++this.generation
      this.sequence++
      this.busy = true
      this.reading = false
      this.detail = this.doc = null
      this.overview = false
      this.body = this.highlight = this.error = ''
      try {
        const detail = await api.detail(this.id)
        if (generation !== this.generation) return
        this.detail = detail
        if (!this.record.documents.length) return
        const first = this.issues.find(item => !item.ignored)
        if (previousId && this.document(previousId)) await this.choose(this.document(previousId))
        else if (first) await this.locate(first.evidence[0])
        else {
          const documents = this.record.documents
          await this.choose(documents.find(d => this.reviewedIds.has(d.id)) ||
            documents.find(d => !['佐证', '未写'].includes(d.state)) || documents[0])
        }
      } catch (e) { if (generation === this.generation) this.error = e.message }
      finally { if (generation === this.generation) this.busy = false }
    },
    locate(check) { return this.choose(this.document(check.documentId), check.evidence) },
    async choose(doc, evidence = '') {
      this.overview = false
      if (narrow()) this.directoryOpen = false
      if (doc && this.doc && doc.id === this.doc.id) this.$refs.directory?.reveal()
      const seq = ++this.sequence
      this.error = ''
      this.doc = doc
      if (this.$refs.recordBody) this.$refs.recordBody.scrollTop = 0
      this.body = ''
      this.highlight = ''
      this.reading = false
      if (!doc) return
      if (doc.state === '未写') { this.body = '该文书未写。'; return }
      this.reading = true
      try {
        const text = await api.body(this.id, doc.id)
        if (seq !== this.sequence) return
        this.body = text
        if (evidence && text.includes(evidence)) {
          this.highlight = evidence
          this.$nextTick(() => { if (this.$refs.mark) this.$refs.mark.scrollIntoView({ block: 'nearest' }) })
        }
      } catch (e) { if (seq === this.sequence) this.error = e.message }
      finally { if (seq === this.sequence) this.reading = false }
    },
    async analyze() {
      if (!this.canAnalyze || this.busy || this.running || this.detail.row.outdated) return
      const doc = this.doc
      const generation = this.generation
      try {
        if (this.reviewed) await this.$confirm('将替换本份结论，涉及本份文书的复核决定将重新核对。', '单份重新质控')
        if (generation !== this.generation || doc !== this.doc || this.running) return
        this.busy = true
        const next = await api.analyze(this.id, doc.id)
        if (generation !== this.generation) return
        this.detail = next
        this.tab = 'checks'
        const found = this.checks.find(c => c.defect)
        if (found) this.locate(found)
      } catch (e) { if (generation === this.generation && e.message) this.error = e.message }
      finally { if (generation === this.generation) this.busy = false }
    },
    async review(issue, action) {
      if (this.busy || this.running || !this.detail) return
      const generation = this.generation
      const baseAnalysisId = this.detail.analysisId
      let reason = ''
      try {
        if (action !== 'restore') {
          const input = await this.$prompt('请填写复核原因（1–200 字），避免填写患者身份信息。', action === 'confirm' ? '确认否决' : '忽略问题', {
            inputType: 'textarea', inputValidator: v => Boolean(v && v.trim() && v.length <= 200) || '请填写 1–200 字原因'
          })
          reason = input.value
        }
        if (generation !== this.generation || this.running) return
        this.busy = true
        const next = await api.review(this.id, issue.id, action, { baseAnalysisId, reason })
        if (generation === this.generation) this.detail = next
      } catch (e) { if (generation === this.generation && e.message) { this.$message.error(e.message); await this.load() } }
      finally { if (generation === this.generation) this.busy = false }
    }
  }
}
</script>
