package work.maister.artifacts

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class SceneView(ctx:Context, mesh:Mesh): GLSurfaceView(ctx) {
    private val scene=Scene(mesh)
    private var lastX=0f;private var lastY=0f
    private val detector=ScaleGestureDetector(ctx,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(d:ScaleGestureDetector):Boolean {
            zoomBy(d.scaleFactor);return true
        }
    })
    init {
        setEGLContextClientVersion(3);setRenderer(scene);renderMode=RENDERMODE_WHEN_DIRTY
        contentDescription="Интерактивная 3D модель"
    }
    fun zoomBy(factor:Float) { queueEvent { scene.distance=(scene.distance/factor).coerceIn(1.4f,12f) };requestRender() }
    override fun onTouchEvent(e:MotionEvent):Boolean {
        detector.onTouchEvent(e)
        when(e.actionMasked) {
            MotionEvent.ACTION_DOWN,MotionEvent.ACTION_POINTER_UP -> {lastX=e.x;lastY=e.y}
            MotionEvent.ACTION_MOVE -> {
                if(!detector.isInProgress && e.pointerCount==1) {
                    val dx=e.x-lastX;val dy=e.y-lastY
                    queueEvent { scene.yaw=(scene.yaw+dx*.35f)%360;scene.pitch=(scene.pitch+dy*.35f).coerceIn(-85f,85f) };requestRender()
                }
                lastX=e.x;lastY=e.y
            }
        }
        return true
    }
    private class Scene(private val mesh:Mesh):Renderer {
        var distance=4.0f;var yaw=25f;var pitch=18f
        private var program=0;private var vbo=0;private var ratio=1f
        private val proj=FloatArray(16);private val model=FloatArray(16);private val view=FloatArray(16);private val mv=FloatArray(16);private val mvp=FloatArray(16)
        private fun shader(type:Int,src:String):Int {
            val s=glCreateShader(type);glShaderSource(s,src);glCompileShader(s);val ok=IntArray(1);glGetShaderiv(s,GL_COMPILE_STATUS,ok,0)
            check(ok[0]!=0){glGetShaderInfoLog(s)};return s
        }
        override fun onSurfaceCreated(unused:GL10?,config:EGLConfig?) {
            glClearColor(.055f,.06f,.09f,1f);glEnable(GL_DEPTH_TEST)
            val vs=shader(GL_VERTEX_SHADER,"""#version 300 es
                layout(location=0) in vec3 p;
                layout(location=1) in vec3 normal;
                layout(location=2) in vec3 color;
                uniform mat4 mvp; uniform mat4 model;
                out vec3 c;
                void main(){vec3 n=normalize(mat3(model)*normal);float l=.25+.75*abs(dot(n,normalize(vec3(.4,.8,1.0))));c=color*l;gl_Position=mvp*vec4(p,1.0);}
            """.trimIndent())
            val fs=shader(GL_FRAGMENT_SHADER,"""#version 300 es
                precision mediump float;
                in vec3 c;out vec4 pixel;void main(){pixel=vec4(c,1.0);}
            """.trimIndent())
            program=glCreateProgram();glAttachShader(program,vs);glAttachShader(program,fs);glLinkProgram(program);glDeleteShader(vs);glDeleteShader(fs)
            val ids=IntArray(1);glGenBuffers(1,ids,0);vbo=ids[0]
            val vertices=ByteBuffer.allocateDirect(mesh.vertexData.size*4).order(ByteOrder.nativeOrder()).asFloatBuffer();vertices.put(mesh.vertexData);vertices.position(0)
            glBindBuffer(GL_ARRAY_BUFFER,vbo);glBufferData(GL_ARRAY_BUFFER,mesh.vertexData.size*4,vertices,GL_STATIC_DRAW)
        }
        override fun onSurfaceChanged(unused:GL10?,w:Int,h:Int){ratio=w.toFloat()/h.coerceAtLeast(1);glViewport(0,0,w,h)}
        override fun onDrawFrame(unused:GL10?) {
            glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT);glUseProgram(program)
            val fov = Math.toDegrees(2*kotlin.math.atan(kotlin.math.tan(Math.toRadians(22.5))/ratio.coerceAtMost(1f))).toFloat().coerceAtMost(120f)
            Matrix.perspectiveM(proj,0,fov,ratio,.05f,30f);Matrix.setLookAtM(view,0,0f,0f,distance,0f,0f,0f,0f,1f,0f)
            Matrix.setIdentityM(model,0);Matrix.rotateM(model,0,pitch,1f,0f,0f);Matrix.rotateM(model,0,yaw,0f,1f,0f)
            Matrix.multiplyMM(mv,0,view,0,model,0);Matrix.multiplyMM(mvp,0,proj,0,mv,0)
            glUniformMatrix4fv(glGetUniformLocation(program,"mvp"),1,false,mvp,0);glUniformMatrix4fv(glGetUniformLocation(program,"model"),1,false,model,0)
            glBindBuffer(GL_ARRAY_BUFFER,vbo)
            for(i in 0..2){glEnableVertexAttribArray(i);glVertexAttribPointer(i,3,GL_FLOAT,false,36,i*12)}
            glDrawArrays(GL_TRIANGLES,0,mesh.triangles*3)
        }
    }
}
