<template>
  <el-dialog :visible="visible" title="批量质控进度" width="min(800px, 90vw)" append-to-body @close="$emit('update:visible', false)">
    <div class="emr-qc-page__task-dialog-header">
      <span role="status">已处理 {{ task.finished }} / {{ task.total }} 次住院 · 部分成功 {{ task.partialCount || 0 }} · 需重试 {{ retries }}</span>
      <el-button size="small" icon="el-icon-refresh" :loading="loading" @click="$emit('refresh')">刷新</el-button>
    </div>
    <el-progress class="emr-qc-page__task-progress" :percentage="percentage" :status="progressStatus" :stroke-width="8" :show-text="false" />
    <el-alert v-if="failedToLoad" title="进度暂时不可用，请刷新进度" type="warning" :closable="false" />
    <el-table :data="items" max-height="400" size="small" aria-label="批量质控进度明细" empty-text="暂无任务明细">
      <el-table-column label="住院编号" min-width="180" prop="id" show-overflow-tooltip />
      <el-table-column label="结果" width="120">
        <template #default="{row}"><status-pill :tone="row.tone" :label="row.label" /></template>
      </el-table-column>
      <el-table-column label="说明" min-width="230" prop="reason" show-overflow-tooltip />
    </el-table>
    <div v-if="retries" slot="footer">
      <el-button size="small" :disabled="running" @click="$emit('retry')">{{ task.status === 'interrupted' ? '重试未完成项' : '重试失败项' }}</el-button>
    </div>
  </el-dialog>
</template>

<script>
import { StatusPill } from '../../components/ui'

export default {
  name: 'QcTaskProgress',
  components: { StatusPill },
  props: {
    task: { type: Object, required: true }, visible: Boolean, loading: Boolean, failedToLoad: Boolean, running: Boolean
  },
  computed: {
    percentage() { return this.task.total ? Math.round(this.task.finished * 100 / this.task.total) : 0 },
    retries() { return Object.keys(this.task.failed || {}).length },
    progressStatus() {
      if (this.task.status === 'failed') return 'exception'
      if (this.retries) return 'warning'
      return this.task.status === 'completed' ? 'success' : undefined
    },
    items() {
      const { admissionIds, failed, finished } = this.task
      const ordered = Array.isArray(admissionIds)
      return (ordered ? admissionIds : Object.keys(failed || {})).map((id, index) => {
        const retry = Object.prototype.hasOwnProperty.call(failed || {}, id)
        if (retry) {
          const interrupted = ordered && index >= finished && this.task.status === 'interrupted'
          return { id, label: interrupted ? '已中断' : '需重试', tone: 'warning', reason: failed[id] }
        }
        if (index < finished) return { id, label: '成功', tone: 'success', reason: '--' }
        return { id, label: '待处理', tone: 'muted', reason: '--' }
      })
    }
  }
}
</script>
