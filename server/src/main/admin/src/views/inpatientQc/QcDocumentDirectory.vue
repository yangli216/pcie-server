<template>
  <nav class="ipqc-directory" aria-label="住院文书目录" @keydown.esc="$emit('close')">
    <div class="directory-header">
      <button type="button" class="directory-overview" :aria-current="overview ? 'page' : null" @click="$emit('overview')">
        <i class="el-icon-tickets" aria-hidden="true" />病历总览（{{ entries.length }}）
      </button>
      <button type="button" aria-label="收起文书目录" title="收起文书目录" @click="$emit('close')">
        <i class="el-icon-d-arrow-left" aria-hidden="true" />
      </button>
    </div>
    <el-input v-model.trim="query" clearable size="small" prefix-icon="el-icon-search" placeholder="搜索文书" aria-label="搜索文书" />
    <div class="directory-scroll">
      <p v-if="!groups.length" class="ipqc-muted">没有匹配的文书</p>
      <div v-for="group in groups" :key="group.name">
        <button type="button" class="directory-group" :aria-expanded="String(isOpen(group.name))" @click="toggle(group.name)">
          <i :class="isOpen(group.name) ? 'el-icon-caret-bottom' : 'el-icon-caret-right'" aria-hidden="true" />
          <i class="el-icon-document" aria-hidden="true" />
          {{ group.name }}（{{ group.items.length }}）
        </button>
        <template v-if="isOpen(group.name)">
          <button v-for="item in group.items" :key="item.doc.id" type="button" class="directory-entry"
            :aria-current="!overview && activeId === item.doc.id ? 'true' : null" :title="item.hint"
            :aria-label="item.hint" @click="$emit('choose', item.doc)">
            <span class="directory-dot" aria-hidden="true" :class="item.tone" />
            <span class="directory-title">{{ item.doc.originalTitle || item.doc.type }}</span>
            <span v-if="item.courseNumber" class="directory-number">第 {{ item.courseNumber }} 份</span>
          </button>
        </template>
      </div>
    </div>
  </nav>
</template>

<script>
// Display groups only. Eligibility and scoring always come from the server.
const categories = [
  ['病案首页', /病案首页/],
  ['入院记录', /入院记录/],
  ['病程记录', /病程|查房|交班记录|接班记录|阶段小结/],
  ['出院记录', /出院记录|出院小结/],
  ['护理记录', /护理/],
  ['评估量表', /评估|量表|评分表/],
  ['其他文书', /.*/]
]

export default {
  name: 'QcDocumentDirectory',
  props: { entries: { type: Array, required: true }, activeId: String, overview: Boolean },
  data() { return { query: '', expanded: [] } },
  computed: {
    groups() {
      const groups = categories.map(([name]) => ({ name, items: [] }))
      const keyword = this.query.toLowerCase()
      for (const item of this.entries) {
        if (!item.title.toLowerCase().includes(keyword)) continue
        const index = categories.findIndex(([, match]) => match.test(item.doc.type || item.title))
        groups[index].items.push(item)
      }
      return groups.filter(g => g.items.length)
    }
  },
  watch: {
    query(value) {
      if (value) this.expanded = this.groups.map(group => group.name)
      else this.reveal()
    },
    activeId: 'reveal',
    overview: 'reveal'
  },
  mounted() { this.reveal() },
  methods: {
    isOpen(name) { return this.expanded.includes(name) },
    toggle(name) {
      if (this.isOpen(name)) this.expanded = this.expanded.filter(n => n !== name)
      else this.expanded.push(name)
    },
    reveal() {
      if (this.overview || !this.activeId) return
      const group = this.groups.find(g => g.items.some(item => item.doc.id === this.activeId))
      if (!group) { this.query = ''; return }
      if (!this.isOpen(group.name)) this.expanded.push(group.name)
      this.$nextTick(() => {
        const current = this.$el && this.$el.querySelector('.directory-entry[aria-current]')
        if (current) current.scrollIntoView({ block: 'nearest' })
      })
    }
  }
}
</script>

<style scoped>
.ipqc-directory {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
  padding: 9px 8px;
  gap: 6px;
  background: #fff;
  border: 1px solid var(--border-color-base);
  border-radius: 8px;
  box-shadow: var(--shadow-card);
}
.directory-header { display: flex; gap: 4px; }
.directory-scroll { min-height: 0; overflow: auto; overscroll-behavior: contain; }
.ipqc-directory button {
  display: flex;
  align-items: center;
  text-align: left;
  gap: 6px;
  padding: 0 7px;
  min-height: 34px;
  font: inherit;
  font-size: 13px;
  color: var(--color-text-primary);
  border: none;
  border-radius: 4px;
  background: none;
  cursor: pointer;
}
.directory-overview { flex: 1; }
.directory-header button, .directory-scroll .directory-group { font-weight: 600; }
.directory-scroll button { width: 100%; }
.directory-scroll .directory-entry { padding-left: 24px; }
.directory-dot { width: 7px; height: 7px; flex: none; border-radius: 50%; background: #9ba7b0; }
.directory-dot.reviewed { background: var(--color-primary); }
.directory-dot.pending { background: #5586d2; }
.directory-dot.draft { background: #e7a530; }
.directory-dot.failed { background: #cf5649; }
.directory-title { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.directory-number { flex: none; font-size: 12px; font-variant-numeric: tabular-nums; }
.ipqc-directory button:hover { background: var(--background-color-base); }
.ipqc-directory button[aria-current] { color: var(--color-primary-hover); background: var(--color-primary-soft); }
</style>
