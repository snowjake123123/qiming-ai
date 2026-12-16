<template>
  <div class="cb">
    <template v-for="(block, index) in blocks" :key="index">
      <div v-if="block.type === 'cover'" class="cb-cover">
        <b>{{ block.title || '图文课' }}</b>
        <span v-if="block.subtitle">{{ block.subtitle }}</span>
      </div>

      <div v-else-if="block.type === 'heading'" class="cb-heading">{{ block.text }}</div>

      <p v-else-if="block.type === 'text'" class="cb-text">{{ block.text }}</p>

      <div v-else-if="block.type === 'word'" class="cb-word">
        <div class="row">
          <b class="cb-word-en">{{ block.word }}</b>
          <span class="spacer"></span>
          <span v-if="block.meaning" class="tag tag-amber">{{ block.meaning }}</span>
        </div>
        <div v-if="block.example" class="cb-word-example">{{ block.example }}</div>
      </div>

      <div v-else-if="block.type === 'sentence'" class="cb-sentence">
        <b>{{ block.sentence }}</b>
        <span v-if="block.translation">{{ block.translation }}</span>
      </div>

      <div v-else-if="block.type === 'image'" class="cb-image">
        <div class="cb-image-frame"><Icon name="image" :size="22" /><span>对照教材 / 范画观察</span></div>
        <div v-if="block.caption" class="cb-image-caption">{{ block.caption }}</div>
        <div v-if="block.tip" class="cb-image-tip">{{ block.tip }}</div>
      </div>

      <div v-else-if="block.type === 'steps'" class="cb-steps">
        <div class="cb-steps-label">分步练习</div>
        <ol>
          <li v-for="(step, i) in (block.items || [])" :key="i">{{ step }}</li>
        </ol>
      </div>

      <div v-else-if="block.type === 'commonMistake'" class="cb-mistake">
        <b>常见问题</b>
        <span>{{ block.text }}</span>
      </div>

      <div v-else-if="block.type === 'videoTip'" class="cb-tip">
        <Icon name="video" :size="14" />
        <span>{{ block.text }}</span>
      </div>

      <div v-else-if="block.type === 'note'" class="cb-sentence">
        <b>{{ block.word || block.text }}</b>
        <span v-if="block.meaning">{{ block.meaning }}</span>
      </div>

      <div v-else-if="block.type === 'practice'" class="cb-practice">
        <div class="cb-practice-label">一起练一练</div>
        <div class="cb-practice-q">{{ block.question }}</div>
        <div v-if="block.tip" class="cb-practice-tip">{{ block.tip }}</div>
      </div>

      <div v-else-if="block.type === 'parentTip'" class="cb-tip">
        <Icon name="spark" :size="14" />
        <span>{{ block.text }}</span>
      </div>
    </template>
  </div>
</template>

<script setup>
import Icon from './Icon.vue'

defineProps({
  blocks: { type: Array, default: () => [] }
})
</script>

<style scoped>
.cb { display: flex; flex-direction: column; gap: 10px; }
.cb-cover { background: linear-gradient(135deg, var(--pine), var(--jade)); color: var(--on-dark); border-radius: var(--r-lg); padding: 20px 16px; display: flex; flex-direction: column; gap: 6px; }
.cb-cover b { font-family: var(--kai); font-size: 19px; letter-spacing: .5px; }
.cb-cover span { font-size: 11.5px; opacity: .82; }
.cb-heading { font-family: var(--kai); font-size: 16px; color: var(--pine-deep); padding-top: 4px; border-left: 3px solid var(--cinnabar); padding-left: 9px; }
.cb-text { font-size: 13px; line-height: 1.85; color: var(--ink-2); margin: 0; white-space: pre-wrap; }
.cb-word { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.cb-word-en { font-family: var(--num); font-size: 16px; color: var(--pine-deep); }
.cb-word-example { font-size: 12px; color: var(--ink-3); margin-top: 4px; }
.cb-sentence { border-left: 3px solid var(--jade); background: var(--jade-soft); border-radius: var(--r-sm); padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; }
.cb-sentence b { font-size: 13.5px; color: var(--ink); line-height: 1.6; }
.cb-sentence span { font-size: 11.5px; color: var(--ink-3); }
.cb-practice { border: 1px dashed var(--cinnabar); background: #FFF8F5; border-radius: 12px; padding: 11px 12px; }
.cb-practice-label { font-size: 10.5px; color: var(--cinnabar); letter-spacing: 1px; }
.cb-practice-q { font-size: 13px; color: var(--ink); margin-top: 4px; line-height: 1.7; }
.cb-practice-tip { font-size: 11.5px; color: var(--ink-3); margin-top: 5px; }
.cb-tip { display: flex; gap: 7px; align-items: flex-start; font-size: 11.5px; color: var(--ink-3); background: var(--paper); border-radius: var(--r-sm); padding: 9px 11px; line-height: 1.7; }
.cb-image { border: 1px solid var(--line); border-radius: 12px; padding: 10px 12px; background: var(--card); }
.cb-image-frame { border: 1px dashed var(--jade); border-radius: var(--r-sm); padding: 18px 10px; display: flex; flex-direction: column; align-items: center; gap: 6px; color: var(--pine-deep); background: var(--jade-soft); font-size: 11.5px; }
.cb-image-caption { font-size: 13px; color: var(--ink); margin-top: 7px; }
.cb-image-tip { font-size: 11.5px; color: var(--ink-3); margin-top: 3px; line-height: 1.7; }
.cb-steps { border-left: 3px solid var(--jade); background: var(--paper); border-radius: var(--r-sm); padding: 10px 14px 10px 12px; }
.cb-steps-label { font-size: 10.5px; color: var(--pine-deep); letter-spacing: 1px; }
.cb-steps ol { margin: 6px 0 0; padding-left: 18px; display: flex; flex-direction: column; gap: 5px; }
.cb-steps li { font-size: 12.5px; line-height: 1.7; color: var(--ink-2); }
.cb-mistake { border: 1px solid var(--cinnabar); border-radius: 12px; padding: 10px 12px; display: flex; flex-direction: column; gap: 3px; background: #FFF8F5; }
.cb-mistake b { font-size: 11px; color: var(--cinnabar); letter-spacing: 1px; }
.cb-mistake span { font-size: 12.5px; color: var(--ink-2); line-height: 1.7; }
</style>
