package com.libremobileos.freeform.server.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import java.util.concurrent.atomic.AtomicBoolean
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator

object FreeformAnimation {
    private val moveInterpolator = DecelerateInterpolator(1.5f)
    private val transitionInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    fun moveInScreenAnimator(start: Int, end: Int, dur: Long, moveX: Boolean, window: FreeformWindow) {
        AnimatorSet().apply {
            play(
                ValueAnimator.ofInt(start, end).apply {
                    interpolator = moveInterpolator
                    addUpdateListener {
                        window.windowParams.apply {
                            if (moveX) x = it.animatedValue as Int
                            else y = it.animatedValue as Int
                        }
                        window.updateWindowLayout()
                    }
                }
            )
            duration = dur
            start()
        }
    }

    /**
     * Continuous transform toward [targetScale]/translation (about the view center),
     * like a SurfaceControl leash animation: one smooth flight, no intermediate swap pop.
     */
    fun flyTo(
        view: View,
        targetScaleX: Float,
        targetScaleY: Float,
        deltaX: Float,
        deltaY: Float,
        duration: Long,
        onEnd: () -> Unit,
    ) {
        view.animate().cancel()
        // ViewPropertyAnimator.cancel() never runs end actions: complete exactly once
        // on either end or cancel so callers are never stranded mid-flight.
        val completed = AtomicBoolean(false)
        fun completeOnce() {
            if (completed.compareAndSet(false, true)) onEnd()
        }
        view.animate()
            .scaleX(targetScaleX)
            .scaleY(targetScaleY)
            .translationX(deltaX)
            .translationY(deltaY)
            .setDuration(duration)
            .setInterpolator(transitionInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = completeOnce()
                override fun onAnimationCancel(animation: Animator) = completeOnce()
            })
            .start()
    }

    /** Animates from a pre-set transform back to identity (restore flights). */
    fun flyFrom(view: View, duration: Long, onEnd: () -> Unit) {
        view.animate().cancel()
        val completed = AtomicBoolean(false)
        fun completeOnce() {
            if (completed.compareAndSet(false, true)) onEnd()
        }
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .translationY(0f)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(transitionInterpolator)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = completeOnce()
                override fun onAnimationCancel(animation: Animator) = completeOnce()
            })
            .start()
    }

    /** Gentle entrance: slight shrink + fade resolving to identity. */
    fun enter(view: View, fromScale: Float = 0.92f, duration: Long = 220) {
        view.animate().cancel()
        if (view.width > 0) view.pivotX = view.width / 2f
        if (view.height > 0) view.pivotY = view.height / 2f
        view.scaleX = fromScale
        view.scaleY = fromScale
        view.alpha = 0f
        view.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(transitionInterpolator)
            .start()
    }
}
