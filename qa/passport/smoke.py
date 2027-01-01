"""One Rust-core-generated synthetic passport, actual Android UI: signature, hash, issuer, badge."""
import base64, json, pathlib, re, subprocess, sys, time, xml.etree.ElementTree as ET
adb, serial=sys.argv[1:]
ev=pathlib.Path("qa/passport/evidence");ev.mkdir(parents=True,exist_ok=True)
fixture=pathlib.Path("qa/passport/fixture")
def run(*a):return subprocess.check_output([adb,"-s",serial,*map(str,a)],text=True)
def tree():
    for _ in range(4):
        out=run("exec-out","uiautomator","dump","/dev/tty")
        if "<?xml" in out and "</hierarchy>" in out:
            return ET.fromstring(out[out.index("<?xml"):out.rindex("</hierarchy>")+12])
        time.sleep(.4)
    raise RuntimeError("UIAutomator returned no hierarchy after retry: "+out[:200])
def find(r,label,exact=True):
    return next((n for n in r.iter("node") if any((label.casefold()==v.casefold() if exact else label.casefold() in v.casefold())
        for v in (n.get("text",""),n.get("content-desc","")))),None)
def wait(label,exact=True,attempts=15):
    for _ in range(attempts):
        r=tree()
        if find(r,label,exact) is not None:return r
        time.sleep(.2)
    raise AssertionError(label+" absent: "+str([(n.get("text"),n.get("content-desc")) for n in r.iter("node") if n.get("text") or n.get("content-desc")]))
def tap(label,attempts=15):
    n=find(wait(label,attempts=attempts),label);a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds")))
    run("shell","input","tap",(a+c)//2,(b+d)//2);time.sleep(.4)
def shot(name): (ev/(name+".png")).write_bytes(subprocess.check_output([adb,"-s",serial,"exec-out","screencap","-p"]))
def back():run("shell","input","keyevent","4");time.sleep(.4)
def overwrite(local,remote):
    run("push",local,"/data/local/tmp/passport-qa")
    run("shell","cat /data/local/tmp/passport-qa > "+remote)
    run("shell","rm","/data/local/tmp/passport-qa")
def choose(name,folder=False):
    tap("Импорт");tap("Папка с ресурсами" if folder else "Отдельный файл")
    try:tap(name,2)
    except AssertionError:
        if folder:
            try:tap("Download",2)
            except AssertionError:tap("Show roots");tap("Downloads")
        else:tap("Show roots");tap("Downloads")
        tap(name)
    if folder:tap("USE THIS FOLDER");tap("ALLOW")
def verify_details(source,signature,hash_text,name):
    tap("Происхождение");r=wait(source,False)
    assert find(r,signature,False) is not None,[(n.get("text"),n.get("content-desc")) for n in r.iter("node")]
    assert find(r,hash_text,False) is not None,[(n.get("text"),n.get("content-desc")) for n in r.iter("node")]
    if "действительна" in signature:assert find(r,"доверие к ключу не установлено",False) is not None
    shot(name);tap("Закрыть")
subject=(fixture/"subject.html").read_bytes()
passport=(fixture/"subject.html.passport.json").read_bytes()
local=ev/"subject.html";local.write_bytes(subject)
sidecar=ev/"subject.html.passport.json";sidecar.write_bytes(passport)
# The shared-storage FUSE mount may lag sys.boot_completed on a fresh disposable image.
for _ in range(30):
    try:
        run("shell","mkdir -p /sdcard/Download && touch /sdcard/Download/passport-qa-ready && rm /sdcard/Download/passport-qa-ready")
        break
    except subprocess.CalledProcessError:time.sleep(1)
else:raise RuntimeError("Disposable shared storage not writable")
overwrite(local,"/sdcard/Download/subject.html")
overwrite(sidecar,"/sdcard/Download/subject.html.passport.json")
# Other files, even a plausible signed passport, must not be copied with this subject.
overwrite(sidecar,"/sdcard/Download/unrelated.html.passport.json")
overwrite(local,"/sdcard/Download/unrelated.txt")
embedded=ev/"Embedded.html"
embedded.write_bytes(subject+b"\n<!-- AbyssProvenance:v1:"+base64.b64encode(passport)+b" -->\n")
overwrite(embedded,"/sdcard/Download/Embedded.html")
run("shell","am","start","-W","-n","work.maister.artifacts/.MainActivity");wait("Артефакты")
# Explicit, user-like system Settings grant on the new disposable test device.
tap("Настроить автопоиск");tap("Разрешить поиск общих папок");tap("Allow access to manage all files")
assert "allow" in run("shell","appops","get","work.maister.artifacts","MANAGE_EXTERNAL_STORAGE").lower()
back();wait("subject.html");wait("Embedded.html")
tap("subject.html");wait("Signed synthetic artifact")
verify_details("subject.html.passport.json","Подпись Ed25519: действительна","Хеш главного файла: совпадает","verified-passport")
record=json.loads(run("shell","run-as work.maister.artifacts sh -c 'cat files/artifacts/*/record.json'"))
assert set(record["files"])=={"subject.html","subject.html.passport.json"},list(record["files"])
back();wait("Версия 7.3: подпись и хеш подтверждены, ключ не доверен",False);shot("verified-badge")
tap("subject")
# Modify only the signed subject. Signature remains authentic, subject hash no longer matches.
local.write_bytes(subject.replace(b"Signed synthetic artifact",b"Changed synthetic artifact"))
overwrite(local,"/sdcard/Download/subject.html")
tap("Проверить содержимое");wait("Доступна новая копия");tap("Открыть");wait("Changed synthetic artifact")
verify_details("subject.html.passport.json","Подпись Ed25519: действительна","Хеш главного файла: НЕ СОВПАДАЕТ","modified-content")
back();wait("Версия 7.3: заявленная, подпись не подтверждена",False);shot("declared-badge")
# Restore subject, alter signed claim only. SHA matches, actual signature must fail.
local.write_bytes(subject);overwrite(local,"/sdcard/Download/subject.html")
doc=json.loads(passport);doc["observation"]["creator"]["model"]="modified claim"
sidecar.write_text(json.dumps(doc,ensure_ascii=False));overwrite(sidecar,"/sdcard/Download/subject.html.passport.json")
tap("subject");tap("Проверить содержимое");wait("Доступна новая копия");tap("Открыть");wait("Signed synthetic artifact")
verify_details("subject.html.passport.json","Подпись Ed25519: НЕВЕРНА","Хеш главного файла: совпадает","modified-signature")
back()
# The same original Rust-generated passport appended to HTML covers exact pre-carrier bytes.
tap("Embedded.html");wait("Signed synthetic artifact")
verify_details("Встроенный паспорт HTML","Подпись Ed25519: действительна","Хеш исходных байтов до паспорта: совпадает","embedded-passport")
back();wait("Версия 7.3: подпись и хеш подтверждены, ключ не доверен",False)
print("PASS actual auto-open UI: exact named sidecar only, Rust signature, changed subject/claim, version labels, untrusted issuer, embedded exact hash",flush=True)
