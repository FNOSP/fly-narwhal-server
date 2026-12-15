<script setup>
import { useI18n } from '../composables/useI18n'
import PlaybackScene from './PlaybackScene.vue'
import image from '../assets/img/screenshot-trickplay.webp'

const { t } = useI18n()
</script>
<template>
    <PlaybackScene id="thumbnails" number="07" :content="t.thumbnails" :image="image" />
</template>
