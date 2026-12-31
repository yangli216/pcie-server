<template>
  <emr-qc-result-panel class="ipqc-results" :qc="view" :active-finding-key="activeKey" @locate="locateFinding">
    <template #unreviewed>
      <span v-if="row.record.separate">特殊住院，需另行核对评分标准。</span>
      <span v-else-if="whole">本次住院暂无质控结果。</span>
      <span v-else-if="!entry">本次住院暂无文书。</span>
      <span v-else-if="entry.doc.state === '佐证'">该文书仅供对照，不单独计分。</span>
      <span v-else-if="entry.doc.state === '未写'">暂无正文，无法质控。</span>
      <span v-else-if="entry.tone === 'failed'">当前文书质控失败，请查看质控记录。</span>
      <span v-else>当前文书尚未质控。</span>
      <div>本次住院已质控 {{ row.reviewed }} 份</div>
    </template>
    <template #score>
      <template v-if="whole">
        <span>{{ discharged ? '本次住院试扣' : '在院期间试扣' }}</span><strong>{{ score.deductions }}</strong><span>分</span>
      </template>
      <template v-else>
        <strong>{{ score.score == null ? '--' : score.score }}</strong><span>/ {{ score.maxScore }} 分</span>
        <status-pill v-if="score.score == null" tone="muted">暂无可计分结论</status-pill>
        <status-pill v-else-if="score.provisional" tone="warning">暂计</status-pill>
      </template>
    </template>
    <template #counts>
      <span v-if="score.pending" class="ipqc-warn">待核实 <b>{{ score.pending }}</b></span>
    </template>
    <template #metadata>
      <div>浙江省 2021 版 · 修订 {{ detail.revision }} · {{ row.record.stage }}</div>
      <div v-if="latest">最近操作 · {{ latest.operation }} · {{ latest.time }}</div>
      <div>{{ row.status }} · 已评 {{ row.reviewed }} 份<span v-if="row.draftCount"> · 草稿 {{ row.draftCount }} 份</span></div>
      <div v-if="!whole">当前文书扣 {{ score.deductions }} 分</div>
      <div v-if="score.timingDeduction">含时限 {{ score.timingDeduction }} 分</div>
      <div v-if="score.vetoDeduction">含否决项扣分 {{ score.vetoDeduction }} 分，本次住院只扣一次</div>
    </template>
    <template #notice>
      <span v-if="row.outdated" class="ipqc-warn">评分标准已更新，请重新质控整份病历。 </span>
      <span v-if="score.untested">{{ score.untested }} 条未模拟。 </span>
      <span v-if="score.confirmedVeto" class="ipqc-warn">否决项仅在住院汇总中扣分。 </span>
      仅作 AI 书写参考，不代表质控通过或医学审核通过。
    </template>
    <template #empty>
      {{ view.findings.length ? '当前严重程度下没有问题。' : emptyMessage }}
    </template>
    <template #finding-location="{ finding, location }">
      <template v-if="!whole && sectionLabels.has(finding.evidence[0])">
        <strong class="problem-section" :title="location">{{ sectionLabels.get(finding.evidence[0]) }}</strong>
        <span v-if="finding.category && finding.category !== entry.doc.type">{{ location }}</span>
        <span v-else-if="finding.sectionName !== sectionLabels.get(finding.evidence[0])">{{ finding.sectionName }}</span>
      </template>
      <span v-else>{{ location }}</span>
    </template>
    <template #finding-footer="{ finding }">
      <div class="review-actions" @click.stop>
        <button type="button" @click="locateFinding({ finding })">
          {{ whole ? title(finding.evidence[0]) + ' · ' : '' }}定位原文
        </button>
        <span v-if="finding.source.evidence.length > 1">多处依据合并复核</span>
        <span class="ipqc-spacer" />
        <button v-if="finding.source.decision" type="button" :disabled="running" @click="$emit('review', finding.source, 'restore')">{{ undoReviewLabel(finding.source) }}</button>
        <template v-else>
          <button type="button" :disabled="running" @click="$emit('review', finding.source, 'ignore')">忽略</button>
          <button v-if="finding.source.veto && discharged" type="button" :disabled="running" class="ipqc-warn"
            @click="$emit('review', finding.source, 'confirm')">确认否决</button>
        </template>
      </div>
      <div v-if="finding.source.decision" class="review-reason">复核原因 · {{ finding.source.decision.reason }}</div>
      <details v-if="finding.evidence.length > 1" class="more-evidence" @click.stop>
        <summary>其他依据（{{ finding.evidence.length - 1 }}）</summary>
        <div v-for="c in finding.evidence.slice(1)" :key="checkKey(c)" class="ipqc-check">
          <button type="button" @click="$emit('locate', c, finding.key)">{{ title(c) }} · {{ label(c) }} · 定位原文</button>
          <div>{{ c.explanation }}</div>
          <div v-if="c.advice"><span class="suggest">建议</span> {{ c.advice }}</div>
          <blockquote>{{ c.evidence }}</blockquote>
        </div>
      </details>
    </template>
    <template #supplement>
      <details v-if="score.pending" class="review-list">
        <summary>待核实（{{ score.pending }} 项）</summary>
        <div v-for="c in view.pending" :key="checkKey(c)" class="ipqc-check">
          <strong>{{ whole ? title(c) + ' · ' : '' }}{{ label(c) }}</strong>
          <button v-if="c.evidence" type="button" @click="$emit('locate', c)">定位原文</button>
          <div>{{ c.explanation }}</div>
        </div>
        <div v-for="f in view.review" :key="f.key" class="ipqc-check">
          <button type="button" @click="locateFinding({ finding: f })">{{ f.source.title }} · {{ f.deductionLabel }} · 定位原文</button>
        </div>
        <div v-for="p in view.overLimit" :key="p.id" class="ipqc-check">
          {{ p.title }}已扣 {{ p.deduction }} 分，超过项目满分 {{ p.points }} 分，请复核扣分依据。
        </div>
      </details>
      <details v-if="!whole && checks.length" class="review-list">
        <summary>评分条款（{{ checks.length }} 条）</summary>
        <section v-for="p in score.projects" :key="p.id" class="project">
          <strong>{{ p.title }} · {{ projectScore(p) }}</strong>
          <div v-for="c in checks.filter(x => x.clause.startsWith(p.id + '.'))" :key="checkKey(c)" class="ipqc-check">
            <code-tag :value="c.clause" /> {{ label(c) }} · {{ c.verdict }}
            <button v-if="c.evidence" type="button" @click="$emit('locate', c, c.issue && c.issue.id)">定位原文</button>
            <div v-if="c.issue" class="ipqc-warn">{{ c.issue.title }} · {{ issueStatus(c.issue, discharged) }}</div>
            <div>{{ c.explanation }}</div>
            <div v-if="c.advice"><span class="suggest">建议</span> {{ c.advice }}</div>
            <details v-if="c.evidence"><summary>原文摘录</summary><blockquote>{{ c.evidence }}</blockquote></details>
          </div>
        </section>
      </details>
      <details v-if="detail.history.length" class="review-list">
        <summary>操作记录（{{ detail.history.length }}）</summary>
        <div v-for="(log,index) in detail.history" :key="index" class="ipqc-check">
          <strong>{{ log.operation }}</strong> · {{ log.time }} · {{ log.actor }} · 修订 {{ log.revision }}
          <div v-if="log.reason">{{ log.reason }}</div>
        </div>
      </details>
    </template>
  </emr-qc-result-panel>
