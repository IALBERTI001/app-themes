import subprocess as S, re, time, os, sys, traceback
import xml.etree.ElementTree as ET
os.makedirs('shots', exist_ok=True)
PK='com.drakkar.termhome'; bad=[]; n=0
def sh(c,t=60):
    return S.run(['adb','shell',c],capture_output=True,text=True,timeout=t).stdout
def shot(name):
    open(f'shots/{name}.png','wb').write(S.run(['adb','exec-out','screencap','-p'],capture_output=True).stdout)
def nodes():
    for _ in range(6):
        sh('rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml')
        x=sh('cat /sdcard/u.xml')
        if '<hierarchy' in x:
            out=[]
            for e in ET.fromstring(x[x.index('<hierarchy'):]).iter('node'):
                b=list(map(int,re.findall(r'-?\d+',e.get('bounds'))))
                out.append((e.get('text'),b,e.get('class'),e.get('package'),e.get('focused')))
            return out
        time.sleep(1)
    return []
def tab(ns=None):
    ns=ns or nodes(); t=[a[0] for a in ns]
    if not any(a[3]==PK for a in ns): return 'OTHER:'+fg()
    if any(x.startswith('DEVICE ') for x in t): return 'SYS'
    if 'RECENT' in t: return 'APPS'
    if any(a[2].endswith('EditText') for a in ns): return 'GAMES'
    if any('GOOD ' in x for x in t): return 'HOME'
    return '?'+str(t[:8])
def fg():
    m=re.search(r'topResumedActivity=.*? ([\w.]+)/',sh('dumpsys activity activities')); return m.group(1) if m else '?'
def kb(): return 'mInputShown=true' in sh('dumpsys input_method')
def check(name,got,want):
    global n; n+=1
    ok = want(got) if callable(want) else got==want
    print(('PASS ' if ok else 'FAIL ')+name+('' if ok else f'  got={got!r}'),flush=True)
    if not ok: bad.append(name); print('WHY now',sh('date +%T').strip(),'creates',creates(),'tab',tab(),'fg',fg(),flush=True); shot('FAIL_'+re.sub(r'\W+','_',name)[:50])
W=H=0
def size():
    global W,H
    ns=nodes(); W=max(a[1][2] for a in ns); H=max(a[1][3] for a in ns)
def sw(x1,y1,x2,y2,ms=200):
    sh(f'input swipe {int(W*x1)} {int(H*y1)} {int(W*x2)} {int(H*y2)} {ms}'); time.sleep(.8)
left=lambda y=.5:sw(.75,y,.25,y)
right=lambda y=.5:sw(.25,y,.75,y)
def tapn(a): b=a[1]; sh(f'input tap {(b[0]+b[2])//2} {(b[1]+b[3])//2}'); time.sleep(.8)
def find(t,ns=None,sw_=False):
    for a in ns or nodes():
        if (a[0].strip().lstrip('* ').startswith(t) if sw_ else a[0]==t): return a
def field(): return next((a for a in nodes() if a[2].endswith('EditText')),None)
def ftext():
    f=field(); return None if not f else ('' if f[0]=='> SEARCH_' else f[0])
def found():
    m=[re.search(r'// (\d+) FOUND',a[0]) for a in nodes()]; m=[x for x in m if x]; return int(m[0].group(1)) if m else -1
def go(name): 
    t=find(name); tapn(t)
def typ(s): tapn(field()); sh(f'input text {s}'); time.sleep(1)
def home(): sh('input keyevent 3'); time.sleep(1.5)
def tabs_seq(tag):
    home(); check(tag+' start HOME',tab(),'HOME')
    for w in ['APPS','GAMES','SYS','SYS']: left(); check(tag+' swipe left -> '+w,tab(),w)
    for w in ['GAMES','APPS','HOME','HOME']: right(); check(tag+' swipe right -> '+w,tab(),w)
def diag():
    print('DIAG now',sh('date +%T').strip()); print('\n'.join('DIAG '+l[:170] for l in sh('logcat -d -b events').splitlines() if re.search(r'wm_(on_create|on_destroy|relaunch|on_resume|on_top_resumed_gained)|configuration_changed|wallpaper',l))[-6000:],flush=True)
