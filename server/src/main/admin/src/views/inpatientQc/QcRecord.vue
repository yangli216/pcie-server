<template>
  <section v-loading="busy" class="page-surface">
    <div class="ipqc-bar">
      <el-button size="small" icon="el-icon-arrow-left" @click="$emit('close')">返回列表</el-button>
      <template v-if="detail">
        <strong>{{ record.name }}</strong><code-tag :value="record.inpatientNo" />
        <span>{{ [record.department, record.doctor, record.stage].filter(Boolean).join(' · ') }}</span>
        <span>{{ record.admitted }} 至 {{ endTime }}</span>
        <span class="ipqc-spacer" />
        <el-button size="small" :disabled="running || !detail.row.canAnalyze" type="primary" @click="$emit('start')">
          {{ detail.row.canResume ? '补评待评文书' : result ? '整次重新质控' : '整次质控' }}
        </el-button>
      </template>
    </div>
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <template v-if="detail">
      <div class="ipqc-bar ipqc-summary">
        <strong>整次住院</strong>
        <status-pill :tone="detail.row.status === '已质控' ? 'success' : 'muted'">{{ detail.row.status }}</status-pill>
        <span v-if="detail.row.expected">覆盖 {{ detail.row.reviewed }} / {{ detail.row.expected }} 份</span>
        <span v-if="detail.row.draftCount" class="ipqc-warn">{{ detail.row.draftCount }} 份草稿仅供查阅，定稿后再评</span>
        <span v-if="record.separate" class="ipqc-warn">特殊住院，需另行核对评分标准</span>
        <template v-else-if="result">
          <span>修订 {{ detail.revision }}</span>
          <span v-if="detail.row.outdated" class="ipqc-warn">标准已更新，请整次重评</span>
          <strong>{{ result.unresolved }} 个问题 · {{ result.pending }} 项待核实</strong>
          <span v-if="result.untested" class="ipqc-muted">另有 {{ result.untested }} 条次未模拟</span>
          <span>{{ isDischarged ? '整次试扣' : '过程试扣' }} {{ result.deductions }} 分</span>
          <span v-if="courseProject" class="ipqc-muted">日常病程合并计分 · {{ projectScore(courseProject) }}</span>
          <span v-if="result.timingDeduction">含时限 {{ result.timingDeduction }} 分</span>
          <span v-if="result.vetoDeduction">含否决 {{ result.vetoDeduction }} 分（整次一次）</span>
        </template>
        <span v-else class="ipqc-muted">查看文书不会自动质控</span>
      </div>
      <p v-if="!record.documents.length" class="page-section ipqc-muted">本次住院暂无文书，暂时无法质控。</p>
      <div v-else class="page-section ipqc-grid">
        <nav class="ipqc-nav" aria-label="本次住院文书">
          <h3>文书目录</h3>
          <button v-for="d in record.documents" :key="d.id" :class="{active: doc && doc.id === d.id}"
            :aria-current="doc && doc.id === d.id ? 'true' : null" @click="choose(d)">
            <strong>{{ documentTitle(d) }}</strong>
            <qc-document-score v-if="scores.has(d.id)" compact :value="scores.get(d.id)" />
            <span>{{ documentTime(d) }}</span>
            <span>{{ d.state }} · {{ state(d) }}</span>
          </button>
        </nav>
        <article v-if="doc" class="ipqc-pane">
          <div class="ipqc-bar">
            <h3>{{ documentTitle(doc) }}</h3>
            <span class="ipqc-spacer" />
            <el-button v-if="canAnalyze" size="small" :disabled="running || detail.row.outdated" @click="analyze">
              {{ reviewed ? '单份重新质控' : '单份质控' }}
            </el-button>
          </div>
          <p class="ipqc-muted">{{ documentTime(doc) }} · {{ doc.state }} · 只读</p>
          <div v-if="selectedScore" class="ipqc-note">
            <qc-document-score :value="selectedScore" />
            <p v-if="doc.type === '日常病程记录'" class="ipqc-muted">本份独立计分。整次住院按事件去重，所有日常病程共用 {{ selectedScore.maxScore }} 分。</p>
          </div>
          <div v-loading="reading" class="ipqc-text"><template v-if="highlight">{{ body.slice(0, offset) }}<mark ref="mark">{{ highlight }}</mark>{{ body.slice(offset + highlight.length) }}</template><template v-else>{{ body }}</template></div>
        </article>
        <article class="ipqc-pane ipqc-details">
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
        </article>
      </div>
    </template>
  </section>
