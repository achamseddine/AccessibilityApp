package org.signview.tv.avatar

import android.content.Context
import android.view.Choreographer
import android.view.TextureView
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndirectLight
import com.google.android.filament.LightManager
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Utils
import org.json.JSONObject
import org.signview.tv.core.SignClip
import org.signview.tv.core.SignSequencer
import java.nio.ByteBuffer

/**
 * Draws the 3D interpreter and plays sign clips from [sequencer], blending each
 * clip into the next. The character file (assets/models/interpreter.glb) can be
 * replaced by any character with the same clip names; see tools/.
 */
class AvatarRenderer(
    context: Context,
    textureView: TextureView,
    initialCharacter: String = DEFAULT_CHARACTER,
    private val onSign: (SignClip?) -> Unit,
    private val onError: (Throwable) -> Unit = {},
) : Choreographer.FrameCallback {

    companion object {
        init { Utils.init() }
        private const val IDLE = "IDLE"
        /** Character files in assets/models: <name>.glb with framing in <name>.json. */
        const val DEFAULT_CHARACTER = "interpreter"
        private const val CROSSFADE = 0.18f
        /** Letter guide: part of the body height shown around the hand. */
        private const val HAND_PART = 0.24f
        private const val CAMERA_DISTANCE = 4f
        private const val CENTER_Z = -4f
        /** Height of the framed part of the body, in scene units (view height is ~3.3 at 45°). */
        private const val FRAMED_HEIGHT = 3.0f
    }

    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK)

    // Fixed camera; the model is moved and scaled into its view (see frameModel).
    private val viewer = ModelViewer(
        textureView,
        Engine.create(),
        uiHelper,
        Manipulator.Builder()
            .targetPosition(0f, 0f, CENTER_Z)
            .orbitHomePosition(0f, 0f, CENTER_Z + CAMERA_DISTANCE)
            .upVector(0f, 1f, 0f)
            .viewport(1, 1)
            .build(Manipulator.Mode.ORBIT),
    )
    private val choreographer = Choreographer.getInstance()
    private val clips = HashMap<String, Int>()
    private val durations = HashMap<String, Float>()
    private var browL = 0
    private var browR = 0
    private var browBaseL: FloatArray? = null
    private var browBaseR: FloatArray? = null

    val sequencer = SignSequencer(hasClip = { it in clips })

    private var current: SignClip? = null
    private var currentIndex = -1
    private var currentTime = 0f
    private var previousIndex = -1
    private var previousTime = 0f
    private var fade = 1f
    private var lastFrame = 0L
    private var lastRender = 0L
    private var running = false
    private var ready = false
    private var framing = JSONObject()
    private val assets = context.assets
    private var character: String? = null

    init {
        load(initialCharacter)
        addLights()
        viewer.view.apply {
            // A plain, calm background like a human interpreter's.
            blendMode = com.google.android.filament.View.BlendMode.OPAQUE
            // Keep the GPU load low: the meeting app needs it too.
            setShadowingEnabled(false)
            antiAliasing = com.google.android.filament.View.AntiAliasing.FXAA
            multiSampleAntiAliasingOptions = multiSampleAntiAliasingOptions.apply { enabled = false }
            ambientOcclusionOptions = ambientOcclusionOptions.apply { enabled = false }
            bloomOptions = bloomOptions.apply { enabled = false }
            dynamicResolutionOptions = dynamicResolutionOptions.apply { enabled = true; minScale = 0.6f }
        }
        viewer.renderer.clearOptions = viewer.renderer.clearOptions.apply {
            clear = true
            // Dark slate (#2E3B4E; linear values): light hands stand out on it, as with a human interpreter.
            clearColor = floatArrayOf(0.027f, 0.044f, 0.076f, 1f)
        }
    }

    private fun addLights() {
        val engine = viewer.engine
        val sun = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .color(1f, 0.98f, 0.95f).intensity(45_000f)
            .direction(-0.3f, -0.5f, -1f).castShadows(false)
            .build(engine, sun)
        viewer.scene.addEntity(sun)
        viewer.scene.indirectLight = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(1f, 1f, 1f))
            .intensity(20_000f)
            .build(engine)
    }

    private var browRaise = 0.012f

    /** Letter guide: keep showing this clip's pose (e.g. "FS_A"); null goes back to signing. */
    @Volatile var heldClip: String? = null

    /** Letter guide: zoom in on the right hand, following it as it moves. */
    var focusHand = false
        set(v) { field = v; focusReady = false; if (!v) frameModel() }
    private var handEntity = 0
    private var knuckleEntity = 0
    private var focusReady = false
    private val focus = FloatArray(3)

    /** Switches to another character; the signs waiting in the queue carry on. */
    fun setCharacter(name: String) {
        if (name != character) load(name)
    }

    private fun load(name: String) {
        val file = if (runCatching { assets.open("models/$name.glb").close() }.isSuccess) name else DEFAULT_CHARACTER
        val glb = assets.open("models/$file.glb").use { it.readBytes() }
        framing = runCatching { JSONObject(assets.open("models/$file.json").use { String(it.readBytes()) }) }
            .getOrDefault(JSONObject())
        viewer.loadModelGlb(ByteBuffer.wrap(glb)) // frees the previous character first
        clips.clear()
        durations.clear()
        ready = false
        browL = 0; browR = 0; browBaseL = null; browBaseR = null
        current = null; currentIndex = -1; previousIndex = -1; fade = 1f
        frameModel()
        character = file
    }

    /** Called once the model's data is ready: index the clips and find the brows. */
    private fun prepare(): Boolean {
        val asset = viewer.asset ?: return false
        val animator = viewer.animator ?: return false
        for (i in 0 until animator.animationCount) {
            clips[animator.getAnimationName(i)] = i
            durations[animator.getAnimationName(i)] = animator.getAnimationDuration(i)
        }
        // The hands move far from where they are in the model's rest pose, so the
        // rest-pose bounds Filament uses for culling would hide them: draw everything.
        val rm = viewer.engine.renderableManager
        for (e in asset.renderableEntities) {
            if (rm.hasComponent(e)) rm.setCulling(rm.getInstance(e), false)
        }
        browL = asset.getFirstEntityByName("BrowL").takeIf { it != 0 } ?: asset.getFirstEntityByName("brow.L")
        browR = asset.getFirstEntityByName("BrowR").takeIf { it != 0 } ?: asset.getFirstEntityByName("brow.R")
        browRaise = framing.optDouble("browRaise", 0.012).toFloat()
        handEntity = listOf("hand.R", "mixamorig:RightHand", "Wrist_R").map { asset.getFirstEntityByName(it) }.firstOrNull { it != 0 } ?: 0
        knuckleEntity = listOf("middle.1.R", "mixamorig:RightHandMiddle1", "Middle1_R").map { asset.getFirstEntityByName(it) }.firstOrNull { it != 0 } ?: 0
        val tm = viewer.engine.transformManager
        if (browL != 0) browBaseL = FloatArray(16).also { tm.getTransform(tm.getInstance(browL), it) }
        if (browR != 0) browBaseR = FloatArray(16).also { tm.getTransform(tm.getInstance(browR), it) }
        return true
    }

    /**
     * Scales and moves the model so the part of the body named in interpreter.json
     * (fractions of the model height, from the top) fills the camera's view.
     */
    private fun frameModel() {
        val asset = viewer.asset ?: return
        val box = asset.boundingBox
        val c = box.center
        val he = box.halfExtent
        val height = 2f * he[1]
        val top = c[1] + he[1]
        val from = framing.optDouble("top", 0.0).toFloat()
        val part = framing.optDouble("height", 0.6).toFloat()
        val regionCenterY = top - height * (from + part / 2f)
        val s = FRAMED_HEIGHT / (height * part)
        val m = floatArrayOf(
            s, 0f, 0f, 0f,
            0f, s, 0f, 0f,
            0f, 0f, s, 0f,
            -c[0] * s, -regionCenterY * s, CENTER_Z - c[2] * s, 1f,
        )
        val tm = viewer.engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    fun start() {
        if (running) return
        running = true
        lastFrame = 0L
        choreographer.postFrameCallback(this)
    }

    fun stop() {
        running = false
        choreographer.removeFrameCallback(this)
    }

    private var destroyed = false

    /**
     * Frees the 3D engine. The view's surface must go first: the TextureView
     * releases its swap chain through the engine when it leaves the window, and
     * doing that after the engine is gone crashes the app.
     */
    fun destroy() {
        if (destroyed) return
        destroyed = true
        stop()
        runCatching { uiHelper.detach() } // destroys the swap chain while the engine is alive
        runCatching { viewer.destroyModel() }
        runCatching { viewer.engine.destroy() }
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        choreographer.postFrameCallback(this)
        val dt = if (lastFrame == 0L) 0f else ((frameTimeNanos - lastFrame) / 1e9f).coerceAtMost(0.1f)
        lastFrame = frameTimeNanos

        try {
            if (!ready) ready = prepare()
            val animator = viewer.animator
            if (ready && animator != null) {
                advance(dt * sequencer.speed())
                if (currentIndex >= 0) {
                    animator.applyAnimation(currentIndex, currentTime)
                    if (fade < 1f && previousIndex >= 0) animator.applyCrossFade(previousIndex, previousTime, fade)
                }
                applyBrows(current?.question == true) // before the skin update: brows may be joints
                animator.updateBoneMatrices()
                if (focusHand) followHand()
            }
            // 30 frames a second is enough for signing and halves the GPU work.
            if (frameTimeNanos - lastRender >= 30_000_000L) {
                lastRender = frameTimeNanos
                viewer.render(frameTimeNanos)
            }
        } catch (e: Exception) {
            // Keep the service (and captions) alive if the 3D part fails.
            stop()
            onError(e)
        }
    }

    private fun advance(dt: Float) {
        heldClip?.let { name ->
            if (fade < 1f) fade = (fade + dt / CROSSFADE).coerceAtMost(1f)
            if (current?.clip != name && name in clips) play(SignClip(name, name.removePrefix("FS_"), false))
            currentTime = (currentTime + dt).coerceAtMost((durations[name] ?: 0f) * 0.5f)
            return
        }
        currentTime += dt
        if (fade < 1f) fade = (fade + dt / CROSSFADE).coerceAtMost(1f)
        val name = current?.clip ?: IDLE
        val length = durations[name] ?: 0f
        val finished = currentIndex < 0 || (current != null && currentTime >= length)
        val idleAndWaiting = current == null && sequencer.size() > 0
        if (finished || idleAndWaiting) {
            val next = sequencer.next()
            play(next)
        } else if (current == null && currentTime >= length && length > 0f) {
            currentTime %= length // loop the idle clip
        }
    }

    private fun play(next: SignClip?) {
        val name = next?.clip ?: IDLE
        val index = clips[name] ?: clips[IDLE] ?: return
        previousIndex = currentIndex
        previousTime = currentTime
        currentIndex = index
        currentTime = 0f
        fade = if (previousIndex >= 0) 0f else 1f
        if (next != current) onSign(next)
        current = next
    }

    /** Moves and scales the model so the right hand fills the view (smoothly). */
    private fun followHand() {
        val asset = viewer.asset ?: return
        if (handEntity == 0) return
        val tm = viewer.engine.transformManager
        val rootM = FloatArray(16).also { tm.getTransform(tm.getInstance(asset.root), it) }
        val s = rootM[0].takeIf { it > 0f } ?: return
        val hand = FloatArray(16).also { tm.getWorldTransform(tm.getInstance(handEntity), it) }
        val knuckles = if (knuckleEntity != 0) FloatArray(16).also { tm.getWorldTransform(tm.getInstance(knuckleEntity), it) } else hand
        val ease = if (focusReady) 0.2f else 1f
        for (k in 0..2) {
            // Centre between the wrist and the finger tips, in model units.
            val world = hand[12 + k] + 1.1f * (knuckles[12 + k] - hand[12 + k])
            val model = (world - rootM[12 + k]) / s
            focus[k] += ease * (model - focus[k])
        }
        focusReady = true
        val height = 2f * asset.boundingBox.halfExtent[1]
        val z = FRAMED_HEIGHT / (height * HAND_PART)
        val m = floatArrayOf(
            z, 0f, 0f, 0f,
            0f, z, 0f, 0f,
            0f, 0f, z, 0f,
            -focus[0] * z, -focus[1] * z, CENTER_Z - focus[2] * z, 1f,
        )
        tm.setTransform(tm.getInstance(asset.root), m)
    }

    /** Raised eyebrows mark a question in sign languages (if the character has brow nodes). */
    private fun applyBrows(raised: Boolean) {
        val tm = viewer.engine.transformManager
        for ((entity, base) in listOf(browL to browBaseL, browR to browBaseR)) {
            if (entity == 0 || base == null) continue
            val m = base.copyOf()
            if (raised) m[13] += browRaise
            tm.setTransform(tm.getInstance(entity), m)
        }
    }
}
