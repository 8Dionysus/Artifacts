import subprocess,sys,time,xml.etree.ElementTree as E,re,pathlib
adb,serial=sys.argv[1:]
evidence=pathlib.Path('qa/evidence')
def command(*a, binary=False):
    return subprocess.check_output([adb,'-s',serial,*a], text=not binary)
def tree():
    command('shell','uiautomator','dump','/sdcard/artifacts-ui.xml')
    raw=command('shell','cat','/sdcard/artifacts-ui.xml')
    return E.fromstring(raw)
def tap(text, attempts=12):
    for i in range(attempts):
        root=tree()
        for n in root.iter('node'):
            if text.lower() in (n.get('text','').lower(),n.get('content-desc','').lower()):
                a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')))
                command('shell','input','tap',str((a+c)//2),str((b+d)//2));time.sleep(0.6);return
        time.sleep(.4)
    raise RuntimeError('not found '+text+'; '+str([(n.get('text'),n.get('content-desc')) for n in root.iter('node') if n.get('text') or n.get('content-desc')]))
def screen(name):
    (evidence/(name+'.png')).write_bytes(command('exec-out','screencap','-p',binary=True))
def back():
    command('shell','input','keyevent','4');time.sleep(.6)
def choose(filename):
    tap('Импорт')
    tap('Отдельный файл')
    # DocumentsUI fresh picker may default to Recents. Navigate Downloads via roots.
    try: tap(filename,attempts=2)
    except RuntimeError:
        tap('Show roots')
        tap('Downloads')
        tap(filename)
    time.sleep(1)
screen('00-gallery')
choose('Interactive.html')
screen('01-imported')
assert any(n.get('text','').startswith('v2') or 'Версия 2:' in n.get('content-desc','') for n in tree().iter('node')), 'HTML version badge not shown'
tap('Interactive')
tap('Tap to evolve')
screen('02-html-interactive')
root=tree()
assert any('Phase 1' in n.get('text','') or 'Phase 1' in n.get('content-desc','') for n in root.iter('node')), 'HTML JavaScript test failed'
back()
choose('Wedge.glb')
tap('Wedge')
time.sleep(1)
screen('03-3d-initial')
root=tree()
assert any('12 △' in n.get('text','') for n in root.iter('node')), 'Wrong triangle count'
command('shell','input','swipe','300','800','700','1100','300')
time.sleep(.5)
screen('04-3d-rotated')
from PIL import Image, ImageChops
im1=Image.open(evidence/'03-3d-initial.png').convert('RGB')
im2=Image.open(evidence/'04-3d-rotated.png').convert('RGB')
w,h=im1.size
rect=(w//8,h//4,w*7//8,h*3//4)
c1,c2=im1.crop(rect),im2.crop(rect)
violet=sum(1 for r,g,b in c1.getdata() if b>r*1.1 and r>g*1.1 and b>90)
assert violet>1000, 'No visible geometry: '+str(violet)
changed=sum(1 for r,g,b in ImageChops.difference(c1,c2).getdata() if max(r,g,b)>20)
assert changed>1000,'No orbit geometry change: '+str(changed)
print('Visible purple geometry pixels:',violet,'Changed after orbit:',changed)
tap('+')
screen('05-3d-zoom')
c3=Image.open(evidence/'05-3d-zoom.png').convert('RGB').crop(rect)
assert sum(1 for r,g,b in ImageChops.difference(c2,c3).getdata() if max(r,g,b)>20)>1000,'Zoom did not redraw geometry'
print('PASS: native gallery; SAF imports; interactive HTML; mesh parsing and orbit redraw')
back()
tap('Импорт')
tap('Папка с ресурсами')
# Android DocumentsUI opens the last directory or device root.
try: tap('ScenePackage',attempts=2)
except RuntimeError:
    try: tap('Download',attempts=2)
    except RuntimeError:
        tap('Show roots')
        tap('Downloads')
    tap('ScenePackage')
tap('Use this folder')
try: tap('Allow',attempts=3)
except RuntimeError: pass
time.sleep(1)
time.sleep(1)
screen('06-gallery-preview')
root=tree()
assert any(n.get('text','').startswith('v3.1') or 'Версия 3.1:' in n.get('content-desc','') for n in root.iter('node')), 'Package version badge missing'
preview_image=Image.open(evidence/'06-gallery-preview.png').convert('RGB')
golden=sum(1 for r,g,b in preview_image.getdata() if abs(r-235)<5 and abs(g-180)<5 and abs(b-60)<5)
assert golden>1000, 'Provided preview raster not visible: '+str(golden)
print('Provided preview golden pixels:',golden)
tap('ScenePackage')
time.sleep(1)
screen('06-gltf-package')
root=tree()
assert any('12 △' in n.get('text','') for n in root.iter('node')), 'glTF external buffer did not load'
tap('Происхождение')
time.sleep(.5)
screen('07-provenance')
root=tree()
assert any('Хеш главного файла: совпадает' in n.get('text','') for n in root.iter('node')), 'Canonical provenance hash missing'
print('PASS: glTF external buffer package and canonical provenance')
