<template>
  <div v-if="raw" class="record-original"><template v-if="selected">{{ text.slice(0, selected.start) }}<mark>{{ text.slice(selected.start, selected.end) }}</mark>{{ text.slice(selected.end) }}</template><template v-else>{{ text }}</template></div>
  <article v-else class="record-sheet">
    <header>
      <h2 :class="{ long: title.length > 14 }">{{ title }}</h2>
      <div class="record-fields">
        <span v-if="record.name">姓名<b>{{ record.name }}</b></span>
        <span v-if="record.department">{{ simulation ? '科室' : '科室 ID' }}<b>{{ record.department }}</b></span>
        <span v-if="record.inpatientNo">住院号<b>{{ record.inpatientNo }}</b></span>
        <span v-if="doc.time || doc.titleTime">{{ doc.time ? '完成时间' : '标题时间' }}<b>{{ doc.time || doc.titleTime }}</b></span>
      </div>
    </header>
    <section v-for="row in rows" :key="row.start" class="record-row"
      :class="{ problem: row.problem, signature: row.signature, current: row.current }">
      <strong v-if="row.heading.length"><component :is="part.marked ? 'mark' : 'span'" v-for="(part,i) in row.heading" :key="i">{{ part.text }}</component></strong>
      <div><component :is="part.marked ? 'mark' : 'span'" v-for="(part,i) in row.content" :key="i">{{ part.text }}</component></div>
    </section>
  </article>
</template>

<script>
import { fieldParts, overlaps } from './documentPreview'

export default {
  name: 'QcDocumentPreview',
  props: {
    doc: { type: Object, required: true },
    record: { type: Object, required: true },
    text: { type: String, required: true },
    sections: { type: Array, required: true },
    problems: { type: Array, required: true },
    selected: Object,
    raw: Boolean,
    simulation: Boolean
  },
  computed: {
    title() { return this.doc.originalTitle || this.doc.type || '住院文书' },
    rows() {
      return this.sections.map(section => ({
        start: section.start,
        signature: section.signature,
        current: this.selected && overlaps(section, this.selected),
        problem: this.problems.some(range => overlaps(section, range)),
        heading: fieldParts(this.text, section.start, section.bodyStart, this.selected),
        content: fieldParts(this.text, section.bodyStart, section.end, this.selected)
      }))
    }
  }
}
</script>

<style scoped>
.record-sheet, .record-original {
  margin: auto;
  max-width: 850px;
  overflow-wrap: anywhere;
  color: var(--color-text-primary);
  font-size: 16px;
  line-height: 1.85;
}
.record-original, .record-row > div { white-space: pre-wrap; tab-size: 6; }
.record-sheet { padding: 0 12px 16px; font-family: 'Noto Serif SC', 'Songti SC', SimSun, serif; }
.record-sheet h2 {
  text-align: center;
  margin: 4px 0 0;
  padding: 0 0 10px;
  font-size: 24px;
  letter-spacing: 0.2em;
  border-bottom: 2px solid #34484f;
}
.record-sheet h2.long { font-size: 18px; line-height: 1.5; letter-spacing: normal; }
.record-fields {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 5px 12px;
  padding: 10px 0;
  margin-bottom: 14px;
  border-bottom: 1px solid #ccd7da;
  font: 13px/1.6 -apple-system, 'Microsoft YaHei', sans-serif;
  color: var(--color-text-regular);
  font-variant-numeric: tabular-nums;
}
.record-fields b { margin-left: 7px; font-weight: 500; color: var(--color-text-primary); }
.record-row {
  display: flex;
  gap: 10px;
  border-left: 3px solid transparent;
  margin-bottom: 6px;
  padding: 6px 10px;
}
.record-row strong { flex-shrink: 0; max-width: 38%; min-width: 5em; font-weight: 700; }
.record-row.signature strong { min-width: 0; }
.record-row > div { min-width: 0; }
.record-row.signature { justify-content: flex-end; margin-top: 22px; }
.record-row.problem { background: #fff8e9; border-left-color: #d8a54e; }
.record-row.current { background: #fff2d6; border-left-color: #b67b1e; }
.record-sheet mark, .record-original mark { background: #ffdf8a; color: inherit; }
@media (max-width: 1440px) {
  .record-sheet, .record-original { font-size: 15px; line-height: 1.75; }
  .record-sheet { padding: 0; }
  .record-sheet h2 { font-size: 21px; }
  .record-row { padding: 4px 6px; gap: 6px; }
}
@media (max-height: 800px) {
  .record-row { margin-bottom: 4px; padding-block: 3px; }
  .record-row.signature { margin-top: 10px; }
  .record-sheet h2 { margin-top: 0; padding-bottom: 6px; }
  .record-fields { padding-block: 7px; margin-bottom: 10px; }
}
</style>
