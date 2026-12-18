package com.droidisland.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

data class IslandNotif(
    val key: String,
    val app: String,
    val title: String,
    val text: String,
    val icon: Drawable?,
    val onOpen: (() -> Unit)? = null
)

/** Draws the island as a system overlay. All methods are safe to call from the main thread. */
class IslandOverlay private constructor(private val ctx: Context) {

    companion object {
        const val PREFS = "island"
        const val KEY_OFFSET = "offset_dp"

        @Volatile
        private var instance: IslandOverlay? = null

        fun get(context: Context): IslandOverlay =
            instance ?: synchronized(this) {
                instance ?: IslandOverlay(context.applicationContext).also { instance = it }
            }
    }

    private enum class Mode { NONE, NOTIF, MEDIA }

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
    private val pending = ArrayDeque<IslandNotif>()

    private var root: FrameLayout? = null
    private var pill: FrameLayout? = null
    private lateinit var content: LinearLayout
    private lateinit var iconView: ImageView
    private lateinit var titleView: TextView
    private lateinit var bodyView: TextView
    private lateinit var quickBtn: ImageView
    private lateinit var extra: LinearLayout
    private lateinit var notifRow: LinearLayout
    private lateinit var mediaBox: LinearLayout
    private lateinit var progressFill: View
    private lateinit var playBtn: ImageView

    private var mode = Mode.NONE
    private var expanded = false
    private var hiding = false
    private var current: IslandNotif? = null
    private var sizeAnim: ValueAnimator? = null
    private var lastMediaSig = ""

    var mediaController: MediaController? = null

    private val hideRunnable = Runnable { hide() }
    private val ticker = object : Runnable {
        override fun run() {
            if (pill == null || mode != Mode.MEDIA) return
            updateProgress()
            main.postDelayed(this, 500)
        }
    }

    // ---------- Public API ----------

    fun showNotification(n: IslandNotif) {
        main.post {
            if (mode == Mode.NOTIF && expanded && !hiding) {
                if (pending.size < 5) pending.addLast(n)
            } else {
                showNow(Mode.NOTIF) { bindNotif(n) }
            }
        }
    }

    fun showMedia() {
        main.post {
            val c = mediaController ?: return@post
            if (mode == Mode.NOTIF && expanded && !hiding) return@post
            showNow(Mode.MEDIA) { bindMedia(c) }
        }
    }

    fun onMediaChanged(c: MediaController?, announce: Boolean) {
        main.post {
            mediaController = c
            if (c == null) {
                lastMediaSig = ""
                if (mode == Mode.MEDIA) hide()
                return@post
            }
            val title = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
            val sig = c.packageName + "|" + title + "|" + isPlaying(c)
            val changed = sig != lastMediaSig
            lastMediaSig = sig
            if (mode == Mode.MEDIA && !hiding) {
                bindMedia(c)
            } else if (changed && announce) {
                showMedia()
            }
        }
    }

    fun hide() {
        if (pill == null || hiding) return
        hiding = true
        main.removeCallbacks(hideRunnable)
        main.removeCallbacks(ticker)
        content.animate().alpha(0f).setStartDelay(0).setDuration(120).start()
        animatePill(dp(96), dp(28), 260, AccelerateInterpolator()) {
            removeWindow()
            mode = Mode.NONE
            expanded = false
            hiding = false
            current = null
            pending.removeFirstOrNull()?.let { showNotification(it) }
        }
    }

    // ---------- Show / window ----------

    private fun showNow(m: Mode, bind: () -> Unit) {
        if (!Settings.canDrawOverlays(ctx)) return
        main.removeCallbacks(hideRunnable)
        main.removeCallbacks(ticker)
        val fresh = root == null
        if (fresh && !createWindow()) return
        hiding = false
        mode = m
        expanded = false
        sizeAnim?.cancel()
        bind()
        quickBtn.visibility = if (m == Mode.MEDIA) View.VISIBLE else View.GONE
        extra.visibility = View.GONE
        bodyView.maxLines = 1
        val w = collapsedW()
        setContentWidth(w)
        val h = measureHeight(w)
        content.animate().cancel()
        if (fresh) {
            setPillSize(dp(96), dp(28))
            content.alpha = 0f
            animatePill(w, h, 460, OvershootInterpolator(1.1f))
            content.animate().alpha(1f).setStartDelay(140).setDuration(240).start()
        } else {
            content.alpha = 1f
            animatePill(w, h, 340, OvershootInterpolator(0.9f))
        }
        scheduleHide(4000)
        if (m == Mode.MEDIA) main.post(ticker)
    }

