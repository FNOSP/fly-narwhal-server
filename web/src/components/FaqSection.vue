<script setup>
import { useI18n } from '../composables/useI18n'

const { t, locale } = useI18n()
</script>
<template>
    <section id="faq" class="qa" v-reveal>
        <h2>
            {{ t.faq.eyebrow }}
            <span v-if="locale !== 'en'">Q&amp;A</span>
        </h2>
        <div>
            <details v-for="(f, i) in t.faq.items" :key="i" name="faq" :open="i === 0">
                <summary>{{ f.q }}</summary>
                <p>{{ f.a }}</p>
            </details>
        </div>
    </section>
</template>
