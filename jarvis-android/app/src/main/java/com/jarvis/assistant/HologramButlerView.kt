package com.jarvis.assistant

import android.content.Context
import android.graphics.PixelFormat
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural real-time 3D holographic butler. All body parts are lit 3D meshes,
 * rendered with OpenGL ES 2.0; no 2D silhouette or external model download.
 */
class HologramButlerView(context: Context, private val report: (String) -> Unit) : GLSurfaceView(context) {
    @Volatile private var speaking = false
    private val butlerRenderer = ButlerRenderer({ speaking }) { message -> post { report(message) } }

    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        holder.setFormat(PixelFormat.OPAQUE)
        setPreserveEGLContextOnPause(true)
        setRenderer(butlerRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        setZOrderOnTop(false)
    }

    fun setSpeaking(value: Boolean) { speaking = value }
}

private class ButlerRenderer(private val isSpeaking: () -> Boolean, private val report: (String) -> Unit) : GLSurfaceView.Renderer {
    private var program = 0
    private var sphere: Mesh? = null
    private var cylinder: Mesh? = null
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val started = System.nanoTime()

    private var aPosition = 0
    private var aNormal = 0
    private var uMvp = 0
    private var uModel = 0
    private var uColor = 0
    private var uLight = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0.012f, 0.035f, 0.065f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        val vertex = """
            uniform mat4 uMvp;
            uniform mat4 uModel;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            varying vec3 vNormal;
            varying vec3 vPosition;
            void main() {
                vec4 world = uModel * vec4(aPosition, 1.0);
                vPosition = world.xyz;
                vNormal = normalize((uModel * vec4(aNormal, 0.0)).xyz);
                gl_Position = uMvp * vec4(aPosition, 1.0);
            }
        """.trimIndent()
        val fragment = """
            precision mediump float;
            uniform vec4 uColor;
            uniform vec3 uLight;
            varying vec3 vNormal;
            varying vec3 vPosition;
            void main() {
                vec3 n = normalize(vNormal);
                float diffuse = max(dot(n, normalize(uLight - vPosition)), 0.0);
                float rim = pow(1.0 - max(dot(n, vec3(0.0, 0.0, 1.0)), 0.0), 2.0);
                float light = 0.48 + diffuse * 0.68 + rim * 0.24;
                gl_FragColor = vec4(uColor.rgb * light, uColor.a);
            }
        """.trimIndent()
        program = linkProgram(vertex, fragment)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aNormal = GLES20.glGetAttribLocation(program, "aNormal")
        uMvp = GLES20.glGetUniformLocation(program, "uMvp")
        uModel = GLES20.glGetUniformLocation(program, "uModel")
        uColor = GLES20.glGetUniformLocation(program, "uColor")
        uLight = GLES20.glGetUniformLocation(program, "uLight")
        sphere = makeSphere(24, 32)
        cylinder = makeCylinder(32)
        Matrix.setLookAtM(view, 0, 0f, 0.05f, 7.8f, 0f, 0f, 0f, 0f, 1f, 0f)
        report("3D-голограмма: OpenGL запущен")
        } catch (e: Throwable) {
            report("Ошибка запуска 3D-сцены: ${e.javaClass.simpleName}: ${e.message ?: "без подробностей"}")
            GLES20.glClearColor(0.1f, 0.0f, 0.08f, 1f)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val ratio = width.toFloat() / height.coerceAtLeast(1)
        Matrix.perspectiveM(projection, 0, 34f, ratio, 1f, 20f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glUseProgram(program)
        if (program == 0 || sphere == null || cylinder == null) return
        GLES20.glUniform3f(uLight, -3.2f, 4.5f, 5.0f)
        val t = (System.nanoTime() - started) / 1_000_000_000.0
        val talking = isSpeaking()
        val breath = sin(t * 1.7).toFloat() * 0.018f
        val gesture = if (talking) sin(t * 3.3).toFloat() else 0f

        // Projector pedestal: layered metal, glass and luminous rings.
        drawCylinder(0f, -2.05f, 0f, 0.78f, 0.12f, 0.55f, floatArrayOf(0.025f, 0.13f, 0.20f, 1f))
        drawSphere(0f, -1.985f, 0f, 0.72f, 0.035f, 0.49f, floatArrayOf(0.10f, 0.72f, 0.94f, 0.9f))
        drawSphere(0f, -1.94f, 0f, 0.49f, 0.025f, 0.34f, floatArrayOf(0.18f, 0.83f, 1f, 0.8f))
        drawCylinder(0f, -1.84f, 0f, 0.18f, 0.13f, 0.18f, floatArrayOf(0.08f, 0.36f, 0.50f, 0.75f))

        // Lower body and polished shoes.
        drawLimb(-0.20f, -0.56f, 0f, -0.23f, -1.05f, 0f, 0.16f, floatArrayOf(0.035f, 0.12f, 0.20f, 0.96f))
        drawLimb(0.20f, -0.56f, 0f, 0.23f, -1.05f, 0f, 0.16f, floatArrayOf(0.035f, 0.12f, 0.20f, 0.96f))
        drawLimb(-0.23f, -1.02f, 0f, -0.25f, -1.68f, 0.015f, 0.115f, floatArrayOf(0.045f, 0.16f, 0.24f, 0.98f))
        drawLimb(0.23f, -1.02f, 0f, 0.25f, -1.68f, 0.015f, 0.115f, floatArrayOf(0.045f, 0.16f, 0.24f, 0.98f))
        drawSphere(-0.31f, -1.75f, 0.10f, 0.25f, 0.105f, 0.17f, floatArrayOf(0.012f, 0.045f, 0.075f, 1f))
        drawSphere(0.31f, -1.75f, 0.10f, 0.25f, 0.105f, 0.17f, floatArrayOf(0.012f, 0.045f, 0.075f, 1f))

        // Tailored jacket, waistcoat and shirt.
        drawSphere(0f, -0.08f + breath, 0f, 0.49f, 0.72f, 0.30f, floatArrayOf(0.025f, 0.105f, 0.17f, 0.98f))
        drawSphere(0f, 0.10f + breath, 0.245f, 0.205f, 0.57f, 0.085f, floatArrayOf(0.70f, 0.87f, 0.91f, 0.98f))
        drawLimb(-0.17f, 0.53f, 0.30f, -0.055f, -0.20f, 0.31f, 0.055f, floatArrayOf(0.12f, 0.52f, 0.69f, 1f))
        drawLimb(0.17f, 0.53f, 0.30f, 0.055f, -0.20f, 0.31f, 0.055f, floatArrayOf(0.12f, 0.52f, 0.69f, 1f))
        drawSphere(0f, -0.20f, 0.34f, 0.045f, 0.19f, 0.035f, floatArrayOf(0.10f, 0.72f, 0.95f, 1f))
        for (i in 0..2) drawSphere(0.0f, 0.10f - i * 0.17f, 0.315f, 0.025f, 0.025f, 0.025f, floatArrayOf(0.30f, 0.86f, 1f, 1f))

        // Neck, head, ears, hair and face.
        drawCylinder(0f, 0.69f, 0f, 0.13f, 0.24f, 0.13f, floatArrayOf(0.23f, 0.55f, 0.68f, 1f))
        drawSphere(0f, 1.12f, 0.015f, 0.335f, 0.43f, 0.30f, floatArrayOf(0.38f, 0.72f, 0.82f, 0.98f))
        drawSphere(-0.34f, 1.12f, 0.015f, 0.075f, 0.12f, 0.085f, floatArrayOf(0.22f, 0.57f, 0.70f, 1f))
        drawSphere(0.34f, 1.12f, 0.015f, 0.075f, 0.12f, 0.085f, floatArrayOf(0.22f, 0.57f, 0.70f, 1f))
        drawSphere(0f, 1.43f, -0.015f, 0.34f, 0.19f, 0.30f, floatArrayOf(0.012f, 0.045f, 0.075f, 1f))
        drawSphere(-0.22f, 1.35f, 0.08f, 0.16f, 0.10f, 0.20f, floatArrayOf(0.012f, 0.045f, 0.075f, 1f))
        drawSphere(0.20f, 1.36f, 0.08f, 0.15f, 0.09f, 0.20f, floatArrayOf(0.012f, 0.045f, 0.075f, 1f))
        drawSphere(-0.12f, 1.18f, 0.292f, 0.035f, 0.022f, 0.018f, floatArrayOf(0.015f, 0.07f, 0.10f, 1f))
        drawSphere(0.12f, 1.18f, 0.292f, 0.035f, 0.022f, 0.018f, floatArrayOf(0.015f, 0.07f, 0.10f, 1f))
        drawSphere(0f, 1.105f, 0.305f, 0.027f, 0.055f, 0.025f, floatArrayOf(0.28f, 0.61f, 0.72f, 1f))
        drawLimb(-0.10f, 0.99f, 0.29f, 0.10f, 0.99f, 0.29f, 0.018f, floatArrayOf(0.08f, 0.30f, 0.40f, 1f))

        // Arms animate from a composed resting pose into open explanatory gestures.
        val leftShoulderX = -0.43f
        val rightShoulderX = 0.43f
        val leftElbowX = if (talking) -0.72f + gesture * 0.06f else -0.36f
        val rightElbowX = if (talking) 0.72f - gesture * 0.06f else 0.36f
        val leftHandX = if (talking) -0.92f + gesture * 0.09f else -0.19f
        val rightHandX = if (talking) 0.92f - gesture * 0.09f else 0.19f
        val elbowY = if (talking) 0.18f + gesture * 0.08f else 0.08f
        val handY = if (talking) 0.37f + gesture * 0.11f else -0.28f
        val sleeve = floatArrayOf(0.035f, 0.13f, 0.20f, 1f)
        val skin = floatArrayOf(0.38f, 0.72f, 0.82f, 1f)
        drawLimb(leftShoulderX, 0.49f, 0f, leftElbowX, elbowY, 0.03f, 0.105f, sleeve)
        drawLimb(leftElbowX, elbowY, 0.03f, leftHandX, handY, 0.08f, 0.075f, skin)
        drawLimb(rightShoulderX, 0.49f, 0f, rightElbowX, elbowY, 0.03f, 0.105f, sleeve)
        drawLimb(rightElbowX, elbowY, 0.03f, rightHandX, handY, 0.08f, 0.075f, skin)
        drawSphere(leftHandX, handY, 0.08f, 0.095f, 0.09f, 0.09f, skin)
        drawSphere(rightHandX, handY, 0.08f, 0.095f, 0.09f, 0.09f, skin)

        // Subtle vertical hologram scan beams behind the figure.
        val scan = 0.5f + 0.5f * sin(t * 1.25).toFloat()
        for (i in 0..5) {
            val y = -1.55f + i * 0.54f
            drawSphere(0f, y, -0.48f, 0.58f, 0.008f + scan * 0.004f, 0.012f, floatArrayOf(0.12f, 0.60f, 0.82f, 0.16f))
        }
    }

    private fun drawSphere(x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, color: FloatArray) {
        drawMesh(sphere ?: return, x, y, z, sx, sy, sz, 0f, color)
    }

    private fun drawCylinder(x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, color: FloatArray) {
        drawMesh(cylinder ?: return, x, y, z, sx, sy, sz, 0f, color)
    }

    private fun drawLimb(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, radius: Float, color: FloatArray) {
        val dx = bx - ax
        val dy = by - ay
        val dz = bz - az
        val length = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.001f)
        val angle = -Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())).toFloat()
        drawMesh(sphere ?: return, (ax + bx) / 2f, (ay + by) / 2f, (az + bz) / 2f,
            radius, length / 2f + radius * 0.45f, radius, angle, color)
    }

    private fun drawMesh(mesh: Mesh, x: Float, y: Float, z: Float, sx: Float, sy: Float, sz: Float, angle: Float, color: FloatArray) {
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, x, y, z)
        if (angle != 0f) Matrix.rotateM(model, 0, angle, 0f, 0f, 1f)
        Matrix.scaleM(model, 0, sx, sy, sz)
        Matrix.multiplyMM(mvp, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, projection, 0, mvp, 0)
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniform4fv(uColor, 1, color, 0)
        mesh.positions.position(0)
        mesh.normals.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glEnableVertexAttribArray(aNormal)
        GLES20.glVertexAttribPointer(aPosition, 3, GLES20.GL_FLOAT, false, 0, mesh.positions)
        GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, mesh.normals)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, mesh.indexCount, GLES20.GL_UNSIGNED_SHORT, mesh.indices)
    }

    private fun linkProgram(vertexSource: String, fragmentSource: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) throw IllegalStateException(GLES20.glGetShaderInfoLog(shader))
            return shader
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) throw IllegalStateException(GLES20.glGetProgramInfoLog(p))
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return p
    }

    private fun makeSphere(stacks: Int, slices: Int): Mesh {
        val vertices = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val indices = ArrayList<Short>()
        for (i in 0..stacks) {
            val phi = Math.PI * i / stacks
            val y = cos(phi).toFloat()
            val ring = sin(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * Math.PI * j / slices
                val x = (ring * cos(theta)).toFloat()
                val z = (ring * sin(theta)).toFloat()
                vertices.add(x); vertices.add(y); vertices.add(z)
                normals.add(x); normals.add(y); normals.add(z)
            }
        }
        for (i in 0 until stacks) for (j in 0 until slices) {
            val a = (i * (slices + 1) + j).toShort()
            val b = (a.toInt() + slices + 1).toShort()
            indices.add(a); indices.add(b); indices.add((a.toInt() + 1).toShort())
            indices.add((a.toInt() + 1).toShort()); indices.add(b); indices.add((b.toInt() + 1).toShort())
        }
        return mesh(vertices, normals, indices)
    }

    private fun makeCylinder(slices: Int): Mesh {
        val vertices = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val indices = ArrayList<Short>()
        for (y in 0..1) for (i in 0..slices) {
            val a = 2.0 * Math.PI * i / slices
            val x = cos(a).toFloat()
            val z = sin(a).toFloat()
            vertices.add(x); vertices.add(if (y == 0) -0.5f else 0.5f); vertices.add(z)
            normals.add(x); normals.add(0f); normals.add(z)
        }
        for (i in 0 until slices) {
            val a = i.toShort()
            val b = (i + slices + 1).toShort()
            indices.add(a); indices.add(b); indices.add((i + 1).toShort())
            indices.add((i + 1).toShort()); indices.add(b); indices.add((i + slices + 2).toShort())
        }
        return mesh(vertices, normals, indices)
    }

    private fun mesh(v: List<Float>, n: List<Float>, ix: List<Short>): Mesh {
        fun floatBuffer(values: List<Float>): FloatBuffer {
            val buffer = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            values.forEach { buffer.put(it) }
            buffer.position(0)
            return buffer
        }
        val indexBuffer = ByteBuffer.allocateDirect(ix.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        ix.forEach { indexBuffer.put(it) }
        indexBuffer.position(0)
        return Mesh(floatBuffer(v), floatBuffer(n), indexBuffer, ix.size)
    }

    private data class Mesh(val positions: FloatBuffer, val normals: FloatBuffer, val indices: ShortBuffer, val indexCount: Int)
}
