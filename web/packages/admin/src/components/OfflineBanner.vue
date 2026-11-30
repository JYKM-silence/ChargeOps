<script setup lang="ts">
/**
 * Mock 模式常驻提示条。
 *
 * ★★ 这个条**必须在**，而且必须显眼、不能自动消失 ★★
 *   开了 Mock 之后，界面上所有数字都是假的。如果没有任何标记，
 *   演示时很容易把假数据当成真的（尤其工作台的营收、订单列表）。
 *   一条会自动消失的 toast 解决不了这个问题 —— 它消失之后
 *   页面看起来就和真后端一模一样了。
 *
 * ★ 措辞刻意写「数据是本地模拟的」，而不是「Mock 模式已开启」——
 *   后者只有开发者看得懂，而演示的观众也需要知道。
 */
import { ref } from 'vue'

const expanded = ref(false)

/** 当前场景。由 `.env.mock` 注入，切换场景要重启（页面内有隐藏入口）。 */
const scenario = import.meta.env.VITE_MOCK_SCENARIO || 'default'
</script>

<template>
  <button class="banner" type="button" :aria-expanded="expanded" @click="expanded = !expanded">
    <span class="tag">演示模式</span>
    <span class="text">当前展示本地模拟数据</span>
    <span class="scenario" v-show="expanded">场景：{{ scenario }}</span>
  </button>
</template>

<style scoped>
.banner {
  position: sticky;
  top: 0;
  z-index: 2000;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  width: 100%;
  height: 34px;
  border: 0;
  border-bottom: 1px solid #d6e3f8;
  background: #eaf2ff;
  color: #355578;
  font-family: inherit;
  text-align: left;
  font-size: 12.5px;
  cursor: pointer;
  user-select: none;
}

.tag {
  padding: 1px 6px;
  border-radius: 3px;
  background: #d4e5ff;
  color: var(--co-primary-strong);
  font-size: 10.5px;
  font-weight: 700;
  letter-spacing: 0.8px;
}

.text {
  flex: 1;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.scenario {
  opacity: 0.85;
  font-variant-numeric: tabular-nums;
}
</style>