</template>
<script>
import api from '../../api/inpatientQc'
import QcDocumentScore from './QcDocumentScore.vue'
import { CodeTag, StatusPill } from '../../components/ui'

export default {
  name: 'QcRecord',
  components: { CodeTag, StatusPill, QcDocumentScore },
  props: { id: { type: String, required: true }, running: Boolean, refresh: Number },
  data() {
    return { detail: null, busy: false, reading: false, error: '', body: '', doc: null, tab: 'issues', highlight: '', sequence: 0, generation: 0 }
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
    canAnalyze() { return !!this.doc && !this.record.separate && !['佐证', '未写', '草稿'].includes(this.doc.state) }
  },
  watch: { refresh: 'load', id: 'load' },
  created() { this.load() },
  beforeDestroy() { this.generation++; this.sequence++ },
  methods: {
    document(id) { return this.record.documents.find(d => d.id === id) },
    documentTitle(doc) {
      const number = this.courseNumbers.get(doc.id)
      return (doc.originalTitle || doc.type) + (number ? ' · 第 ' + number + ' 份' : '')
    },
    documentTime(doc) {
      if (doc.time) return '完成时间 ' + doc.time
      return doc.titleTime ? '标题时间 ' + doc.titleTime : '无完成时间'
    },
    state(doc) {
      if (!doc) return
      if ((this.detail.failedDocumentIds || []).includes(doc.id)) return '试评失败，可补评'
      if (doc.state === '佐证') return '仅供对照'
      if (doc.state === '草稿') return '定稿后可评'
      if (doc.state === '未写') return '暂无正文'
      const score = this.scores.get(doc.id)
      if (score && score.unresolved) return score.unresolved + ' 个问题'
      if (score && score.pending) return score.pending + ' 项待核实'
      return this.detail.checks.some(c => c.documentId === doc.id) ? '已试评' : '未试评'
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
      const generation = ++this.generation
      this.sequence++
      this.busy = true
      this.reading = false
      this.detail = this.doc = null
      this.body = this.highlight = this.error = ''
      try {
        const detail = await api.detail(this.id)
        if (generation !== this.generation) return
        this.detail = detail
        if (!this.record.documents.length) return
        const first = this.issues.find(item => !item.ignored)
        if (first) await this.locate(first.evidence[0])
        else await this.choose(this.record.documents[0])
      } catch (e) { if (generation === this.generation) this.error = e.message }
      finally { if (generation === this.generation) this.busy = false }
    },
    locate(check) { return this.choose(this.document(check.documentId), check.evidence) },
    async choose(doc, evidence = '') {
      const seq = ++this.sequence
      this.error = ''
      this.doc = doc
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
      if (!this.canAnalyze || this.running || this.detail.row.outdated) return
      const doc = this.doc
      try {
        if (this.reviewed) await this.$confirm('将替换本份结论，涉及本份文书的复核决定将重新核对。', '单份重新质控')
        this.busy = true
        this.detail = await api.analyze(this.id, doc.id)
        this.tab = 'checks'
        const found = this.checks.find(c => c.defect)
        if (found) this.locate(found)
      } catch (e) { if (e.message) this.error = e.message }
      finally { this.busy = false }
    },
    async review(issue, action) {
      const baseAnalysisId = this.detail.analysisId
      let reason = ''
      try {
        if (action !== 'restore') {
          const input = await this.$prompt('请填写复核原因（1–200 字），避免填写患者身份信息。', action === 'confirm' ? '确认否决' : '忽略问题', {
            inputType: 'textarea', inputValidator: v => Boolean(v && v.trim() && v.length <= 200) || '请填写 1–200 字原因'
          })
          reason = input.value
        }
        this.busy = true
        this.detail = await api.review(this.id, issue.id, action, { baseAnalysisId, reason })
      } catch (e) { if (e.message) { this.$message.error(e.message); await this.load() } }
      finally { this.busy = false }
    }
  }
}
</script>
