<template>
  <section v-loading="loading" class="page-surface">
    <div class="ipqc-bar">
      <el-button size="small" icon="el-icon-arrow-left" @click="close">{{ fromRecord ? '返回病历' : '返回列表' }}</el-button>
      <strong>住院病历质量检查评分表</strong>
      <code-tag v-if="sheet" :value="'修订 ' + sheet.revision" />
      <span class="ipqc-muted">原表 19 项 · 65 组条款 · 本期 12 项涉及 53 分</span>
      <span class="ipqc-spacer" />
      <status-pill v-if="!canEdit">只读</status-pill>
      <el-button v-if="dirty" size="small" @click="reset">放弃修改</el-button>
      <el-button v-if="canEdit && item && item.included" type="primary" size="small" :disabled="!dirty || !how.trim()" @click="save">保存新版</el-button>
    </div>
    <el-alert v-if="error" type="error" :title="error" show-icon @close="error = ''" />
    <div v-if="item" class="page-section ipqc-grid ipqc-standard">
      <nav class="ipqc-nav" aria-label="评分项目">
        <button v-for="x in sheet.items" :key="x.id" :class="{active: x.id === item.id}" @click="select(x)">
          <strong>{{ x.id }}　{{ x.title }}</strong>
          <span>{{ x.included ? x.scope : '仅供对照' }} · {{ points(x) }}{{ x.how !== x.defaultHow || x.supplement ? ' · 已调整' : '' }}</span>
        </button>
      </nav>
      <article class="ipqc-pane">
        <div class="ipqc-bar">
          <h3>{{ item.id }}　{{ item.title }}</h3>
          <status-pill :tone="item.included ? 'success' : 'muted'">{{ points(item) }}</status-pill>
          <span class="ipqc-muted">附件 7 · 第 {{ item.page }} 页</span>
        </div>
        <p>{{ item.what }}</p>
        <el-tabs v-model="tab" @tab-click="openTab">
          <el-tab-pane label="原表条款" name="source">
            <section v-for="clause in item.clauses" :key="clause.key" class="ipqc-block">
              <div class="ipqc-bar">
                <code-tag :value="clause.key" /><strong>{{ clause.label }}</strong>
                <status-pill v-if="!clause.included">本期不评</status-pill>
                <status-pill v-else-if="clause.key === '05.1' || clause.key === '15.1'" tone="warning">
                  {{ clause.key === '05.1' ? '首页填报不评' : '只核普通出院' }}
                </status-pill>
              </div>
              <p>{{ clause.req }}</p>
              <div class="ipqc-note">{{ clause.score }}</div>
            </section>
          </el-tab-pane>
          <el-tab-pane v-if="item.included" label="核对要求与试评" name="edit">
            <div class="ipqc-bar">
              <h4>核对要求</h4>
              <span v-if="dirty" class="ipqc-warn">未保存草稿</span>
              <span class="ipqc-spacer" />
              <el-button v-if="canEdit" type="text" title="恢复默认核对要求，并清空机构补充" @click="defaults">恢复默认</el-button>
            </div>
            <el-input v-model="how" :readonly="!canEdit" type="textarea" aria-label="核对要求" :rows="4" maxlength="4000" show-word-limit @input="invalidate" />
            <details><summary>默认核对要求</summary><p>{{ item.defaultHow }}</p></details>
            <h4>机构补充</h4>
            <el-input v-model="supplement" :readonly="!canEdit" type="textarea" :rows="3" maxlength="2000" show-word-limit
              aria-label="机构补充" placeholder="补充本机构记录位置和例外，不改变原表计分。请勿填写患者信息。" @input="invalidate" />
            <div class="ipqc-bar ipqc-space">
              <el-button type="primary" size="small" :disabled="!how.trim()" title="用示例病历试评" @click="trial">示例试评</el-button>
              <span class="ipqc-muted">{{ simulation ? '模拟结果固定，修改要求后仅更新提示词。' : '使用本机构 AI，不读取患者病历，不保存试评结果。' }}</span>
            </div>
            <div v-if="preview" class="ipqc-note">
              <details><summary>{{ dirty ? '草稿提示词' : '当前生效提示词' }}</summary><div class="ipqc-prompt">{{ preview.prompt }}</div></details>
              <details><summary>示例病历 · {{ preview.admissionId }}</summary>
                <div v-for="(body, name) in preview.documents" :key="name"><strong>{{ name }}</strong><p class="ipqc-pre">{{ body }}</p></div>
              </details>
              <h4>{{ simulation ? '模拟结果' : 'AI 试评结果' }} · {{ outcome }}</h4>
              <div v-for="c in previewChecks" :key="[c.documentId, c.clause, c.defect, c.event].join('/')" class="ipqc-check">
                <code-tag :value="c.clause" /> <strong>{{ c.label }}</strong> · {{ c.documentId }} · {{ c.verdict }}
                <div :class="{ 'ipqc-warn': c.defect }">{{ c.explanation }}</div>
                <div v-if="c.advice"><strong>建议</strong> {{ c.advice }}</div>
                <details v-if="c.evidence"><summary>原文摘录</summary>{{ c.evidence }}</details>
              </div>
            </div>
          </el-tab-pane>
          <el-tab-pane label="全表备注" name="notes">
            <section v-for="note in sheet.notes" :key="note[0]" class="ipqc-block">
              <strong>{{ note[0] }}</strong><p>{{ note[1] }}</p><div class="ipqc-note">产品处理 · {{ note[2] }}</div>
            </section>
          </el-tab-pane>
          <el-tab-pane label="评分表原图" name="image">
            <div ref="scan" class="ipqc-scan"><img v-if="imageUrl" ref="image" :src="imageUrl" alt="浙江省住院病历质量检查评分表 2021 版原图" @load="locate" /></div>
          </el-tab-pane>
          <el-tab-pane label="修改记录" name="history">
            <p v-if="!changes.length" class="ipqc-muted">本机构尚未修改这个项目。</p>
            <section v-for="x in changes" :key="x.revision" class="ipqc-block">
              <div class="ipqc-bar">
                <code-tag :value="'修订 ' + x.revision" /> {{ x.editedAt }} · {{ x.editor }}
                <el-button v-if="canEdit" size="mini" title="使用此版本作为草稿" @click="restore(x)">载入草稿</el-button>
              </div>
              <p class="ipqc-pre">{{ x.how }}</p>
              <div class="ipqc-note ipqc-pre">{{ x.supplement || '无机构补充' }}</div>
            </section>
          </el-tab-pane>
        </el-tabs>
      </article>
    </div>
  </section>
