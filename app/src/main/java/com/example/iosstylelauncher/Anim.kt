package com.example.iosstylelauncher

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce

// Animasi pegas (spring) pada skala view.
fun View.springScale(to: Float, stiffness: Float, damping: Float) {
    for (prop in arrayOf(DynamicAnimation.SCALE_X, DynamicAnimation.SCALE_Y)) {
        val a = SpringAnimation(this, prop, to)
        a.spring.setStiffness(stiffness)
        a.spring.setDampingRatio(damping)
        a.start()
    }
}

// Efek sentuh ala iOS: mengecil saat ditekan, memantul kembali saat dilepas.
@SuppressLint("ClickableViewAccessibility")
fun View.springPress() {
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                v.springScale(0.9f, SpringForce.STIFFNESS_HIGH, SpringForce.DAMPING_RATIO_NO_BOUNCY)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.springScale(1f, SpringForce.STIFFNESS_MEDIUM, SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY)
        }
        false
    }
}
