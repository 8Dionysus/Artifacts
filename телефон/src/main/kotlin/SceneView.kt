package work.maister.artifacts

import android.content.Context
import android.opengl.GLES30.*
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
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
        private var textures=IntArray(0)
        private val uniforms=mutableMapOf<String,Int>()
        private fun uniform(name:String)=uniforms.getValue(name)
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
                layout(location=2) in vec2 texCoord;
                layout(location=3) in vec4 color;
                uniform mat4 mvp; uniform mat4 model;
                out vec3 n;out vec2 uv;out vec4 c;out vec3 pos;
                void main(){n=mat3(model)*normal;uv=texCoord;c=color;pos=(model*vec4(p,1.0)).xyz;gl_Position=mvp*vec4(p,1.0);}
            """.trimIndent())
            val fs=shader(GL_FRAGMENT_SHADER,"""#version 300 es
                precision highp float;
                uniform vec4 base;uniform sampler2D tex;uniform bool hasTexture;
                uniform vec3 emissive;uniform float metallic;uniform float roughness;
                uniform int alphaMode;uniform float cutoff;uniform float cameraDistance;
                in vec3 n;in vec2 uv;in vec4 c;in vec3 pos;out vec4 pixel;
                vec3 linearize(vec3 x){return mix(x/12.92,pow((x+.055)/1.055,vec3(2.4)),step(vec3(.04045),x));}
                vec3 srgb(vec3 x){x=max(x,vec3(0.));return mix(x*12.92,1.055*pow(x,vec3(1./2.4))-.055,step(vec3(.0031308),x));}
                void main(){
                    vec4 t=hasTexture?texture(tex,uv):vec4(1.);t.rgb=linearize(t.rgb);
                    vec4 b=base*c*t;
                    if(alphaMode==1&&b.a<cutoff)discard;
                    vec3 normal=length(n)>1e-8?normalize(n):vec3(0.,0.,1.);
                    if(!gl_FrontFacing)normal=-normal;
                    vec3 l=normalize(vec3(.4,.8,1.));vec3 v=normalize(vec3(0.,0.,cameraDistance)-pos);
                    vec3 h=normalize(l+v);
                    float ndl=max(dot(normal,l),0.);
                    float spec=pow(max(dot(normal,h),0.),mix(96.,4.,roughness))*ndl;
                    vec3 diffuse=b.rgb*(.23+.70*ndl)*(1.-.45*metallic);
                    vec3 highlight=mix(vec3(.04),b.rgb,metallic)*spec*(1.-.6*roughness);
                    pixel=vec4(clamp(srgb(diffuse+highlight+emissive),0.,1.),alphaMode==2?b.a:1.);
                }
            """.trimIndent())
            program=glCreateProgram();glAttachShader(program,vs);glAttachShader(program,fs);glLinkProgram(program);glDeleteShader(vs);glDeleteShader(fs)
            val linked=IntArray(1);glGetProgramiv(program,GL_LINK_STATUS,linked,0);check(linked[0]!=0){glGetProgramInfoLog(program)}
            uniforms.clear()
            for(name in listOf("mvp","model","base","tex","hasTexture","emissive","metallic","roughness","alphaMode","cutoff","cameraDistance"))
                uniforms[name]=glGetUniformLocation(program,name)
            textures=IntArray(mesh.textures.size);if(textures.isNotEmpty()){
                glGenTextures(textures.size,textures,0)
                glPixelStorei(GL_UNPACK_ALIGNMENT,1)
                for((i,t) in mesh.textures.withIndex()){
                    glBindTexture(GL_TEXTURE_2D,textures[i])
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,t.mag)
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,t.min)
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,t.wrapS)
                    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,t.wrapT)
                    GLUtils.texImage2D(GL_TEXTURE_2D,0,t.bitmap,0)
                    if(t.min in 9984..9987)glGenerateMipmap(GL_TEXTURE_2D)
                }
            }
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
            glUniformMatrix4fv(uniform("mvp"),1,false,mvp,0);glUniformMatrix4fv(uniform("model"),1,false,model,0)
            glUniform1f(uniform("cameraDistance"),distance);glUniform1i(uniform("tex"),0)
            glBindBuffer(GL_ARRAY_BUFFER,vbo)
            for((i,size) in listOf(3,3,2,4).withIndex()){
                glEnableVertexAttribArray(i)
                glVertexAttribPointer(i,size,GL_FLOAT,false,Mesh.STRIDE*4,intArrayOf(0,12,24,32)[i])
            }
            fun draw(part:ModelPart){
                val mat=part.material
                if(mat.doubleSided)glDisable(GL_CULL_FACE) else glEnable(GL_CULL_FACE)
                glFrontFace(if(part.mirrored)GL_CW else GL_CCW)
                glUniform4fv(uniform("base"),1,mat.color,0)
                glUniform3fv(uniform("emissive"),1,mat.emissive,0)
                glUniform1f(uniform("metallic"),mat.metallic);glUniform1f(uniform("roughness"),mat.roughness)
                glUniform1i(uniform("alphaMode"),when(mat.alphaMode){"MASK"->1;"BLEND"->2;else->0})
                glUniform1f(uniform("cutoff"),mat.alphaCutoff)
                glActiveTexture(GL_TEXTURE0);glBindTexture(GL_TEXTURE_2D,mat.texture?.let{textures[it]}?:0)
                glUniform1i(uniform("hasTexture"),if(mat.texture!=null)1 else 0)
                glDrawArrays(GL_TRIANGLES,part.first,part.count)
            }
            glDisable(GL_BLEND);glDepthMask(true)
            mesh.parts.filter{it.material.alphaMode!="BLEND"}.forEach{draw(it)}
            val blend=mesh.parts.filter{it.material.alphaMode=="BLEND"}
            if(blend.isNotEmpty()){
                glEnable(GL_BLEND);glBlendFunc(GL_SRC_ALPHA,GL_ONE_MINUS_SRC_ALPHA);glDepthMask(false)
                blend.sortedBy{part->mv[2]*part.center[0]+mv[6]*part.center[1]+mv[10]*part.center[2]+mv[14]}.forEach{draw(it)}
                glDepthMask(true);glDisable(GL_BLEND)
            }
        }
    }
}
