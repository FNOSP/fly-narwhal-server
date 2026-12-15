<script setup>
import { useI18n } from '../composables/useI18n'
import PlaybackScene from './PlaybackScene.vue'
import image from '../assets/img/screenshot-intro-skip.jpg'

const { t } = useI18n()
</script>
<template>
    <PlaybackScene id="skip" number="06" :content="t.skip" :image="image" />
</template>
