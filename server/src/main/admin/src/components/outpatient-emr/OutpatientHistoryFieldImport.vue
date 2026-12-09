<template>
  <el-dialog title="从历史版本纳入字段" :visible="true" append-to-body width="min(960px, 94vw)"
    top="5vh" :close-on-click-modal="false" :before-close="close">
    <div class="history-fields">
      <label for="history-source">历史版本</label>
      <el-select id="history-source" v-model="sourceId" aria-label="历史版本" placeholder="选择来源版本"
        :disabled="saving || loadingSources || !sources.length" @change="loadFields">
        <el-option v-for="item in sources" :key="item.id" :value="item.id" :label="versionLabel(item)" />
      </el-select>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-else-if="loadingSources || loadingFields" role="status">正在读取历史模板…</p>
      <p v-else-if="!sources.length">该基准没有可用的已启用历史版本。</p>
      <p v-else-if="source && !rows.length">该版本没有可纳入的字段。</p>
      <template v-if="source && rows.length">
        <p>请对照来源模板原句，核对每个所选字段的临床含义。确认后可在当前基准逐项维护字段和提示词。</p>
        <div class="history-fields__groups">
          <section v-for="group in groups" :key="group.id">
            <div class="history-fields__heading">
              <strong>{{ group.label }}</strong>
              <el-checkbox :value="group.rows.every(row => row.selected)" :disabled="saving"
                :indeterminate="group.rows.some(row => row.selected) && !group.rows.every(row => row.selected)"
                @change="selectGroup(group, $event)">全选本章（{{ group.rows.length }}）</el-checkbox>
            </div>
            <div v-for="row in group.rows" :key="row.id" class="history-fields__row">
              <el-checkbox v-model="row.selected" :disabled="saving" :aria-label="'选择字段 ' + row.id">
                {{ row.name }}<small v-if="row.name !== row.id">（{{ row.id }}）</small>
              </el-checkbox>
              <div>
                <div class="history-fields__clause" v-if="row.hasClause">原句　{{ row.before }}<mark>〔{{ row.name }}〕</mark>{{ row.after }}</div>
                <div v-else class="history-fields__clause">来源模板未找到该字段的原句。</div>
                <el-input v-model="row.meaning" :label="row.id + ' 的临床含义'" maxlength="2000"
                  placeholder="请填写该字段的具体临床含义" :disabled="saving" />
              </div>
            </div>
          </section>
        </div>
      </template>
    </div>
    <span slot="footer">
      <el-button :disabled="saving" @click="close">取消</el-button>
      <el-button v-if="error" :disabled="saving" @click="refresh">重新读取版本</el-button>
      <el-button type="primary" :disabled="!canSave" :loading="saving" @click="submit">
        确认纳入{{ selected.length ? ' ' + selected.length + ' 个字段' : '' }}
      </el-button>
    </span>
  </el-dialog>
</template>

<script>
import http from '../../api/http'
import { historyFieldRow, outpatientSourceClauses } from '../../utils/outpatientEmrPreview'
import { requireSnapshotDetail } from '../../utils/outpatientEmrTemplateContract'

