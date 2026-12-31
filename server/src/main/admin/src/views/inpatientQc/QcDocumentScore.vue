<template>
  <span class="doc-score" :class="{ compact }">
    <strong v-if="value.score != null" :class="{ 'ipqc-warn': value.provisional }">
      {{ value.provisional ? '暂计' : '得分' }} {{ value.score }} / {{ value.maxScore }} 分
    </strong>
    <strong v-else class="ipqc-muted">暂无可计分结论</strong>
    <template v-if="!compact">
      <span>该文书扣 {{ value.deductions }} 分</span>
      <span v-if="value.timingDeduction">含时限 {{ value.timingDeduction }} 分</span>
      <span>{{ value.unresolved }} 个问题</span>
      <span v-if="value.pending" class="ipqc-warn">{{ value.pending }} 项待核实</span>
      <span v-if="value.untested" class="ipqc-muted">{{ value.untested }} 条未模拟</span>
      <span v-if="value.confirmedVeto" class="ipqc-warn">否决项仅在住院汇总中扣分</span>
    </template>
  </span>
</template>

<script>
export default {
  name: 'QcDocumentScore',
  props: { value: { type: Object, required: true }, compact: Boolean }
}
</script>

<style scoped>
.doc-score { display: inline-flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; font-variant-numeric: tabular-nums; }
.doc-score strong { font-size: 15px; }
.doc-score.compact strong { font-size: 13px; }
</style>