</template>
<script>
import api from '../../api/inpatientQc'
import { reviewOrder } from './inpatientResults'
import { CodeTag, StatusPill } from '../../components/ui'

export default {
  name: 'QcStandard',
  components: { CodeTag, StatusPill },
  props: { canEdit: Boolean, simulation: Boolean, fromRecord: Boolean },
  data() {
    return { sheet: null, id: '04', tab: 'source', loading: false, error: '', history: [],
      how: '', supplement: '', preview: null, imageUrl: '', disposed: false }
  },
  computed: {
    item() { return this.sheet && this.sheet.items.find(x => x.id === this.id) },
    changes() { return this.history.filter(x => x.itemId === this.id) },
    dirty() { return this.item && (this.how !== this.item.how || this.supplement !== this.item.supplement) },
    previewChecks() {
      const labels = new Map(this.item.clauses.map(c => [c.key, c.label]))
      return reviewOrder(this.preview.checks).map(c => ({ ...c, label: labels.get(c.clause) }))
    },
    outcome() {
      const p = this.preview.result.projects[0]
      if (p.remaining != null) return p.remaining + ' / ' + p.points + ' 分'
      return '试扣 ' + p.deduction + ' 分' + (p.pending ? ' · 待核实' : '') + (p.untested ? ' · 含未模拟条款' : '')
    }
  },
  async created() {
    this.loading = true
    try {
      this.sheet = await api.standard()
      this.reset()
    } catch (e) { this.error = e.message }
    finally { this.loading = false }
  },
  beforeDestroy() {
    this.disposed = true
    if (this.imageUrl) URL.revokeObjectURL(this.imageUrl)
  },
  methods: {
    points(x) { return x.points == null ? '时限单列' : x.points + ' 分' },
    invalidate() { this.preview = null },
    reset() { this.how = this.item.how; this.supplement = this.item.supplement; this.invalidate() },
    defaults() { this.how = this.item.defaultHow; this.supplement = ''; this.invalidate() },
    restore(x) { this.how = x.how; this.supplement = x.supplement; this.invalidate(); this.tab = 'edit' },
    draft() { return { itemId: this.id, baseRevision: this.sheet.revision, how: this.how, supplement: this.supplement } },
    async discard() {
      if (!this.dirty) return true
      try {
        await this.$confirm('“' + this.item.title + '”有未保存的修改，离开后将丢失。', '放弃本次修改？',
          { confirmButtonText: '放弃修改', cancelButtonText: '继续编辑' })
        return true
      } catch { return false }
    },
    async close() { if (await this.discard()) this.$emit('close') },
    async select(x) {
      if (x === this.item || !(await this.discard())) return
      this.id = x.id
      if (!x.included && this.tab === 'edit') this.tab = 'source'
      this.reset()
      if (this.tab === 'image') this.locate()
      this.$el.querySelector('.ipqc-pane').scrollTop = 0
    },
    async openTab(tab) {
      try {
        if (tab.name === 'history') this.history = await api.history()
        if (tab.name !== 'image') return
        if (this.imageUrl) { this.locate(); return }
        const blob = await api.image()
        if (!this.disposed && !this.imageUrl) this.imageUrl = URL.createObjectURL(blob)
      } catch (e) { this.error = e.message }
    },
    locate() {
      this.$nextTick(() => {
        const image = this.$refs.image
        if (image && image.naturalWidth) this.$refs.scan.scrollTop = (this.item.imageY - 8) * image.clientWidth / image.naturalWidth
      })
    },
    async trial() {
      this.loading = true
      this.error = ''
      try { this.preview = await api.preview(this.draft()) }
      catch (e) { this.error = e.message }
      finally { this.loading = false }
    },
    async save() {
      try {
        await this.$confirm('“' + this.item.title + '”的新要求从本机构下次质控起生效，已有结果保留原版本。',
          '保存为新版本', { confirmButtonText: '保存新版' })
        this.loading = true
        this.sheet = await api.save(this.draft())
        this.reset()
        this.error = ''
        if (this.tab === 'history') this.history = await api.history()
        this.$message.success('已保存至修订 ' + this.sheet.revision)
      } catch (e) { if (e.message) this.error = e.message }
      finally { this.loading = false }
    }
  }
}
</script>
