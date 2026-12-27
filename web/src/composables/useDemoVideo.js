import { onBeforeUnmount, onMounted, ref } from 'vue'

// The hero and player share the demo asset, but only the visible one should decode it.
export function useDemoVideo() {
    const reel = ref(null)
    const paused = ref(true)
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)')
    let visible = false
    let requested = !reduced.matches
    let observer

    function sync() {
        const video = reel.value
        if (!video) return
        if (visible && requested && !document.hidden) {
            video.play().catch(() => {
                paused.value = video.paused
            })
        } else {
            video.pause()
        }
    }

    function onPlay() {
        paused.value = false
        requested = true
    }

    function onPause() {
        paused.value = true
        if (visible && !document.hidden) requested = false
    }

    function toggleReel() {
        requested = reel.value.paused
        sync()
    }

    function onMotionChange() {
        if (reduced.matches) {
            requested = false
            sync()
        }
    }

    onMounted(() => {
        observer = new IntersectionObserver(([entry]) => {
            visible = entry.isIntersecting
            sync()
        })
        observer.observe(reel.value)
        document.addEventListener('visibilitychange', sync)
        reduced.addEventListener('change', onMotionChange)
    })
    onBeforeUnmount(() => {
        observer.disconnect()
        document.removeEventListener('visibilitychange', sync)
        reduced.removeEventListener('change', onMotionChange)
    })
    return { reel, paused, toggleReel, onPlay, onPause }
}
