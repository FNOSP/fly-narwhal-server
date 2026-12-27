<script setup>
defineProps({ src: String, alt: { type: String, default: '' } })
</script>

<template>
    <div class="mac-frame">
        <img loading="lazy" :src="src" :alt="alt" />
        <!-- Flutter captures omit AppKit controls. Match the 1382 × 880 pt window. -->
        <svg viewBox="0 0 1382 880" aria-hidden="true" focusable="false">
            <g stroke="#321c0e" stroke-opacity=".16" stroke-width=".75">
                <circle cx="23" cy="26" r="6.8" fill="#ff5f57" />
                <circle cx="43" cy="26" r="6.8" fill="#febc2e" />
                <circle cx="63" cy="26" r="6.8" fill="#28c840" />
            </g>
        </svg>
    </div>
</template>

<style scoped>
.mac-frame {
    position: relative;
    aspect-ratio: 1840 / 1172;
    width: 100%;
}
.mac-frame img,
.mac-frame svg {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    border-radius: 0;
}
.mac-frame svg {
    pointer-events: none;
}
</style>
