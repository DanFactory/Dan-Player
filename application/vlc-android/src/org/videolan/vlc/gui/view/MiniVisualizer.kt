package org.videolan.vlc.gui.view

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import org.videolan.vlc.R

class MiniVisualizer : LinearLayout {
    private lateinit var stopSet: AnimatorSet
    private lateinit var animator: AnimatorSet
    private lateinit var visualizers: Array<View>
    private lateinit var visualizer1: View
    private lateinit var visualizer2: View
    private lateinit var visualizer3: View
    private var mainColor: Int = Color.BLACK

    constructor(context: Context) : super(context) {
        initViews()
    }

    constructor(context: Context, attrs: AttributeSet) : super(context, attrs) {
        initAttributes(attrs, 0)
        initViews()
    }

    constructor(context: Context, attrs: AttributeSet, defStyle: Int) : super(context, attrs, defStyle) {
        initAttributes(attrs, defStyle)
        initViews()
    }

    private fun initAttributes(attrs: AttributeSet, defStyle: Int) {
        attrs.let {
            val a = context.theme.obtainStyledAttributes(attrs, R.styleable.MiniVisualizer, 0, defStyle)
            try {
                mainColor = a.getInt(R.styleable.MiniVisualizer_bar_color, R.color.black)
            } catch (e: Exception) {
                Log.w("", e.message, e)
            } finally {
                a.recycle()
            }
        }
    }

    private fun initViews() {

        LayoutInflater.from(context).inflate(R.layout.view_mini_visualizer, this, true)
        visualizer1 = findViewById(R.id.visualizer1)
        visualizer2 = findViewById(R.id.visualizer2)
        visualizer3 = findViewById(R.id.visualizer3)
        visualizers = arrayOf(visualizer1, visualizer2, visualizer3)
        visualizers.forEach {
            it.setBackgroundColor(mainColor)
            it.scaleY = 0.1f
            it.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (it.height > 0) {
                        it.pivotY = it.height.toFloat()
                        it.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    }
                }
            })
        }
    }

    fun setBarColor(color: Int) {
        mainColor = color
        if (::visualizers.isInitialized) {
            visualizers.forEach { it.setBackgroundColor(mainColor) }
        }
    }

    /** Dan (2026-12-21): fiecare bara cu fundalul ei (ex. gradient / transparent dupa tema) */
    fun setBarBackgrounds(make: () -> android.graphics.drawable.Drawable) {
        if (::visualizers.isInitialized) visualizers.forEach { it.background = make() }
    }

    // Dan (2026-12-26): barele se misca DOAR cat se vad (ecranul lor in fata). Cu film in PIP in afara programului Android nu
    // opreste singur animatiile, iar barele trezeau playerul la fiecare cadru al ecranului, nevazute.
    private var wanted = false
    private var seen = true

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        seen = isVisible
        if (isVisible) { if (wanted) start() }
        else if (::animator.isInitialized && animator.isStarted) animator.pause()
    }

    fun start() {
        wanted = true
        if (!seen) return
        if (!::animator.isInitialized) {
            // Dan (2026-12-06): barele la ~30 de actualizari pe secunda (in loc de fiecare cadru, 60) - aceeasi miscare si
            // viteza, dar fereastra se redeseneaza de doua ori mai rar din cauza lor (mai putina incarcare a interfetei).
            val scaleVisu1 = danBar(visualizer1, 0.7f, 0.3f, 0.9f, 0.7f, 0.7f, 0.7f, 0.4f, 0.6f, 0.8f, 0.6f, 0.3f, 0.2f, 0.1f, 0.9f, 0.1f, 0.5f, 0.2f, 0.3f, 0.1f, 0.7f, 0.6f, 0.5f, 0.8f, 0.3f, 0.8f, 0.1f)
            scaleVisu1.repeatCount = ValueAnimator.INFINITE
            val scaleVisu2 = danBar(visualizer2, 0.2f, 0.8f, 0.7f, 0.8f, 0.8f, 0.3f, 0.5f, 0.4f, 0.8f, 0.3f, 0.7f, 0.9f, 0.5f, 0.8f, 0.1f, 0.3f, 0.2f, 0.5f, 0.2f, 0.7f, 0.3f, 0.4f, 0.1f, 0.5f, 0.7f, 0.2f)
            scaleVisu2.repeatCount = ValueAnimator.INFINITE
            val scaleVisu3 = danBar(visualizer3, 0.3f, 0.1f, 0.3f, 0.3f, 0.3f, 0.7f, 0.7f, 0.9f, 0.3f, 0.7f, 0.0f, 0.9f, 0.3f, 0.2f, 0.4f, 0.8f, 0.5f, 1.0f, 0.2f, 0.4f, 1.0f, 0.3f, 0.2f, 0.5f, 0.7f, 0.5f)
            scaleVisu3.repeatCount = ValueAnimator.INFINITE

            animator = AnimatorSet()
            animator.playTogether(scaleVisu1, scaleVisu2, scaleVisu3)
            animator.duration = 4286   // Dan (2026-12-21): cu 30% mai incet (era 3000 ms = viteza x0.7)
            animator.interpolator = LinearInterpolator()
            animator.start()
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            if (!animator.isStarted) {
                animator.start()
            }
        } else {
            if (animator.isPaused) {
                animator.resume()
            }
        }
    }

    /** Dan (2026-12-06): o bara - aceleasi valori ca inainte, dar inaltimea se pune doar daca au trecut >= 30 ms de la
     *  ultima punere (la 60 Hz = fiecare al doilea cadru, ~30 pe secunda). Cadrele sarite nu redeseneaza fereastra. */
    private fun danBar(bar: View, vararg values: Float): ValueAnimator {
        var last = 0L
        return ValueAnimator.ofFloat(*values).apply {
            addUpdateListener { a ->
                val now = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
                if (now - last >= 62L) {   // Dan (2026-12-24): TEST 15 pe secunda (la 60 Hz = fiecare al 4-lea cadru); era 43 ms (~20/s)
                    last = now
                    bar.scaleY = a.animatedValue as Float
                }
            }
        }
    }

    fun stop() {
        wanted = false
        if (::animator.isInitialized && animator.isRunning && animator.isStarted) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
                animator.end()
            } else {
                animator.pause()
            }
        }

        if (!::stopSet.isInitialized) {
            val scaleY1 = ObjectAnimator.ofFloat(visualizer1, "scaleY", 0.1f)
            val scaleY2 = ObjectAnimator.ofFloat(visualizer2, "scaleY", 0.1f)
            val scaleY3 = ObjectAnimator.ofFloat(visualizer3, "scaleY", 0.1f)
            stopSet = AnimatorSet()
            stopSet.playTogether(scaleY3, scaleY2, scaleY1)
            stopSet.duration = 400
            stopSet.start()
        } else if (!stopSet.isStarted) {
            stopSet.start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

}