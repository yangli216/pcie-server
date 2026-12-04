<template>
  <emr-qc-view v-if="detailId" :key="detailId" :audit-record-id="detailId" @close="detailId = ''" />
  <div v-else class="page-surface qc-log-page">
    <admin-filter-bar>
      <div class="qc-log-page__filters">
        <div><label class="filter-label" for="qc-log-dates">质控时间段</label>
          <el-date-picker id="qc-log-dates" v-model="filters.dates" type="daterange" value-format="yyyy-MM-dd" size="small" start-placeholder="开始日期" end-placeholder="结束日期" range-separator="至" :clearable="false" />
        </div>
        <div><span class="filter-label">总分区间</span><div class="qc-log-page__scores">
          <el-input v-model="filters.scoreMin" size="small" placeholder="下限" inputmode="numeric" aria-label="总分下限" />
          <span>–</span><el-input v-model="filters.scoreMax" size="small" placeholder="上限" inputmode="numeric" aria-label="总分上限" />
        </div></div>
        <div><label class="filter-label" for="qc-log-region">区域</label>
          <el-select id="qc-log-region" v-model="filters.idRegion" size="small" clearable filterable placeholder="全部区域" @change="filters.orgKey = ''">
            <el-option v-for="item in regionOptions" :key="item.id" :value="item.id" :label="item.name" />
          </el-select>
        </div>
        <div><label class="filter-label" for="qc-log-org">机构</label>
          <el-select id="qc-log-org" v-model="filters.orgKey" size="small" clearable filterable placeholder="全部机构" :loading="optionsLoading">
            <el-option v-for="item in visibleOrgs" :key="orgKey(item)" :value="orgKey(item)" :label="`${item.orgName || item.hisOrgId || item.idOrg}（${item.hisOrgId || item.idOrg}）`" />
          </el-select>
        </div>
        <div><label class="filter-label" for="qc-log-patient">患者姓名</label>
          <el-input id="qc-log-patient" v-model="filters.patientName" size="small" maxlength="64" clearable placeholder="输入患者姓名…" @keyup.enter.native="search" />
        </div>
        <div><label class="filter-label" for="qc-log-status">质控状态</label>
          <el-select id="qc-log-status" v-model="filters.qcStatus" size="small">
            <el-option label="全部" value="all" /><el-option label="已有质控结果" value="analyzed" />
          </el-select>
        </div>
        <div class="qc-log-page__actions"><el-button size="small" type="primary" @click="search">查询</el-button><el-button size="small" @click="reset">重置</el-button></div>
      </div>
    </admin-filter-bar>
    <div v-if="optionsError" role="alert"><el-alert :title="optionsError" type="error" :closable="false" /><el-button size="small" @click="loadOptions">重试机构选项</el-button></div>
    <section class="page-section page-section--table" v-loading="loading" aria-label="AI 门诊病历质控日志">
      <div class="page-section__header"><h2 class="page-section__title">AI 门诊病历质控日志</h2><span class="page-section__meta">仅作 AI 书写参考，不代表质控通过或医学审核通过</span></div>
      <p class="qc-log-page__hint">每份病历展示最近一次质控结果；历史快照不能证明当前病历状态，人工调整计入当前得分。</p>
      <div v-if="listError" role="alert"><el-alert :title="listError" type="error" :closable="false" /><el-button size="small" @click="loadData">重试</el-button></div>
      <p v-else-if="loading" role="status" class="qc-log-page__hint">加载中…</p>
      <div v-else-if="!records.length" class="qc-log-page__empty" role="status">暂无质控日志，请调整查询条件</div>
      <el-table v-else :data="records" aria-label="质控日志列表">
        <el-table-column prop="orgName" label="机构" min-width="180" show-overflow-tooltip />
        <el-table-column label="患者" min-width="140" show-overflow-tooltip><template slot-scope="{ row }">{{ [row.patientName, row.gender, row.age ? `${row.age} 岁` : ''].filter(Boolean).join(' / ') || '未记录' }}</template></el-table-column>
        <el-table-column label="科室 / 医生" min-width="140" show-overflow-tooltip><template slot-scope="{ row }">{{ [row.deptName, row.doctorName].filter(Boolean).join(' / ') || '未记录' }}</template></el-table-column>
        <el-table-column prop="templateName" label="文书模板" min-width="140" show-overflow-tooltip />
        <el-table-column label="就诊时间" min-width="160"><template slot-scope="{ row }">{{ formatDateTime(row.visitTime) }}</template></el-table-column>
        <el-table-column label="质控时间" min-width="160"><template slot-scope="{ row }">{{ formatDateTime(row.analyzedAt) }}</template></el-table-column>
        <el-table-column label="质控状态" min-width="150"><template slot-scope="{ row }"><status-pill tone="muted" :label="row.snapshotIncomplete ? '旧记录信息不全' : '已有结果（待核验）'" /></template></el-table-column>
        <el-table-column label="总分" width="70"><template slot-scope="{ row }">{{ row.score == null ? '--' : row.score }}<sup v-if="row.resultSource === 'manual'" title="结果已经人工调整">人</sup></template></el-table-column>
        <el-table-column label="问题" width="100"><template slot-scope="{ row }">{{ row.findingCount == null ? '--' : row.findingCount }}<span v-if="row.highSeverityCount"> · 重点 {{ row.highSeverityCount }}</span></template></el-table-column>
        <el-table-column label="操作" width="80" fixed="right"><template slot-scope="{ row }"><el-button type="text" size="small" :disabled="row.snapshotIncomplete" @click="detailId = row.idQcRecord">详情</el-button></template></el-table-column>
      </el-table>
      <div class="page-footer"><admin-pagination :current.sync="current" :size.sync="size" :total="total" @change="loadData" /></div>
    </section>
  </div>
