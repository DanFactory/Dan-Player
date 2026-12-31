package org.videolan.television.ui.browser

import android.os.Bundle
import androidx.fragment.app.Fragment
import org.videolan.television.R
import org.videolan.vlc.gui.network.MRLPanelFragment
import org.videolan.television.ui.MainTvActivity
import org.videolan.resources.HEADER_STREAM

/** Dan (2026-12-30): "Fluxuri" pe Android TV - aceeasi pagina, cu fereastra transparenta (tema din manifest), peste Home / Plus */
class DanStreamsOverHomeActivity : TVActivity()

open class TVActivity : BaseTvActivity() {

    private lateinit var fragment: Fragment

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.tv_vertical_grid)
        // Dan (2026-12-21): "Adaugare fluxuri" = fundalul din Home (culoare + wallpaper); panoul ramane, fara fundalul lui plin
        if (intent.getLongExtra(MainTvActivity.BROWSER_TYPE, -1) == HEADER_STREAM) {
            if (org.videolan.vlc.util.DanScreenBehind.isOver(this)) {
                org.videolan.vlc.util.DanScreenBehind.prepare(this)
                org.videolan.vlc.util.DanScreenBehind.transparentWindow(this)
                // fundalul propriu al paginii (tv_bg, albastru-gri) - altfel acopera Home-ul din spate
                findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0).background = null
                org.videolan.vlc.util.DanScreenBehind.hideWhenDrawn(window.decorView)
            } else
                org.videolan.television.ui.danAttachHomeBackground(this, findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup)
            supportFragmentManager.registerFragmentLifecycleCallbacks(object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(fm: androidx.fragment.app.FragmentManager, f: Fragment, v: android.view.View, savedInstanceState: Bundle?) {
                    if (f is MRLPanelFragment) {
                        v.background = null
                        // Dan (2026-12-21): caseta de adresa cu linie si text negre (nu portocalii)
                        v.findViewById<com.google.android.material.textfield.TextInputLayout>(org.videolan.vlc.R.id.mrl_edit)?.let { t ->
                            // Dan (2026-12-30): pe Android TV caseta are aceeasi margine in dreapta ca in stanga (butonul de trimitere, ascuns, tinea loc)
                            if (org.videolan.tools.Settings.device.isTv) t.layoutParams = (t.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams).apply {
                                endToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
                                endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
                                marginEnd = marginStart
                            }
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
                            // Dan (2026-12-30): Android TV - randul casetei coborat cu jumatate din inaltimea lui (sub ceasul din Home)
                            if (bar != null && org.videolan.tools.Settings.device.isTv) {
                                bar.measure(android.view.View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels, android.view.View.MeasureSpec.EXACTLY),
                                        android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
                                bar.layoutParams = (bar.layoutParams as android.view.ViewGroup.MarginLayoutParams).apply { topMargin = bar.measuredHeight / 2 }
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

    // Dan (2026-12-29): PIP ascuns imediat ce ecranul e afisat (fereastra lui primeste focusul), nu inainte. Ecranul apare
    // fara efectul de aparitie (PlusMenuController): cu el PIP-ul se ascundea la ~0,45 s dupa ce incepea sa se vada.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) danHidePip()
    }

    // rezerva, daca focusul nu vine
    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        danHidePip()
    }

    override fun finish() {
        super.finish()
        if (org.videolan.vlc.util.DanScreenBehind.isOver(this)) {
            overridePendingTransition(0, 0)
            org.videolan.vlc.util.DanScreenBehind.show()
            // PIP revine odata cu cardurile (ca la "Adaugare server"), nu abia in onResume-ul din Home
            intent.removeExtra(EXTRA_HIDE_PIP)
            org.videolan.vlc.PlaybackService.instance?.setPopupHiddenForMenu(false)
        }
    }

    private fun danHidePip() {
        if (!isFinishing && intent.getBooleanExtra(EXTRA_HIDE_PIP, false)) {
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