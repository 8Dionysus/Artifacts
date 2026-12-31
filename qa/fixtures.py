"""Generate deterministic, original test assets; no external dependencies."""
import json, struct, pathlib, hashlib
root=pathlib.Path(__file__).resolve().parent/'fixtures'
root.mkdir(exist_ok=True)
html=root/'Interactive.html'
html.write_text("""<!doctype html><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><meta name="abyss:artifact_id" content="qa-html-001"><meta name="abyss:version" content="2"></head><body style="background:#14203b;color:white;font:24px sans-serif;display:grid;justify-items:center;gap:24px;padding:36px"><h1>Artifact QA</h1><button id=b style="font-size:24px;padding:18px">Tap to evolve</button><output id=o>Phase 0</output><canvas width=200 height=200 id=c></canvas><script>let n=0,ctx=c.getContext('2d');function paint(){ctx.fillStyle=n%2?'#f5be68':'#ab85f5';ctx.fillRect(0,0,200,200);ctx.fillStyle='#14203b';ctx.beginPath();ctx.arc(100,100,20+25*n,0,Math.PI*2);ctx.fill()}paint();b.onclick=()=>{o.textContent='Phase '+(++n);paint()};fetch('https://example.com').then(()=>o.textContent='UNEXPECTED NETWORK').catch(()=>{});</script>""",encoding='utf8')
# An asymmetric six-face wedge with a distinct top.
verts=[(-1,-.6,-.5),(1,-.6,-.5),(1,-.6,.5),(-1,-.6,.5),(-.5,.3,-.5),(.3,1.0,-.5),(.3,1.0,.5),(-.5,.3,.5)]
indices=[0,2,1,0,3,2,0,1,5,0,5,4,1,2,6,1,6,5,2,3,7,2,7,6,3,0,4,3,4,7,4,5,6,4,6,7]
blob=struct.pack('<24f',*(v for p in verts for v in p))+struct.pack('<36H',*indices)
j=dict(asset={"version":"2.0"},buffers=[{"byteLength":len(blob)}],bufferViews=[{"buffer":0,"byteOffset":0,"byteLength":96},{"buffer":0,"byteOffset":96,"byteLength":72}],accessors=[{"bufferView":0,"componentType":5126,"count":8,"type":"VEC3"},{"bufferView":1,"componentType":5123,"count":36,"type":"SCALAR"}],meshes=[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],nodes=[{"mesh":0}],scenes=[{"nodes":[0]}],scene=0)
def pad(raw, byte):
    return raw+byte*((-len(raw))%4)
js=pad(json.dumps(j,separators=(',',':')).encode(),b' ')
bn=pad(blob,b'\0')
(root/'Wedge.glb').write_bytes(struct.pack('<III',0x46546c67,2,12+8+len(js)+8+len(bn))+struct.pack('<II',len(js),0x4e4f534a)+js+struct.pack('<II',len(bn),0x004e4942)+bn)
pkg=root/'ScenePackage';pkg.mkdir(exist_ok=True)
j['buffers'][0]['uri']='mesh.bin'
(pkg/'mesh.bin').write_bytes(blob)
(pkg/'Wedge.gltf').write_text(json.dumps(j))
(pkg/'provenance.json').write_text(json.dumps({"schema":"abyss.provenance/1.0","creator":{"agent":"synthetic QA","model":"fixture"},"content_hash":"sha256:"+hashlib.sha256((pkg/'Wedge.gltf').read_bytes()).hexdigest()}))

from PIL import Image, ImageDraw
image=Image.new("RGB",(300,180),(23,60,72))
d=ImageDraw.Draw(image)
d.polygon([(150,15),(280,90),(150,165),(20,90)],fill=(235,180,60))
d.ellipse((113,53,187,127),fill=(23,60,72))
image.save(pkg/'preview.png')
(pkg/'Wedge.gltf.artifact.json').write_text(json.dumps({"artifact_id":"qa-gltf-001","version":"3.1","preview":"preview.png","icon":"preview.png"}))