    private fun createWindow(): Boolean {
        buildViews()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = dp(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_OFFSET, 6))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return try {
            wm.addView(root, lp)
            true
        } catch (e: Exception) {
            root = null
            pill = null
            false
        }
    }

    private fun removeWindow() {
        try {
            root?.let { wm.removeView(it) }
        } catch (e: Exception) {
        }
        root = null
        pill = null
    }

    private fun scheduleHide(ms: Long) {
        main.removeCallbacks(hideRunnable)
        main.postDelayed(hideRunnable, ms)
    }

    // ---------- Views ----------

    private fun buildViews() {
        val r = FrameLayout(ctx)
        val p = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(30).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            clipToOutline = true
        }
        content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        iconView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(11).toFloat())
                }
            }
        }
        titleView = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        bodyView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#B8BCC2"))
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        quickBtn = iconBtn(R.drawable.ic_pause, 38) { togglePlay() }

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(bodyView)
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(iconView, LinearLayout.LayoutParams(dp(38), dp(38)))
            addView(col, LinearLayout.LayoutParams(0, wrap, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            })
            addView(quickBtn)
        }

        // Notification actions (shown when expanded)
        notifRow = LinearLayout(ctx).apply {
            gravity = Gravity.END
            addView(chip("Dismiss") { hide() })
            addView(chip("Open") { openCurrent() }, LinearLayout.LayoutParams(wrap, wrap).apply {
                marginStart = dp(8)
            })
        }

        // Music controls (shown when expanded)
        progressFill = View(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(2).toFloat()
            }
            pivotX = 0f
            scaleX = 0f
        }
        val track = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#33FFFFFF"))
                cornerRadius = dp(2).toFloat()
            }
            addView(progressFill, FrameLayout.LayoutParams(matchParent, matchParent))
        }
        playBtn = iconBtn(R.drawable.ic_pause, 54) { togglePlay() }
        val controls = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            addView(iconBtn(R.drawable.ic_prev, 54) { control { skipToPrevious() } })
            addView(playBtn)
            addView(iconBtn(R.drawable.ic_next, 54) { control { skipToNext() } })
        }
        mediaBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(track, LinearLayout.LayoutParams(matchParent, dp(4)).apply { topMargin = dp(12) })
            addView(controls)
        }

        extra = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(notifRow, LinearLayout.LayoutParams(matchParent, wrap).apply { topMargin = dp(12) })
            addView(mediaBox)
        }

        content.addView(header)
        content.addView(extra)
        p.addView(content, FrameLayout.LayoutParams(dp(300), wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        r.addView(p, FrameLayout.LayoutParams(dp(96), dp(28), Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                onPillTap()
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy < -500f) hide() else if (vy > 500f) expand() else return false
                return true
            }
        })
        p.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }

        root = r
        pill = p
    }

    private fun iconBtn(res: Int, sizeDp: Int, onClick: () -> Unit): ImageView =
        ImageView(ctx).apply {
            setImageResource(res)
            setColorFilter(Color.WHITE)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            setOnClickListener { onClick() }
        }

    private fun chip(label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2C2C2E"))
                cornerRadius = dp(18).toFloat()
            }
            setOnClickListener { onClick() }
        }

    // ---------- Binding ----------

    private fun styled(first: String, sub: String): CharSequence {
        val sb = SpannableStringBuilder(first)
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (sub.isNotEmpty()) {
            val s = sb.length
            sb.append("  ·  ").append(sub)
            sb.setSpan(
                ForegroundColorSpan(Color.parseColor("#8E9399")),
                s, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sb
    }

    private fun bindNotif(n: IslandNotif) {
        current = n
        iconView.setImageDrawable(n.icon)
        titleView.text = styled(n.title, if (n.app != n.title) n.app else "")
        bodyView.text = n.text.replace('\n', ' ')
        bodyView.visibility = if (n.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun bindMedia(c: MediaController) {
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: "Now playing"
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        val art: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val pm = ctx.packageManager
        val app = try {
            pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString()
        } catch (e: Exception) {
            c.packageName
        }
        val icon: Drawable? = if (art != null) BitmapDrawable(ctx.resources, art) else try {
            pm.getApplicationIcon(c.packageName)
        } catch (e: Exception) {
            null
        }
        iconView.setImageDrawable(icon)
        titleView.text = styled(title, "")
        bodyView.visibility = View.VISIBLE
        bodyView.text = if (artist.isNotEmpty()) "$artist  ·  $app" else app
        val res = if (isPlaying(c)) R.drawable.ic_pause else R.drawable.ic_play
        quickBtn.setImageResource(res)
        playBtn.setImageResource(res)
    }

    // ---------- Interaction ----------

    private fun onPillTap() {
        when (mode) {
            Mode.NOTIF -> when {
                expanded -> collapse()
                isTruncated() -> expand()
                else -> openCurrent()
            }
            Mode.MEDIA -> if (expanded) collapse() else expand()
            Mode.NONE -> {}
        }
    }

    private fun isTruncated(): Boolean {
        val l = bodyView.layout ?: return false
        return bodyView.visibility == View.VISIBLE && l.lineCount > 0 &&
            l.getEllipsisCount(l.lineCount - 1) > 0
    }

    private fun openCurrent() {
        current?.onOpen?.invoke()
        hide()
    }

    private fun expand() {
        if (expanded || hiding || pill == null) return
        expanded = true
        val w = expandedW()
        setContentWidth(w)
        if (mode == Mode.NOTIF) bodyView.text = current?.text ?: ""
        bodyView.maxLines = if (mode == Mode.NOTIF) 12 else 1
        notifRow.visibility = if (mode == Mode.NOTIF) View.VISIBLE else View.GONE
        mediaBox.visibility = if (mode == Mode.MEDIA) View.VISIBLE else View.GONE
        extra.visibility = View.VISIBLE
        quickBtn.visibility = View.GONE
        animatePill(w, measureHeight(w), 420, OvershootInterpolator(0.8f))
        scheduleHide(if (mode == Mode.NOTIF) 9000 else 6000)
    }

    private fun collapse() {
        if (!expanded || hiding || pill == null) return
        expanded = false
        val w = collapsedW()
        setContentWidth(w)
        if (mode == Mode.NOTIF) bodyView.text = (current?.text ?: "").replace('\n', ' ')
        bodyView.maxLines = 1
        extra.visibility = View.GONE
        quickBtn.visibility = if (mode == Mode.MEDIA) View.VISIBLE else View.GONE
        animatePill(w, measureHeight(w), 320, DecelerateInterpolator())
        scheduleHide(4000)
    }

    private fun isPlaying(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun togglePlay() {
        val c = mediaController ?: return
        if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
        scheduleHide(if (expanded) 6000 else 4000)
    }

    private fun control(block: MediaController.TransportControls.() -> Unit) {
        mediaController?.transportControls?.block()
        scheduleHide(6000)
    }

    private fun updateProgress() {
        val c = mediaController ?: return
        val st = c.playbackState ?: return
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (dur <= 0L) {
            progressFill.scaleX = 0f
            return
        }
        var pos = st.position
        if (st.state == PlaybackState.STATE_PLAYING) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        progressFill.scaleX = (pos.toFloat() / dur).coerceIn(0f, 1f)
    }

    // ---------- Sizing / animation ----------

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()
    private fun screenW(): Int = ctx.resources.displayMetrics.widthPixels
    private fun collapsedW(): Int = minOf(screenW() - dp(40), dp(340))
    private fun expandedW(): Int = minOf(screenW() - dp(20), dp(390))

    private fun measureHeight(w: Int): Int {
        val p = pill ?: return dp(56)
        p.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return p.measuredHeight
    }

    private fun setContentWidth(w: Int) {
        val lp = content.layoutParams
        lp.width = w
        content.layoutParams = lp
    }

    private fun setPillSize(w: Int, h: Int) {
        val p = pill ?: return
        val lp = p.layoutParams
        lp.width = w
        lp.height = h
        p.layoutParams = lp
    }

    private fun animatePill(
        toW: Int, toH: Int, ms: Long, interp: TimeInterpolator, after: (() -> Unit)? = null
    ) {
        val p = pill ?: return
        sizeAnim?.cancel()
        val fromW = p.layoutParams.width
        val fromH = p.layoutParams.height
        sizeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = interp
            addUpdateListener {
                val f = it.animatedValue as Float
                setPillSize((fromW + (toW - fromW) * f).toInt(), (fromH + (toH - fromH) * f).toInt())
            }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false
                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!canceled) after?.invoke()
                }
            })
            start()
        }
    }
}