export default {
  name: 'OutpatientHistoryFieldImport',
  props: { baseline: { type: Object, required: true } },
  data() {
    return { sources: [], sourceId: '', source: null, rows: [], loadingSources: false, loadingFields: false,
      saving: false, error: '', generation: 0 }
  },
  computed: {
    basePath() { return '/admin/api/outpatient-emr/templates/' + encodeURIComponent(this.baseline.id) },
    selected() { return this.rows.filter(row => row.selected) },
    canSave() { return !this.error && !this.saving && !this.loadingFields && this.source
      && this.selected.length > 0 && this.selected.every(row => row.meaning.trim()) },
    groups() {
      const groups = new Map()
      for (const row of this.rows) {
        if (!groups.has(row.chapterId)) groups.set(row.chapterId, { id: row.chapterId, label: row.chapter, rows: [] })
        groups.get(row.chapterId).rows.push(row)
      }
      return [...groups.values()]
    }
  },
  created() { this.loadSources() },
  beforeDestroy() { this.generation++ },
  methods: {
    close() { if (!this.saving) this.$emit('close') },
    refresh() { this.$emit('reload') },
    versionLabel(item) {
      return [item.templateName, new Date(item.receivedAt).toLocaleString(), item.templateHash.slice(0, 12),
        item.fieldCount + ' 个字段'].join(' · ')
    },
    eligible(item) {
      return item && item.baseline === false && item.templateState === 'enabled' && item.id !== this.baseline.id
        && item.idOrg === this.baseline.idOrg && item.templateId === this.baseline.templateId
    },
    selectGroup(group, selected) { group.rows.forEach(row => { row.selected = selected }) },
    async loadSources() {
      if (this.baseline.baseline !== true || this.baseline.templateState === 'deleted') return
      const generation = ++this.generation
      this.loadingSources = true
      try {
        const data = await http.get(this.basePath + '/import-sources')
        if (generation !== this.generation) return
        this.sources = data.filter(item => this.eligible(item))
        if (this.sources.length === 1) {
          this.sourceId = this.sources[0].id
          await this.loadFields()
        }
      } catch (error) {
        if (generation === this.generation) this.error = error.message || '历史版本读取失败'
      } finally {
        this.loadingSources = false
      }
    },
    async loadFields() {
      const generation = ++this.generation
      this.source = null
      this.rows = []
      this.error = ''
      if (!this.sources.some(item => item.id === this.sourceId)) return
      this.loadingFields = true
      try {
        const data = await http.get(this.basePath + '/import-sources/' + encodeURIComponent(this.sourceId))
        if (generation !== this.generation) return
        const source = requireSnapshotDetail(data)
        if (source.id !== this.sourceId || !this.eligible(source)) throw new Error('来源模板身份与当前选择不一致')
        const clauses = outpatientSourceClauses(source.templateHtml, source.parseResult.fields)
        this.rows = source.fields.map(policy => historyFieldRow(policy, clauses.partsFor(policy.originalField)))
        this.source = source
      } catch (error) {
        if (generation === this.generation) this.error = error.message || '候选字段读取失败'
      } finally {
        if (generation === this.generation) this.loadingFields = false
      }
    },
    async submit() {
      if (!this.canSave) return
      this.saving = true
      const generation = this.generation
      try {
        const detail = requireSnapshotDetail(await http.post(this.basePath + '/fields/import', {
          expectedRevision: this.baseline.revision, sourceSnapshotId: this.source.id, sourceRevision: this.source.revision,
          fields: this.selected.map(row => ({ fieldId: row.id, meaning: row.meaning.trim() }))
        }))
        if (generation !== this.generation) return
        if (detail.id !== this.baseline.id) throw new Error('返回的基准模板身份与当前模板不一致')
        this.$emit('saved', detail)
      } catch (error) {
        if (generation === this.generation) this.error = error.message || '纳入字段失败'
      } finally { if (generation === this.generation) this.saving = false }
    }
  }
}
</script>

<style scoped>
.history-fields { display: grid; gap: 10px; }
.history-fields p { margin: 0; color: var(--color-text-secondary); }
.history-fields [role="alert"] { color: #a43628; }
.history-fields__groups { max-height: 52vh; overflow-y: auto; }
.history-fields__heading, .history-fields__row { display: grid; grid-template-columns: minmax(110px, 24%) 1fr; gap: 12px; align-items: start; }
.history-fields__heading { background: #f1f6f4; padding: 10px; position: sticky; top: 0; z-index: 1; }
.history-fields__row { padding: 10px; border-bottom: 1px solid var(--border-color-light); }
.history-fields__row small { overflow-wrap: anywhere; }
.history-fields__clause { margin-bottom: 5px; line-height: 1.5; }
.history-fields__clause mark { background: #e0f2e8; color: #185d47; }
</style>