def creates(): return re.findall(r'(\d\d:\d\d:\d\d)\.\d+ .*wm_on_create_called: \[\d+,com.drakkar.termhome.HomeActivity',sh('logcat -d -b events'))
def settle():
    # Android restarts the screen when a wallpaper change alters the system colors. Wait until that is over.
    last=creates(); t=time.time(); t0=t
    while time.time()-t<10 and time.time()-t0<70:
        time.sleep(2); c=creates()
        if c!=last: last=c; t=time.time()
    print('SETTLED creates',last,flush=True)
def cold():
    # touch at once after the first start, and log what Android does to the screen
    for i in range(12):
        sh('input tap 100 200'); left(); t=tab(); print('DIAG cold',i,sh('date +%T').strip(),t,flush=True)
        if t!='APPS': shot(f'1_cold{i}')
        home()
    diag()
def setup():
    print(S.run(['adb','install','old.apk'],capture_output=True,text=True).stdout)
    r=S.run(['adb','install','-r','new.apk'],capture_output=True,text=True); check('new build installs over build 13',(r.stdout+r.stderr),lambda s:'Success' in s)
    sh(f'cmd package set-home-activity {PK}/.HomeActivity')
    sh('cmd overlay enable com.android.internal.systemui.navbar.gestural'); time.sleep(4)
    sh('settings put system accelerometer_rotation 0; settings put secure show_ime_with_hard_keyboard 1; logcat -c')
    home(); time.sleep(8); size(); print('size',W,H,'home',fg()); shot('phone_home')
    settle()
def swipes():
    tabs_seq('phone')
    # scrolling and taps in APPS
    left(); total=found(); print('apps',total)
    a=[x[0] for x in nodes()]; sw(.5,.5,.5,.25,300); b=nodes(); check('vertical scroll stays on APPS',tab(b),'APPS'); check('list did scroll',[x[0] for x in b]!=a,True)
    sw(.4,.25,.55,.5,300); check('diagonal scroll stays on APPS',tab(),'APPS')
    sw(.5,.4,.42,.4,600); check('short slow drag stays',tab(),'APPS')
    sw(.5,.5,.5,.9,200)
    # edges with gesture navigation
    go('GAMES'); sh(f'input swipe 3 {H//2} {W*2//3} {H//2} 200'); time.sleep(1); check('left edge swipe GAMES -> APPS (not back)',tab(),'APPS')
    sh(f'input swipe {W-3} {H//2} {W//3} {H//2} 200'); time.sleep(1); check('right edge swipe APPS -> GAMES (not back)',tab(),'GAMES')
    # mid-drag picture
    home(); y=H//2; sh(f'input motionevent DOWN {W*3//4} {y}; input motionevent MOVE {W*6//10} {y}; input motionevent MOVE {W*4//10} {y}'); shot('phone_mid_swipe'); sh(f'input motionevent UP {W*4//10} {y}'); time.sleep(1); check('drag and release past the middle',tab(),'APPS')
    # rotate phone
    sh('settings put system user_rotation 1'); time.sleep(3); size(); print('land',W,H); check('tab kept after rotate',tab(),'APPS'); tabs_seq('phone landscape')
