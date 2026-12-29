<template>
  <section class="admin-filter-bar">
    <div class="admin-filter-bar__main">
      <slot />
    </div>
    <div v-if="$slots.actions" class="admin-filter-bar__actions">
      <slot name="actions" />
    </div>
  </section>
</template>

<script>
export default {
  name: 'AdminFilterBar'
}
</script>

<style scoped>
.admin-filter-bar {
  min-width: 0;
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 10px 16px;
  padding: 12px 16px;
  background: #fff;
  border: 1px solid var(--border-color-base);
  border-radius: var(--radius-card);
}

.admin-filter-bar__main {
  flex: 1 1 540px;
  min-width: 0;
}

.admin-filter-bar__actions {
  display: flex;
  justify-content: flex-end;
  margin-left: auto;
  flex-wrap: wrap;
  max-width: 100%;
}
</style>
