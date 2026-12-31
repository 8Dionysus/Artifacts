import pathlib,subprocess,sys,time,re,os,xml.etree.ElementTree as E
adb,serial=sys.argv[1:];ev=pathlib.Path('qa/refresh/evidence')
def run(*a):return subprocess.check_output([adb,'-s',serial,*map(str,a)],text=True)
def tree():
    for _ in range(4):
        out=run('exec-out','uiautomator','dump','/dev/tty')
        if '<?xml' in out:return E.fromstring(out[out.index('<?xml'):out.rindex('</hierarchy>')+12])
        time.sleep(.3)
    raise RuntimeError('UI unavailable')
def find(r,text):
    return next((n for n in r.iter('node') if text in (n.get('text',''),n.get('content-desc',''))),None)
def wait(text,attempts=12):
    for _ in range(attempts):
        r=tree()
        if find(r,text) is not None:return r
        time.sleep(.2)
    raise AssertionError(text+' absent '+str([(n.get('text'),n.get('content-desc')) for n in r.iter('node') if n.get('text') or n.get('content-desc')]))
def tap(text,attempts=12):
    n=find(wait(text,attempts),text);a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')))
    run('shell','input','tap',(a+c)//2,(b+d)//2);time.sleep(.5)
def shot(name): (ev/(name+'.png')).write_bytes(subprocess.check_output([adb,'-s',serial,'exec-out','screencap','-p']))
def back():run('shell','input','keyevent','4');time.sleep(.7)
def push(local,remote):run('push',str(local),remote)
def overwrite_in_place(local,remote):
    # Preserve document inode/identity. adb push directly may replace/revoke a single-document SAF URI.
    push(local,'/data/local/tmp/artifact-refresh-qa')
    run('shell','cat /data/local/tmp/artifact-refresh-qa > '+remote)
    run('shell','rm','/data/local/tmp/artifact-refresh-qa')
def choose(name,folder=False,auto=False,rebind=False):
    if not rebind:tap('Импорт')
    if auto:
        r=wait('Проверять при возврате в приложение')
        n=next(n for n in r.iter('node') if n.get('checkable')=='true')
        a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')))
        run('shell','input','tap',(a+c)//2,(b+d)//2);time.sleep(.3)
    tap('Папка с ресурсами' if folder else 'Отдельный файл')
    try:tap(name,2)
    except AssertionError:
        if folder:
            try:tap('Download',2)
            except AssertionError:tap('Show roots');tap('Downloads')
        else:tap('Show roots');tap('Downloads')
        tap(name)
    if folder:
        tap('USE THIS FOLDER')
        tap('ALLOW')
    time.sleep(.8)
# Synthetic engine QA, including cancellation/large input and glTF.
if not os.environ.get("ARTIFACTS_UI_ONLY"):
    for _ in range(180):
        logs=run('logcat','-d','-s','ArtifactRefreshQA:I')
        if 'FAIL' in logs:raise AssertionError(logs)
        r=tree()
        if find(r,'QA PASS') is not None:break
        if any(n.get('text','').startswith('QA FAIL') for n in r.iter('node')):raise AssertionError(logs)
        time.sleep(.5)
    else:raise AssertionError('Engine QA timeout')
    (ev/'engine.log').write_text(run('logcat','-d','-s','ArtifactRefreshQA:I'))
    print((ev/'engine.log').read_text(),flush=True)
for _ in range(30):
    run('shell','input','keyevent','82')
    try:run('shell','mkdir -p /sdcard/Download && touch /sdcard/Download/qa-ready && rm /sdcard/Download/qa-ready');break
    except subprocess.CalledProcessError:time.sleep(1)
fixtures=pathlib.Path('qa/fixtures')
def single():
    push(fixtures/'Interactive.html','/sdcard/Download/Interactive.html')
    run('shell','am','start','-W','-n','work.maister.artifacts/.MainActivity')
    wait('Артефакты')
    choose('Interactive.html')
    wait('Связан файл')
    tap('Interactive');tap('Tap to evolve');wait('Phase 1')
    # Change actual SAF file while viewer owns the previous immutable snapshot.
    updated=ev/'Updated.html'
    updated.write_text((fixtures/'Interactive.html').read_text().replace('Tap to evolve','Updated artifact').replace('Phase 0','Phase 10'))
    overwrite_in_place(updated,'/sdcard/Download/Interactive.html')
    tap('Проверить содержимое')
    r=tree()
    for _ in range(10):
        r=tree()
        if find(r,'Операция не выполнена') is not None or find(r,'Доступна новая копия') is not None:break
        time.sleep(.2)
    revoked=find(r,'Операция не выполнена') is not None
    if revoked:
        shot('single-provider-revoked');tap('Закрыть');wait('Phase 1')
        print('OBSERVED single provider revoked grant even on edit; old viewer retained',flush=True)
    else:
        wait('Доступна новая копия');wait('Phase 1');shot('viewer-update-available')
        tap('Открыть');wait('Updated artifact');wait('Phase 10');shot('viewer-reloaded')
        print('PASS SAF manual refresh, old interactive state retained until reload',flush=True)
        run('shell','rm','/sdcard/Download/Interactive.html')
        tap('Проверить содержимое');wait('Операция не выполнена');tap('Закрыть');wait('Updated artifact')
    back();wait('Источник требует внимания')
    tap('Происхождение')
    tap('Привязать заново')
    moved=ev/'Moved.html';moved.write_text(updated.read_text().replace('Updated artifact','Moved source'))
    push(moved,'/sdcard/Download/Moved.html')
    choose('Moved.html',rebind=True)
    wait('Связан файл')
    # Verify the private record and staged entry before opening, not a stale gallery card.
    records=run('shell','run-as work.maister.artifacts sh -c "cat files/artifacts/*/record.json"')
    (ev/'rebind-record.json').write_text(records)
    assert 'Moved.html' in records,records
    tap('Interactive');time.sleep(2);shot('moved-rebind-viewer');wait('Moved source');back()
    print('PASS missing source retained, explicit rebind to moved file',flush=True)

def package():
    # Tree with changed JS dependency and automatic resume; no actual remote network.
    pkg=ev/'HTMLPackage';pkg.mkdir(exist_ok=True)
    (pkg/'index.html').write_text('<!doctype html><head><meta name="abyss:artifact_id" content="qa-linked-html"></head><body><h1 id="status"></h1><script src="app.js"></script></body>')
    (pkg/'app.js').write_text('document.getElementById("status").textContent="Dependency v1"')
    push(pkg,'/sdcard/Download/')
    choose('HTMLPackage',folder=True,auto=True)
    tap('HTMLPackage');wait('Dependency v1')
    (pkg/'app.js').write_text('document.getElementById("status").textContent="Dependency v2"')
    # Ensure both content and provider modification time change, then resume after throttle.
    time.sleep(1.1);overwrite_in_place(pkg/'app.js','/sdcard/Download/HTMLPackage/app.js')
    run('shell','input','keyevent','3');time.sleep(5.5)
    run('shell','am','start','-W','-n','work.maister.artifacts/.MainActivity')
    wait('Доступна новая копия');wait('Dependency v1');shot('auto-package-update')
    tap('Открыть');wait('Dependency v2');shot('auto-package-reloaded')
    print('PASS actual tree dependency-only auto refresh on resume, no forced viewer reload',flush=True)

mode=os.environ.get("ARTIFACTS_QA_MODE", "both")
for name,fn in [("tree",package),("single",single)]:
    if mode not in (name,"both"):continue
    run("shell","am","start","-W","-n","work.maister.artifacts/.MainActivity");wait("Артефакты")
    try:fn()
    except Exception as e:
        shot(name+"-failure");(ev/(name+"-failure.txt")).write_text(str(e)); print(name+" FAIL: "+str(e),flush=True)
        raise
    if name=="tree" and mode=="both":
        back();run("shell","pm","clear","work.maister.artifacts")
