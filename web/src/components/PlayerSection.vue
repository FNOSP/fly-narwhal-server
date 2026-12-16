<script setup>
import { useI18n } from '../composables/useI18n'
import clip from '../assets/video/8k-60fps-demo.mp4'
import poster from '../assets/video/8k-60fps-demo-poster.webp'
import { useDemoVideo } from '../composables/useDemoVideo'

const { t } = useI18n()
const { reel, onPlay, onPause } = useDemoVideo()
</script>
<template>
    <section id="player" class="projector" v-reveal>
        <div class="intro">
            <small>04　/　{{ t.player.eyebrow }}</small>
            <h2>
                {{ t.player.titleLine1 }}
                <br />
                {{ t.player.titleLine2 }}
            </h2>
            <p>{{ t.player.lede }}</p>
        </div>
        <video
            :src="clip"
            :poster="poster"
            ref="reel"
            preload="none"
            muted
            loop
            playsinline
            controls
            @play="onPlay"
            @pause="onPause"
            :aria-label="t.player.videoAria"
        />
        <div class="specs">
            <b>{{ t.player.tag }}</b>
            <b v-for="chip in t.player.chips" :key="chip">{{ chip }}</b>
        </div>
        <p class="fine">{{ t.player.note }}</p>
        <div class="compare">
            <article v-for="(g, i) in t.player.compare" :key="i">
                <small>{{ i ? '2.0' : '1.x' }}</small>
                <h3>{{ g.title }}</h3>
                <p>{{ g.desc }}</p>
            </article>
        </div>
    </section>
</template>
