<template>
  <component
    :is="componentType"
    :to="to || null"
    :type="componentType === 'button' ? 'button' : null"
    :class="['metric-card', isInteractive ? 'metric-card--clickable' : '', toneClass]"
    @click="handleClick"
  >
    <div class="metric-card__label">
      <el-tooltip v-if="desc" :content="desc" placement="top" effect="light" :tabindex="isInteractive ? -1 : 0">
        <span
          class="metric-card__definition"
          :aria-label="label + '，' + desc"
        >{{ label }}</span>
      </el-tooltip>
      <template v-else>{{ label }}</template>
      <i v-if="to" class="el-icon-arrow-right" aria-hidden="true"></i>
    </div>
    <div class="metric-card__value">{{ displayValue }}</div>
    <div v-if="growthText" :class="['metric-card__growth', growthUp ? 'is-up' : 'is-down']">
      <i :class="growthIcon" aria-hidden="true"></i>
      <span>{{ growthText }}</span>
    </div>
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
    displayValue() {
      return Number.isSafeInteger(this.value) ? this.value.toLocaleString('zh-CN') : this.value
    },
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
  min-height: clamp(96px, 11vh, 120px);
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
  align-content: center;
  cursor: pointer;
}

.metric-card--clickable:hover,
.metric-card--clickable:focus-visible {
  background: var(--color-primary-soft);
}

.metric-card--clickable:is(:hover, :focus-visible) .metric-card__label {
  color: var(--color-primary-hover);
}

.metric-card--clickable:focus-visible {
  outline-offset: -3px;
}

.metric-card__label {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--color-text-regular);
  font-size: var(--font-size-data);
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
  font-size: clamp(26px, 1.6vw, 30px);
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

.metric-card__definition {
  text-decoration: underline dotted var(--border-color-hover);
  text-underline-offset: 4px;
  cursor: help;
}

.metric-card__definition:focus-visible {
  outline: 2px solid var(--color-primary);
  outline-offset: 3px;
}
</style>
