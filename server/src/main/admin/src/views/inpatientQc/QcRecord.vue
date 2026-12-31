<template>
  <section v-loading="busy" class="emr-qc-page__detail" aria-label="住院病历详情与质控结果">
    <div class="emr-qc-page__bar">
      <el-button size="small" icon="el-icon-arrow-left" @click="$emit('close')">返回列表</el-button>
      <template v-if="detail">
        <h1>{{ record.name || '姓名未记录' }}</h1>
        <span class="ipqc-number">住院号 {{ record.inpatientNo || '未记录' }}</span>
        <span class="ipqc-department" :title="department">{{ department }}</span>
      </template>
      <h1 v-else>住院病历详情</h1>
      <strong v-if="simulation" class="ipqc-warn">模拟环境</strong>
      <div class="emr-qc-page__bar-actions">
        <slot />
        <el-button size="small" icon="el-icon-tickets" @click="$emit('logs')">质控记录</el-button>
        <el-button size="small" icon="el-icon-notebook-2" @click="$emit('standard')">评分标准</el-button>
        <el-button v-if="canAnalyze" size="small" icon="el-icon-document-checked"
          :title="(reviewed ? '重新质控' : '质控') + '《' + currentEntry.title + '》'"
          :disabled="running || busy || detail.row.outdated" @click="analyze">{{ reviewed ? '单份重评' : '单份质控' }}</el-button>
        <el-button size="small" type="primary" icon="el-icon-magic-stick" :title="wholeAction.title"
          :disabled="!detail || running || busy || !detail.row.canAnalyze" @click="$emit('start', detail.row)">
          {{ wholeAction.detail }}
        </el-button>
      </div>
    </div>
    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <template v-if="detail">
      <div class="page-section ipqc-summary">
        <strong>{{ record.stage }}</strong>
        <span>入院 <b>{{ record.admitted || '未记录' }}</b></span>
        <span v-if="record.discharged">出院 <b>{{ record.discharged }}</b></span>
        <span v-else-if="record.stage !== '在院'">{{ endTime }}</span>
        <span v-if="detail.revision != null">浙江省 2021 版 · 修订 {{ detail.revision }}</span>
        <span v-if="detail.history.length" :title="detail.history[0].operation">最近操作 <b>{{ detail.history[0].time }}</b></span>
        <span>{{ detail.row.status }}<template v-if="detail.row.reviewed"> <b>{{ detail.row.reviewed }}</b> 份</template></span>
        <span v-if="detail.row.draftCount">草稿 {{ detail.row.draftCount }} 份</span>
        <span v-if="result">{{ isDischarged ? '本次住院试扣' : '在院期间试扣' }} <b>{{ result.deductions }}</b> 分</span>
      </div>
      <div class="emr-qc-page__columns ipqc-columns" :class="{ 'directory-visible': directoryOpen && entries.length, 'show-overview': overview }">
        <qc-document-directory v-if="entries.length" v-show="directoryOpen" ref="directory"
          :entries="entries" :active-id="doc && doc.id" :overview="overview"
          @choose="choose" @overview="showOverview" @close="directoryOpen = false" />
        <chart-panel v-if="overview" title="病历总览" class="emr-qc-page__panel ipqc-overview">
          <div slot="actions" class="ipqc-controls">
            <el-button v-if="!directoryOpen" size="mini" icon="el-icon-s-fold" title="展开文书目录" @click="openDirectory">文书目录</el-button>
            <el-button size="mini" icon="el-icon-reading" @click="overview = false">返回病历</el-button>
          </div>
          <div class="emr-qc-page__panel-body" tabindex="0">
            <table aria-label="住院文书总览">
              <thead><tr><th>序号</th><th>文书名称</th><th>时间</th><th>状态</th><th>文书质控结果</th></tr></thead>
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
        <chart-panel v-show="!overview" :title="previewTitle"
          class="emr-qc-page__panel ipqc-reader" aria-label="病历正文面板">
          <div v-if="entries.length" slot="actions" class="ipqc-controls">
            <el-button v-if="!directoryOpen" size="mini" icon="el-icon-s-fold" title="展开文书目录" @click="openDirectory">文书目录</el-button>
            <segmented-switch v-model="mode" aria-label="病历预览方式" :options="modes" />
            <el-button size="mini" icon="el-icon-arrow-left" title="上一份文书" aria-label="上一份文书" :disabled="documentIndex <= 0"
              @click="choose(record.documents[documentIndex - 1])" />
            <el-button size="mini" icon="el-icon-arrow-right" title="下一份文书" aria-label="下一份文书" :disabled="documentIndex >= entries.length - 1"
              @click="choose(record.documents[documentIndex + 1])" />
          </div>
          <p v-if="!entries.length" class="ipqc-muted">本次住院暂无文书，暂时无法质控。</p>
          <template v-else>
            <div v-if="currentEntry && (doc.state !== '已写' || currentEntry.tone === 'failed')" class="ipqc-current">
              <status-pill :tone="currentEntry.tone === 'failed' ? 'danger' : doc.state === '草稿' ? 'warning' : 'muted'">
                {{ currentEntry.tone === 'failed' ? doc.state + ' · 质控失败' : doc.state }}
              </status-pill>
            </div>
            <div ref="recordBody" v-loading="reading" class="emr-qc-page__panel-body" tabindex="0" aria-label="住院文书只读预览">
              <template v-if="!reading && doc">
                <div v-if="readError" class="ipqc-read-error" role="alert">
                  {{ readError.message }}
                  <el-button type="text" size="small" @click="choose(doc, readError.evidence, readError.key)">重新读取</el-button>
                </div>
                <p v-else-if="doc.state === '未写' || !body.trim()" class="ipqc-muted">{{ currentEntry.title }} · 暂无正文</p>
                <qc-document-preview v-else :doc="doc" :record="record" :text="body" :simulation="simulation"
                  :raw="mode === 'raw'" :sections="sections" :problems="problems" :selected="selectedRange" />
              </template>
            </div>
          </template>
        </chart-panel>
        <chart-panel v-show="!overview" :title="resultTitle" class="emr-qc-page__panel ipqc-score-panel" aria-label="质控参考面板">
          <segmented-switch slot="actions" v-model="scope" aria-label="质控结果范围" :options="scopes" />
          <qc-result-panel :key="scope === 'stay' ? 'stay' : 'doc-' + (doc && doc.id) + '-' + run"
            :detail="detail" :whole="scope === 'stay'" :view="view" :entries="entries" :entry="currentEntry"
            :checks="checks" :problems="problems" :active-key="activeKey" :running="running"
            @locate="locate" @review="review" />
        </chart-panel>
      </div>
    </template>
  </section>
