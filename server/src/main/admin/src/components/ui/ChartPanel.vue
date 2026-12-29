<template>
  <section class="chart-panel">
    <header v-if="title || subtitle || $slots.actions" class="chart-panel__header">
      <div class="chart-panel__title-group">
        <span v-if="title" class="chart-panel__title">{{ title }}</span>
        <span v-if="subtitle" class="chart-panel__subtitle">{{ subtitle }}</span>
      </div>
      <div v-if="$slots.actions" class="chart-panel__actions">
        <slot name="actions" />
      </div>
    </header>
    <div v-if="empty" class="chart-panel__empty">{{ emptyText }}</div>
    <slot v-else />
  </section>
</template>

<script>
export default {
  name: 'ChartPanel',
  props: {
    title: {
      type: String,
      default: ''
    },
    subtitle: {
      type: String,
      default: ''
    },
    empty: {
      type: Boolean,
      default: false
    },
    emptyText: {
      type: String,
      default: '暂无图表数据'
    }
  }
}
</script>

<style scoped>
.chart-panel {
  min-width: 0;
  padding: 14px 16px;
  background: #fff;
  border: 1px solid var(--border-color-base);
  border-radius: var(--radius-card);
}

.chart-panel__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
  flex-wrap: wrap;
}

.chart-panel__title-group {
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}

.chart-panel__title {
  color: var(--color-text-primary);
  font-size: 15px;
  font-weight: 500;
}

.chart-panel__subtitle {
  color: var(--color-text-secondary);
  font-size: 12px;
}

.chart-panel__actions {
  max-width: 100%;
}

.chart-panel__empty {
  min-height: 280px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--color-text-secondary);
  font-size: 13px;
}
</style>