</template>
<script>
import { AdminFilterBar, AdminPagination, StatusPill } from '../components/ui'
import EmrQcView from './EmrQcView.vue'
import { fetchQcLogs, fetchQcLogOptions } from '../api/emrQcLogs'
import { qcLogQuery, orgKey, defaultQcLogFilters } from '../utils/emrQcLogs'
import { formatDateTime } from '../utils/admin'

export default {
  name: 'EmrQcLogView',
  components: { AdminFilterBar, AdminPagination, StatusPill, EmrQcView },
  data() { return { filters: defaultQcLogFilters(), applied: {}, options: [], optionsError: '', optionsLoading: false, records: [], total: 0, current: 1, size: 10, loading: false, listError: '', listSequence: 0, optionsSequence: 0, detailId: '' } },
  computed: {
    regionOptions() { return [...new Map(this.options.filter(x => x.idRegion).map(x => [x.idRegion, { id: x.idRegion, name: x.regionName || x.idRegion }])).values()] },
    visibleOrgs() { return this.options.filter(x => !this.filters.idRegion || x.idRegion === this.filters.idRegion) }
  },
  mounted() { this.loadOptions(); this.search() },
  beforeDestroy() { this.listSequence++; this.optionsSequence++ },
  methods: {
    orgKey, formatDateTime,
    async loadOptions() {
      const sequence = ++this.optionsSequence; this.optionsLoading = true; this.optionsError = ''; this.options = []
      try { const options = await fetchQcLogOptions(); if (sequence === this.optionsSequence) this.options = options || [] }
      catch (error) { if (sequence === this.optionsSequence) this.optionsError = `机构选项加载失败：${error.message}` }
      finally { if (sequence === this.optionsSequence) this.optionsLoading = false }
    },
    search() {
      try { this.applied = qcLogQuery(this.filters, this.options) }
      catch (error) { this.$message.warning(error.message); return }
      this.current = 1; return this.loadData()
    },
    reset() { this.filters = defaultQcLogFilters(); return this.search() },
    async loadData() {
      const sequence = ++this.listSequence; this.loading = true; this.listError = ''; this.records = []; this.total = 0
      try {
        const page = await fetchQcLogs({ ...this.applied, current: this.current, size: this.size })
        if (sequence === this.listSequence) { this.records = page.records || []; this.total = page.total || 0 }
      } catch (error) { if (sequence === this.listSequence) this.listError = `日志加载失败：${error.message}` }
      finally { if (sequence === this.listSequence) this.loading = false }
    }
  }
}
</script>
<style scoped>
.qc-log-page__filters { display: flex; flex-wrap: wrap; align-items: flex-end; gap: 12px 16px; }
.qc-log-page__filters > div { min-width: 140px; max-width: 360px; }
.qc-log-page__filters .filter-label { display: block; margin-bottom: 6px; }
.qc-log-page__scores { display: flex; align-items: center; gap: 6px; width: 180px; }
.qc-log-page__actions { display: flex; align-items: center; }
.qc-log-page__empty { padding: 48px 20px; text-align: center; color: var(--text-color-secondary); }
.qc-log-page__hint { color: var(--text-color-secondary); padding: 8px 20px; margin: 0; font-size: 12px; }
.qc-log-page { display: flex; flex-direction: column; gap: 16px; }
</style>
