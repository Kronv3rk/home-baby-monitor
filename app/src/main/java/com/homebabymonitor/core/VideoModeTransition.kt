package com.homebabymonitor.core

/** Commits a mode only when the corresponding video resources are ready or released. */
internal class VideoModeTransition(initialAudioOnly: Boolean) {
    @Volatile var audioOnly = initialAudioOnly
        private set

    fun change(targetAudioOnly: Boolean, detach: () -> Boolean, release: () -> Unit,
               open: () -> Boolean, attach: () -> Boolean): Boolean {
        if (targetAudioOnly == audioOnly) return true
        if (targetAudioOnly) {
            if (!detach()) return false
            release()
        } else {
            var attached = false
            try {
                attached = open() && attach()
                if (!attached) return false
            } finally {
                if (!attached) release()
            }
        }
        audioOnly = targetAudioOnly
        return true
    }
}
