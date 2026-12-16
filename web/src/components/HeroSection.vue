<script setup>
import { useI18n } from '../composables/useI18n'
import clip from '../assets/video/8k-60fps-demo.mp4'
import poster from '../assets/video/8k-60fps-demo-poster.webp'
import { useDemoVideo } from '../composables/useDemoVideo'

const { t } = useI18n()
defineProps({ versionLabel: String })
defineEmits(['download', 'auth'])
const { reel, paused, toggleReel, onPlay, onPause } = useDemoVideo()
</script>
<template>
    <section id="top" class="cover">
        <video
            class="backfilm"
            :src="clip"
            muted
            loop
            playsinline
            :poster="poster"
            ref="reel"
            aria-hidden="true"
            @play="onPlay"
            @pause="onPause"
        />
        <div class="credits">
            <small>FLY NARWHAL　/　DESKTOP　2.0</small>
            <h1>{{ t.hero.headline }}</h1>
            <p>{{ t.hero.lede }}</p>
            <div class="actions">
                <button @click="$emit('download')">↓　{{ t.hero.download }}</button>
                <a href="#player">▷　{{ t.hero.preview }}</a>
            </div>
            <div class="links">
                <a href="#changelog">{{ versionLabel }}</a>
                <a href="#/guide">{{ t.hero.guide }}</a>
                <button @click="$emit('auth')">{{ t.hero.getAuthCode }}</button>
            </div>
        </div>
        <button class="reelbutton" @click="toggleReel" :aria-label="paused ? t.hero.playReel : t.hero.pauseReel">
            {{ paused ? '▷' : 'Ⅱ' }}
        </button>
    </section>
</template>
