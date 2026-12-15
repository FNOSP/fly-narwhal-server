<script setup>
import { useI18n } from '../composables/useI18n'
import PlaybackScene from './PlaybackScene.vue'
import image from '../assets/img/screenshot-player-8k.jpg'

const { t } = useI18n()
</script>
<template>
    <PlaybackScene id="danmu" number="05" :content="t.danmu" :image="image" />
</template>
