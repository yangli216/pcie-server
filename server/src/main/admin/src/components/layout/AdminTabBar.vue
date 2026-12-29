<template>
  <nav class="admin-tabbar" aria-label="已打开页面">
    <div
      v-for="tag in visitedTags"
      :key="tag.path"
      class="admin-tabbar__item"
      :class="{ 'is-active': $route.path === tag.path }"
    >
      <router-link :to="tag.path" class="admin-tabbar__link">
        <span class="admin-tabbar__dot" aria-hidden="true"></span>
        <span class="admin-tabbar__title">{{ tag.title }}</span>
      </router-link>
      <button
        v-if="!tag.pinned"
        type="button"
        class="admin-tabbar__close"
        :aria-label="`关闭${tag.title}`"
        @click="closeTab(tag.path)"
      >
        <i class="el-icon-close" aria-hidden="true"></i>
      </button>
    </div>
  </nav>
</template>

<script>
export default {
  name: 'AdminTabBar',
  props: {
    visitedTags: {
      type: Array,
      default: () => []
    }
  },
  methods: {
    closeTab(path) {
      const index = this.visitedTags.findIndex(tag => tag.path === path)
      this.$emit('close-tag', path)
      this.$nextTick(() => {
        const links = this.$el.querySelectorAll('.admin-tabbar__link')
        const target = this.$el.querySelector('.is-active .admin-tabbar__link') || links[Math.max(0, index - 1)]
        if (target) target.focus()
      })
    }
  }
}
</script>