</template>

<script>
import EmrQcResultPanel from '../../components/emr-qc/EmrQcResultPanel.vue'
import { CodeTag, StatusPill } from '../../components/ui'
import { undoReviewLabel } from './inpatientActions'
import { issueStatus, projectScore } from './inpatientResults'

export default {
  name: 'QcResultPanel',
  components: { EmrQcResultPanel, CodeTag, StatusPill },
  props: {
    detail: { type: Object, required: true },
    view: { type: Object, default: null },
    whole: Boolean,
    entries: { type: Array, required: true },
    entry: Object,
    checks: { type: Array, required: true },
    problems: { type: Array, required: true },
    activeKey: String,
    running: Boolean
  },
  computed: {
    sectionLabels() {
      return new Map(this.problems.filter(problem => problem.label).map(problem => [problem.source, problem.label]))
    },
    row() { return this.detail.row },
    score() { return this.view.score },
    discharged() { return this.row.record.stage === '已出院' },
    latest() { return this.detail.history[0] },
    titles() { return new Map(this.entries.map(item => [item.doc.id, item.title])) },
    emptyMessage() {
      if (this.score.pending) return '暂无已确认的书写问题，请查看待核实项。'
      if (!this.whole && this.score.score == null) return '暂无可计分结论，请查看评分条款。'
      if (this.score.untested) return '未发现可识别的书写问题，未模拟条款未参与判读。'
      return '本次分析未发现可识别的书写问题。'
    }
  },
  methods: {
    undoReviewLabel,
    issueStatus,
    projectScore,
    title(c) { return this.titles.get(c.documentId) || '未找到文书' },
    label(c) { return this.detail.clauseLabels?.[c.clause] || c.clause },
    checkKey(c) { return [c.documentId, c.clause, c.defect, c.event].join('/') },
    locateFinding({ finding }) { this.$emit('locate', finding.evidence[0], finding.key) }
  }
}
</script>

