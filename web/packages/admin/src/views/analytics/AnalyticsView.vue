<script setup lang="ts">
import { ref } from 'vue'
import AnalyticsAsk from './AnalyticsAsk.vue'
import AnalyticsDetails from './AnalyticsDetails.vue'
import type { AnalyticsDetailTarget } from './presentation'

const detailTarget = ref<AnalyticsDetailTarget | null>(null)
</script>

<template>
  <div class="analytics-view">
    <AnalyticsAsk @open-details="detailTarget = $event" />
    <AnalyticsDetails :target="detailTarget" @close="detailTarget = null" />
  </div>
</template>

<style scoped>
.analytics-view {
  container-type: inline-size;
  max-width: 1160px;
  margin-inline: auto;
}
</style>
