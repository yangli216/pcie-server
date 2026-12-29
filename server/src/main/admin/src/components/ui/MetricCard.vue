<template>
  <component
    :is="componentType"
    :to="to || null"
    :type="componentType === 'button' ? 'button' : null"
    :class="['metric-card', isInteractive ? 'metric-card--clickable' : '', toneClass]"
    @click="handleClick"
  >
    <div class="metric-card__label">
      {{ label }}
      <i v-if="to" class="el-icon-arrow-right" aria-hidden="true"></i>
    </div>
    <div class="metric-card__value">{{ value }}</div>
    <div v-if="growthText" :class="['metric-card__growth', growthUp ? 'is-up' : 'is-down']">
      <i :class="growthIcon" aria-hidden="true"></i>
      <span>{{ growthText }}</span>
    </div>
    <div v-if="desc" class="metric-card__desc">{{ desc }}</div>
  </component>
</template>

<script>
export default {
  name: 'MetricCard',
  props: {
    label: {
      type: String,
      required: true
    },
    value: {
      type: [String, Number],
      default: 0
    },
    desc: {
      type: String,
      default: ''
    },
    growthText: {
      type: String,
      default: ''
    },
    growthUp: {
      type: Boolean,
      default: true
    },
    clickable: {
      type: Boolean,
      default: false
    },
    to: {
      type: [String, Object],
      default: ''
    },
    tone: {
      type: String,
      default: 'normal'
    }
  },
  computed: {
    growthIcon() {
      return this.growthUp ? 'el-icon-top' : 'el-icon-bottom'
    },
    componentType() {
      if (this.to) {
        return 'router-link'
      }
      return this.clickable ? 'button' : 'article'
    },
    isInteractive() {
      return this.clickable || Boolean(this.to)
    },
    toneClass() {
      return this.tone === 'risk' ? 'metric-card--risk' : ''
    }
  },
  methods: {
    handleClick() {
      if (this.clickable) {
        this.$emit('click')
      }
    }
  }
}
</script>

<style scoped>
.metric-card {
  min-height: 96px;
  min-width: 0;
  padding: 14px 16px;
  background: #fff;
  border: 0;
  display: grid;
  align-content: start;
  gap: 4px;
  width: 100%;
  color: inherit;
  text-align: left;
  text-decoration: none;
}

.metric-card--clickable {
  cursor: pointer;
}

.metric-card--clickable:hover {
  background: #F3FAF7;
}

.metric-card--clickable:focus-visible {
  outline-offset: -3px;
}

.metric-card__label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  color: var(--color-text-regular);
  font-size: 13px;
  line-height: 20px;
}

.metric-card__label i {
  color: var(--color-text-secondary);
  font-size: 12px;
}

.metric-card__value {
  min-width: 0;
  padding: 4px 0;
  color: var(--color-text-primary);
  font-size: 26px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  line-height: 1.2;
  overflow-wrap: anywhere;
}

.metric-card__growth {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-variant-numeric: tabular-nums;
  color: var(--color-primary-hover);
  font-size: 12px;
}

.metric-card__growth.is-down {
  color: #a32d2d;
}

.metric-card--risk .metric-card__growth.is-up {
  color: #a32d2d;
}

.metric-card--risk .metric-card__growth.is-down {
  color: #0f6e56;
}

.metric-card__desc {
  margin-top: 4px;
  color: var(--color-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}
</style>