<style scoped>
.ipqc-results { container-type: inline-size; }
.ipqc-results :deep(summary) { color: var(--color-text-secondary); padding: 0; line-height: 1.6; }
.ipqc-results :deep(.qc-results__overview) { gap: 6px 14px; align-items: center; padding-block: 4px; }
.ipqc-results :deep(.qc-results__metadata[open]) { overflow: auto; max-height: 80px; }
.ipqc-results :deep(.qc-results__counts) { gap: 10px; }
.ipqc-results :deep(.qc-results__dimension-head b) { white-space: nowrap; }
.ipqc-results :deep(.qc-results__dimension-head small) { display: inline-block; }
.ipqc-results :deep(.qc-results__finding-head) { line-height: 1.5; }
.problem-section { font-size: 14px; color: var(--color-text-primary); }
.ipqc-results :deep(.qc-results__finding) { padding: 10px 12px; border-radius: 0; border-width: 0 0 1px 3px; }
.ipqc-results :deep(.qc-results__finding--selected) { box-shadow: none; border-bottom-color: var(--border-color-light); }
.ipqc-results :deep(.qc-results__finding--ignored) { border-left-color: var(--border-color-base); }
.ipqc-results :deep(.qc-results__excerpt summary) { font-size: 12px; }
.ipqc-results :deep(.qc-results__issue) { margin-top: 6px; }
.ipqc-results :deep(.qc-results__counts b) { font-size: 18px; }
.ipqc-results :deep(.qc-results__finding-content:not(.qc-results__finding-content--single)) { grid-template-columns: minmax(0, 1fr); }
.ipqc-results :deep(.qc-results__suggestion) { padding-left: 0; border: none; color: var(--color-text-regular); }
.ipqc-results :deep(.qc-results__score strong) { font-size: 36px; }
.ipqc-results :deep(.qc-results__excerpt) { width: fit-content; max-width: 100%; }
.ipqc-results :deep(.qc-results__excerpt[open]) { width: 100%; }
.ipqc-results button {
  border: none; padding: 0; font: inherit; color: var(--color-primary-hover);
  background: transparent; cursor: pointer; text-align: left; overflow-wrap: anywhere;
}
.ipqc-results button:hover { text-decoration: underline; }
.ipqc-results button:disabled { cursor: not-allowed; color: var(--color-text-secondary); }
.review-actions, .review-reason, .more-evidence, .review-list { font-size: 12px; line-height: 1.65; color: var(--color-text-secondary); }
.review-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 3px 10px; margin-top: 5px; }
.review-actions button.ipqc-warn { color: #975912; }
.review-list { border-top: 1px solid var(--border-color-light); }
.ipqc-results .review-list > summary { padding: 8px 0; color: var(--color-text-regular); }
.review-list strong { color: var(--color-text-primary); }
.project > strong { display: block; padding: 6px; background: #f5f8f7; }
.ipqc-check { font-size: 13px; }
.ipqc-check > button { font-size: 12px; }
.ipqc-check blockquote { margin: 3px 0; padding: 4px 8px; background: #f7f9f8; white-space: pre-wrap; }
.suggest { color: var(--color-primary-hover); }
@container (max-width: 540px) {
  .ipqc-results :deep(.qc-results__dimension-grid) { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@container (max-width: 375px) {
  .ipqc-results :deep(.qc-results__finding) { padding: 8px; }
  .ipqc-results :deep(.qc-results__dimension-grid) { grid-template-columns: minmax(0, 1fr); }
}
</style>
