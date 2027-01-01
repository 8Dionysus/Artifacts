"""One real discovery/open/refresh flow, ONLY via the disposable runner."""
import pathlib, re, subprocess, sys, time, xml.etree.ElementTree as ET

adb, serial = sys.argv[1:]
def run(*a):
    return subprocess.check_output([adb,"-s",serial,*map(str,a)],text=True)
def tree():
    out=run("exec-out","uiautomator","dump","/dev/tty")
    return ET.fromstring(out[out.index("<?xml"):out.rindex("</hierarchy>")+12])
def find(r,label):
    return next((n for n in r.iter("node") if label.casefold() in
                 (n.get("text","").casefold(),n.get("content-desc","").casefold())),None)
def wait(label,attempts=15):
    for _ in range(attempts):
        r=tree()
        if find(r,label) is not None:return r
        time.sleep(.25)
    raise AssertionError(label+" absent: "+str([(n.get("text"),n.get("content-desc")) for n in r.iter("node") if n.get("text") or n.get("content-desc")]))
def tap(label):
    n=find(wait(label),label)
    a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds")));run("shell","input","tap",(a+c)//2,(b+d)//2);time.sleep(.45)
def shot(name):
    (ev/(name+".png")).write_bytes(subprocess.check_output([adb,"-s",serial,"exec-out","screencap","-p"]))
ev=pathlib.Path("qa/discovery/evidence");ev.mkdir(parents=True,exist_ok=True)
run("shell","mkdir","-p","/sdcard/Download")
html=ev/"AutoArtifact.html";html.write_text("<!doctype html><h1>Auto artifact v1</h1>")
run("push",html,"/sdcard/Download/AutoArtifact.html")
run("push","qa/fixtures/Textured.glb","/sdcard/Download/AutoModel.glb")
run("push",html,"/sdcard/Download/.HiddenArtifact.html")
run("shell","am","start","-W","-n","work.maister.artifacts/.MainActivity")
wait("Артефакты");r=wait("Для всех загрузок нужен доступ")
assert find(r,"AutoArtifact.html") is None and find(r,"AutoModel.glb") is None
assert "allow" not in run("shell","appops","get","work.maister.artifacts","MANAGE_EXTERNAL_STORAGE").lower()
shot("scoped")
tap("Настроить автопоиск");tap("Разрешить поиск общих папок")
# Real Android special access page, user-like toggle. No appops grant.
r=wait("Allow access to manage all files")
tap("Allow access to manage all files")
# Ensure switch actually enabled by the OS before returning to app.
assert "allow" in run("shell","appops","get","work.maister.artifacts","MANAGE_EXTERNAL_STORAGE").lower()
run("shell","input","keyevent","4");time.sleep(.5)
wait("AutoArtifact.html");r=wait("AutoModel.glb")
assert find(r,".HiddenArtifact.html") is None
shot("auto-catalog")
print("PASS: explicit OS access, both Download artifacts found automatically, hidden excluded",flush=True)
tap("AutoArtifact.html");wait("Auto artifact v1");shot("opened-html")
html.write_text("<!doctype html><h1>Auto artifact v2</h1>")
run("push",html,"/data/local/tmp/artifacts-discovery-qa.html")
run("shell","cat /data/local/tmp/artifacts-discovery-qa.html > /sdcard/Download/AutoArtifact.html")
run("shell","rm","/data/local/tmp/artifacts-discovery-qa.html")
tap("Проверить содержимое");wait("Доступна новая копия");wait("Auto artifact v1")
tap("Открыть");wait("Auto artifact v2");shot("refreshed-html")
run("shell","input","keyevent","4");wait("AutoModel.glb")
tap("AutoModel.glb");wait("2 △ · вращение пальцем");shot("opened-glb")
print("PASS: discovered file opens isolated viewer, existing refresh reopens new snapshot, GLB selectable",flush=True)
