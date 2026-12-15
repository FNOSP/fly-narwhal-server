<script setup>
import { useI18n } from '../composables/useI18n'

const { t } = useI18n()
const groups = [
    [0, 1, 2, 4],
    [3, 5, 6, 7],
]
const icons = [
    'M2 19V5h7l3 3h10v11zM2 11h20',
    'M3 6h18v13H3zM8 3l4 3 4-3M10 10l5 2.5-5 2.5z',
    'M6 18a5 5 0 010-10 6.5 6.5 0 0112 2 4 4 0 010 8zM10 10l5 2.5-5 2.5z',
    'M3 4h18v16H3zM7 8h10M7 12h4M7 16h6',
    'M10 14l4-4M8 11l-3 3a4 4 0 005 6l4-4M16 13l3-3a4 4 0 00-5-6l-4 4',
    'M2 13h4l3-8 5 14 3-9 2 3h3',
    'M3 7h4m4 0h10M3 17h10m4 0h4M7 5h4v4H7zM13 15h4v4h-4z',
    'M3 9h4l5-4v14l-5-4H3zM16 9q3 3 0 6M19 6q6 6 0 12',
]
</script>
<template>
    <section id="more" v-reveal>
        <small>08　/　{{ t.more.eyebrow }}</small>
        <h2>{{ t.more.handbook }}</h2>
        <div class="chapters">
            <div v-for="(group, g) in groups" :key="g">
                <h3>{{ g ? t.more.output : t.more.sources }}</h3>
                <article v-for="i in group" :key="i">
                    <svg viewBox="0 0 24 24" aria-hidden="true"><path :d="icons[i]" /></svg>
                    <div>
                        <h4>{{ t.more.items[i].title }}</h4>
                        <p>{{ t.more.items[i].desc }}</p>
                    </div>
                </article>
            </div>
        </div>
    </section>
</template>
