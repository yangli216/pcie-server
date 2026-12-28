<template>
  <div class="segmented">
    <button
      v-for="option in options"
      :key="option.value"
      type="button"
      :class="{ active: value === option.value }"
      :aria-pressed="value === option.value ? 'true' : 'false'"
      :disabled="disabled"
      @click="$emit('input', option.value)"
    >
      {{ option.label }}
    </button>
  </div>
</template>

<script>
export default {
  name: 'SegmentedSwitch',
  props: {
    disabled: Boolean,
    value: {
      type: [String, Number, Boolean],
      default: ''
    },
    options: {
      type: Array,
      required: true
    }
  }
}
</script>