</template>
<script>
import api from '../../api/inpatientQc'
import QcDocumentDirectory from './QcDocumentDirectory.vue'
import QcDocumentPreview from './QcDocumentPreview.vue'
import { documentSections, documentProblems, excerptOffset } from './documentPreview'
import QcDocumentScore from './QcDocumentScore.vue'
import QcResultPanel from './QcResultPanel.vue'
import { stayAction, reviewPrompt } from './inpatientActions'
import { firstFinding, resultView } from './inpatientResults'
import { ChartPanel, SegmentedSwitch, StatusPill } from '../../components/ui'

const narrowScreen = typeof window !== 'undefined' && window.matchMedia('(max-width: 1140px)')

export default {
  name: 'QcRecord',
  components: { ChartPanel, SegmentedSwitch, StatusPill, QcDocumentPreview, QcResultPanel, QcDocumentScore, QcDocumentDirectory },
  props: { id: { type: String, required: true }, running: Boolean, refresh: Number, simulation: Boolean },
  data() {
    return {
      detail: null, busy: false, reading: false, error: '', body: '', doc: null,
      mode: 'template', readError: null,
      modes: [{ label: '分节阅读', value: 'template' }, { label: '原文', value: 'raw' }],
      scope: 'document', activeKey: null, run: 0,
      highlight: '', sequence: 0, generation: 0, overview: false, directoryOpen: !narrowScreen.matches
    }
  },
  computed: {
    record() { return this.detail.row.record },
    department() {
      const department = this.record.department
      return [department && !this.simulation ? '科室 ID ' + department : department, this.record.doctor].filter(Boolean).join(' / ')
    },
    sections() { return documentSections(this.body) },
    problems() { return this.doc ? documentProblems(this.body, this.doc.id, this.issues, this.sections) : [] },
    wholeAction() { return stayAction(this.detail?.row) },
    previewTitle() {
      if (this.mode === 'raw' && this.currentEntry) return this.currentEntry.title
      const number = this.currentEntry?.courseNumber
      return number ? '病历预览 · 第 ' + number + ' 份' : '病历预览'
    },
    resultTitle() {
      if (this.scope === 'stay') return '住院质控结果'
      return this.doc?.type ? '质控结果 · ' + this.doc.type : '质控结果'
    },
    selectedRange() {
      return this.highlight ? { start: this.offset, end: this.offset + this.highlight.length } : null
    },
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
    scopes() {
      return [{ label: '当前文书', value: 'document' }, { label: '住院汇总', value: 'stay' }]
    },
    view() {
      if (this.scope === 'stay') return resultView(this.detail)
      return this.doc ? resultView(this.detail, this.doc.id) : null
    },
    documentIndex() { return this.doc ? this.record.documents.findIndex(d => d.id === this.doc.id) : -1 },
    currentEntry() { return this.entries[this.documentIndex] },
    reviewedIds() { return new Set(this.detail.checks.map(c => c.documentId)) },
    failedIds() { return new Set(this.detail.failedDocumentIds || []) },
    entries() {
      return this.record.documents.map(doc => {
        const title = this.documentTitle(doc)
        const time = this.documentTime(doc)
        const status = this.state(doc)
        const score = this.scores.get(doc.id)
        const points = score?.score != null ? (score.provisional ? '暂计 ' : '') + score.score + ' / ' + score.maxScore + ' 分' : ''
        let tone = ''
        if (this.failedIds.has(doc.id)) tone = 'failed'
        else if (doc.state === '草稿') tone = 'draft'
        else if (this.reviewedIds.has(doc.id)) tone = 'reviewed'
        else if (doc.state === '已写' && !this.record.separate) tone = 'pending'
        return {
          doc, title, time, status, tone, score, courseNumber: this.courseNumbers.get(doc.id),
          hint: [title, time, doc.state, status, points].filter(Boolean).join(' · ')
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
  watch: { refresh: 'load', id: 'load', mode: 'scrollToExcerpt' },
  created() { this.load() },
  mounted() { narrowScreen.addEventListener('change', this.foldOnResize) },
  beforeDestroy() {
    if (narrowScreen) narrowScreen.removeEventListener('change', this.foldOnResize)
    this.generation++
    this.sequence++
  },
  methods: {
    foldOnResize(event) {
      if (event.matches) this.directoryOpen = false
    },
    showOverview() {
      this.overview = true
      if (narrowScreen.matches) this.directoryOpen = false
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
      if (this.failedIds.has(doc.id)) return '质控失败，可重试'
      if (doc.state === '佐证') return '仅供对照'
      if (doc.state === '未写') return '暂无正文'
      const score = this.scores.get(doc.id)
      if (score && score.unresolved) return score.unresolved + ' 个问题'
      if (score && score.pending) return score.pending + ' 项待核实'
      return this.reviewedIds.has(doc.id) ? '已试评' : '未试评'
    },
    async load() {
      const previousId = this.detail && this.record.admissionId === this.id && this.doc && this.doc.id
      const generation = ++this.generation
      this.sequence++
      this.busy = true
      this.reading = false
      this.detail = this.doc = this.activeKey = null
      this.scope = 'document'
      this.overview = false
      this.body = this.highlight = this.error = ''
      try {
        const detail = await api.detail(this.id)
        if (generation !== this.generation) return
        this.detail = detail
        if (!this.record.documents.length) return
        const first = firstFinding(resultView(detail))
        if (previousId && this.document(previousId)) await this.choose(this.document(previousId))
        else if (first) await this.locate(first.evidence[0], first.key)
        else {
          const documents = this.record.documents
          await this.choose(documents.find(d => this.reviewedIds.has(d.id)) ||
            documents.find(d => !['佐证', '未写'].includes(d.state)) || documents[0])
        }
      } catch (e) { if (generation === this.generation) this.error = e.message }
      finally { if (generation === this.generation) this.busy = false }
    },
    scrollToExcerpt() {
      this.$nextTick(() => {
        const body = this.$refs.recordBody
        const mark = body?.querySelector('mark')
        if (!mark) return
        const bounds = body.getBoundingClientRect()
        const target = mark.getBoundingClientRect()
        if (target.top < bounds.top || target.bottom > bounds.bottom) {
          body.scrollTop += target.top - bounds.top - body.clientHeight / 3
        }
      })
    },
    locate(check, key = null) {
      return this.choose(this.document(check.documentId), check.evidence, key)
    },
    async choose(doc, evidence = '', key = null) {
      if (!evidence) this.scope = 'document'
      this.activeKey = null
      this.overview = false
      if (narrowScreen.matches) this.directoryOpen = false
      if (doc && this.doc && doc.id === this.doc.id) this.$refs.directory?.reveal()
      const seq = ++this.sequence
      this.error = ''
      this.readError = null
      this.doc = doc
      if (this.$refs.recordBody) this.$refs.recordBody.scrollTop = 0
      this.body = ''
      this.highlight = ''
      this.reading = false
      if (!doc || doc.state === '未写') return
      this.reading = true
      try {
        const text = await api.body(this.id, doc.id)
        if (seq !== this.sequence) return
        this.body = text ?? ''
        if (excerptOffset(this.body, evidence) !== -1) {
          this.highlight = evidence
          this.activeKey = key
          this.scrollToExcerpt()
        } else if (evidence) {
          this.$message?.warning(this.body.includes(evidence)
            ? '正文中有多处相同摘录，请核对原文。' : '当前正文未匹配到原文摘录，请核对文书版本。')
        }
      } catch (e) {
        if (seq === this.sequence) this.readError = { message: e.message || '正文读取失败', evidence, key }
      } finally {
        if (seq === this.sequence) this.reading = false
      }
    },
    async analyze() {
      if (!this.canAnalyze || this.busy || this.running || this.detail.row.outdated) return
      const doc = this.doc
      const generation = this.generation
      try {
        if (this.reviewed) {
          await this.$confirm('将替换《' + this.documentTitle(doc) + '》的质控结果，并撤销涉及这份文书的忽略和否决决定。',
            '重新质控当前文书', { confirmButtonText: '重新质控' })
        }
        if (generation !== this.generation || doc !== this.doc || this.running) return
        this.busy = true
        const next = await api.analyze(this.id, doc.id)
        if (generation !== this.generation) return
        this.detail = next
        this.scope = 'document'
        this.run++
        const first = firstFinding(this.view)
        if (first) await this.locate(first.evidence[0], first.key)
        else await this.choose(doc)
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
          const { title, message, confirmButtonText } = reviewPrompt(issue, action)
          const input = await this.$prompt(message, title, {
            confirmButtonText,
            inputType: 'textarea', inputValidator: v => Boolean(v && v.trim() && v.length <= 200) || '请填写 1–200 字原因'
          })
          reason = input.value
        }
        if (generation !== this.generation || this.running) return
        this.busy = true
        const next = await api.review(this.id, issue.id, action, { baseAnalysisId, reason })
        if (generation !== this.generation) return
        this.detail = next
        if (this.activeKey === issue.id && action === 'ignore') {
          this.activeKey = null
          this.highlight = ''
        }
      } catch (e) { if (generation === this.generation && e.message) { this.$message.error(e.message); await this.load() } }
      finally { if (generation === this.generation) this.busy = false }
    }
  }
}
</script>