def search():
    left(); total=found()
    # search + launch: tap on result
    go('APPS'); typ('sett'); shot('phone_search'); k=found(); check('search filters',k,lambda v:0<v<total); check('keyboard open',kb(),True)
    f=field()[1]; sh(f'input swipe {f[2]-60} {(f[1]+f[3])//2} {f[0]+60} {(f[1]+f[3])//2} 200'); time.sleep(1); check('drag on typed text stays',(tab(),ftext()),('APPS','sett'))
    tapn(find('Settings',sw_=True)); time.sleep(2.5); check('tap result opens Settings',fg(),'com.android.settings')
    home(); check('home button -> HOME',tab(),'HOME'); left(); check('search empty after tap launch',(tab(),ftext(),found()),('APPS','',total)); check('keyboard closed',kb(),False); shot('phone_after_launch')
    # double tap on the result must not open another app
    typ('sett'); s=find('Settings',sw_=True)[1]; x,y=(s[0]+s[2])//2,(s[1]+s[3])//2
    sh(f'input tap {x} {y}; input tap {x} {y}; input tap {x} {y}'); time.sleep(3); check('fast taps open only Settings',fg(),'com.android.settings')
    sh('input keyevent 4'); time.sleep(2)
    if fg()!=PK: home(); left()
    check('search empty after going back',(tab(),ftext(),found()),('APPS','',total)); check('keyboard closed after back',kb(),False)
    # LAUNCH button (keyboard may cover it: close it first)
    typ('sett'); 
    if kb(): sh('input keyevent 4'); time.sleep(1)
    go('LAUNCH'); time.sleep(2.5); check('LAUNCH opens Settings',fg(),'com.android.settings'); home(); left(); check('search empty after LAUNCH',(ftext(),found()),('',total))
    # long press pins, then a sideways move must not change tab
    typ('sett'); s=find('Settings',sw_=True)[1]; x,y=(s[0]+s[2])//2,(s[1]+s[3])//2
    sh(f'input motionevent DOWN {x} {y}; sleep 1; for i in 1 2 3 4 5 6; do input motionevent MOVE $(({x}-i*70)) {y}; done; input motionevent UP $(({x}-420)) {y}'); time.sleep(1)
    ns=nodes(); check('long press pins, drag after it stays',(tab(ns),any(q[0].startswith('* Settings') for q in ns)),('APPS',True))
    # swipe with keyboard open to HOME, then pinned tile
    check('keyboard open 2',kb(),True); right(.3); check('swipe with keyboard open -> HOME',tab(),'HOME'); check('keyboard closed on HOME',kb(),False); shot('phone_pinned')
    t=find('Settings')[1]; sh(f'input swipe {(t[0]+t[2])//2} {t[1]-30} {(t[0]+t[2])//2+600} {t[1]-30} 200'); time.sleep(1); check('swipe right from a tile on HOME: no launch',tab(),'HOME')
    left(((t[1]+t[3])/2)/H); check('swipe left over tiles',tab(),'APPS'); check('typed text kept without a launch',ftext(),'sett'); right(.3)
    tapn(find('Settings')); time.sleep(2.5); check('pinned tile opens Settings',fg(),'com.android.settings'); home(); left(); check('search empty after pinned launch',(ftext(),found()),('',total))
def tablet():
    # tablet
    sh('settings put system user_rotation 0; wm size 1280x800; wm density 160'); time.sleep(6); home(); settle(); size(); print('tablet',W,H); shot('tablet_home'); tabs_seq('tablet landscape')
    left(); total=found(); typ('sett'); shot('tablet_search')
    tapn(find('Settings',sw_=True)); time.sleep(2.5); check('tablet: opens Settings',fg(),'com.android.settings'); home(); left(); check('tablet: search empty',(ftext(),found()),('',total)); shot('tablet_apps')
    sh('wm size 800x1280'); time.sleep(6); home(); settle(); size(); print('tablet port',W,H); tabs_seq('tablet portrait')
def look():
    left(); check('first swipe after start',tab(),'APPS'); home()
    # whole swipe squeezed into almost no time, like a phone that stutters
    for w in ['APPS','GAMES','SYS']: sw(.75,.7,.25,.7,1); check('1 ms swipe -> '+w,tab(),w)
    home(); y=int(H*.7)
    sh(f'input motionevent DOWN {W*3//4} {y}; input motionevent MOVE {W//4} {y}; input motionevent UP {W//4} {y}'); time.sleep(1); check('one move swipe over the pinned area',tab(),'APPS'); home()
    left(); typ('sett'); shot('1_search')
    tapn(find('Settings',sw_=True)); time.sleep(2.5); home(); left(); check('search empty',ftext(),''); shot('2_after')
    home(); y=H//2; sh(f'input motionevent DOWN {W*3//4} {y}; input motionevent MOVE {W*6//10} {y}; input motionevent MOVE {W*4//10} {y}'); shot('3_mid'); sh(f'input motionevent UP {W*4//10} {y}'); time.sleep(1)
    sh('cmd window user-rotation lock 1'); time.sleep(4); settle(); size(); print('land',W,H); check('really landscape',W>H,True); tabs_seq('phone landscape'); left(); shot('4_land')
def crash():
    c=sh('logcat -d -b crash'); check('no crash',PK in c,False)
    if PK in c: print(c[-3000:])
try:
    setup(); globals()[sys.argv[1]](); crash()
except Exception: traceback.print_exc(); shot('EXC'); bad.append('script error'); print([a[:2] for a in nodes()][:40])
print(f'RESULT {n-len(bad)}/{n} bad={bad}'); sys.exit(1 if bad else 0)
