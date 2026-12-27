package org.videolan.television.ui.browser

import android.os.Bundle
import androidx.fragment.app.Fragment
import org.videolan.television.R
import org.videolan.vlc.gui.network.MRLPanelFragment
import org.videolan.television.ui.MainTvActivity
import org.videolan.resources.HEADER_STREAM

class TVActivity : BaseTvActivity() {

    private lateinit var fragment: Fragment

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tv_vertical_grid)
        // Dan (2026-12-21): "Adaugare fluxuri" = fundalul din Home (culoare + wallpaper); panoul ramane, fara fundalul lui plin
        if (intent.getLongExtra(MainTvActivity.BROWSER_TYPE, -1) == HEADER_STREAM) {
            org.videolan.television.ui.danAttachHomeBackground(this, findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup)
            supportFragmentManager.registerFragmentLifecycleCallbacks(object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(fm: androidx.fragment.app.FragmentManager, f: Fragment, v: android.view.View, savedInstanceState: Bundle?) {
                    if (f is MRLPanelFragment) {
                        v.background = null
                        // Dan (2026-12-21): caseta de adresa cu linie si text negre (nu portocalii)
                        v.findViewById<com.google.android.material.textfield.TextInputLayout>(org.videolan.vlc.R.id.mrl_edit)?.let { t ->
                            val black = android.content.res.ColorStateList.valueOf(android.graphics.Color.BLACK)
                            t.setBoxStrokeColorStateList(black)
                            t.defaultHintTextColor = black
                            t.hintTextColor = black
                            t.editText?.setTextColor(android.graphics.Color.BLACK)
                            // si liniuta de scriere (cursorul) neagra - Material 1.11 o recoloreaza singur la focus, deci prin el
                            t.cursorColor = black
                            // Dan (2026-12-21): in interiorul casetei alb-transparentul casetelor de text din Home (#80F5F5F5)
                            t.boxBackgroundColor = 0x80F5F5F5.toInt()
                            // Nota de sus: in locul notei Android (pe linie, taiata de fundalul casetei) - nota proprie, peste linie,
                            // cu o caseta subtire cu colturi rotunjite DOAR pe textul ei, in acelasi alb-transparent
                            val hintText = t.editText?.hint ?: t.hint
                            t.isHintEnabled = false
                            t.editText?.hint = null
                            val d = resources.displayMetrics.density
                            val bar = t.parent as? androidx.constraintlayout.widget.ConstraintLayout
                            if (bar != null && hintText != null) {
                                bar.clipChildren = false
                                (bar.parent as? android.view.ViewGroup)?.clipChildren = false
                                val label = android.widget.TextView(this@TVActivity).apply {
                                    text = hintText
                                    setTextColor(android.graphics.Color.BLACK)
                                    textSize = 12f
                                    // gri deschis al temei (dan_bg, fundalul Home), opac
                                    background = android.graphics.drawable.GradientDrawable().apply {
                                        setColor(androidx.core.content.ContextCompat.getColor(this@TVActivity, org.videolan.resources.R.color.dan_bg))
                                        cornerRadius = 6 * d
                                    }
                                    setPadding((4 * d).toInt(), (1 * d).toInt(), (4 * d).toInt(), (1 * d).toInt())
                                    isFocusable = false
                                }
                                bar.addView(label, androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(
                                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    startToStart = t.id; topToTop = t.id
                                    marginStart = (12 * d).toInt()
                                })
                                // jumatate deasupra liniei de sus, jumatate sub ea
                                label.addOnLayoutChangeListener { lv, _, top, _, bottom, _, _, _, _ -> lv.translationY = -(bottom - top) / 2f }
                            }
                        }
                    }
                }
            }, false)
        }
        if (savedInstanceState == null) {
            val type = intent.getLongExtra(MainTvActivity.BROWSER_TYPE, -1)
            if (type == HEADER_STREAM) {
                fragment = MRLPanelFragment()
            } else {
                finish()
                return
            }
            supportFragmentManager.beginTransaction()
                    .add(R.id.tv_fragment_placeholder, fragment)
                    .commit()
        }
    }

    // Dan (2026-12-21): PIP ascuns abia dupa ce ecranul a terminat de aparut (animatia de intrare gata) - primul cadru
    // desenat venea la INCEPUTUL animatiei, deci PIP-ul disparea inainte sa se vada ecranul
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        if (intent.getBooleanExtra(EXTRA_HIDE_PIP, false)) {
            intent.removeExtra(EXTRA_HIDE_PIP)
            org.videolan.vlc.PlaybackService.instance?.let { if (it.isPlayingPopup) it.setPopupHiddenForMenu(true) }
        }
    }

    // Dan (2026-12-21): pe "Adaugare fluxuri" PIP-ul NU se muta (ramane unde era, apoi se ascunde)
    override fun applyPopupAnchor() { }

    override fun refresh() { }

    companion object {
        const val EXTRA_HIDE_PIP = "dan_hide_pip_after_draw"
    }
}