<script setup>
import { useI18n } from '../composables/useI18n'

const { locale } = useI18n()
defineProps({ id: String, number: String, image: String, content: Object })
</script>
<template>
    <section :id="id" class="scene" v-reveal>
        <div class="sceneimg">
            <img loading="lazy" :src="image" :alt="content.alt || content.eyebrow" />
            <div v-if="content.platforms" class="track">
                <span v-for="p in content.platforms" :key="p">{{ p }}</span>
            </div>
        </div>
        <div>
            <small>{{ number }}　/　{{ content.eyebrow }}</small>
            <h2>{{ content.h2Line1 }}{{ locale === 'en' ? ' ' : '' }}{{ content.h2Line2 }}</h2>
            <p>{{ content.lede }}</p>
            <p v-if="content.caption" class="fine">{{ content.caption }}</p>
            <details v-for="(x, j) in content.items" :key="j" :open="j === 0" :name="id">
                <summary>{{ x.title }}</summary>
                <p>{{ x.desc }}</p>
            </details>
        </div>
    </section>
</template>
