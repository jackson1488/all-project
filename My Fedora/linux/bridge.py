"""One JSON request over an authenticated SSH channel."""
import signal, time
import base64, hashlib, http.client, json, os, sys, stat, subprocess
from pathlib import Path

HOME = Path('/home/jackson')
CONFIG = HOME / '.config/my-fedora'
SERVICES = {'OpenCode': [str(HOME/'.local/bin/opencode'), 'serve', '--hostname', '127.0.0.1', '--port', '4098'],
            'RustDesk': ['/usr/bin/rustdesk'],
            'OmniRoute': [str(HOME/'анимация/omniroute/start.sh')]}

def files(path):
    # Walk open directory handles without following symlinks or crossing mounts.
    if not isinstance(path, list) or len(path) > 40:
        raise ValueError()
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open(HOME, flags)
    def mount(d):
        return next(x for x in Path(f'/proc/self/fdinfo/{d}').read_text().splitlines() if x.startswith('mnt_id:'))
    try:
        root = mount(fd)
        for name in path:
            if not name or name.startswith('.') or '/' in name or '\x00' in name:
                raise ValueError()
            child = os.open(name, flags, dir_fd=fd)
            os.close(fd)
            fd = child
            if mount(fd) != root or os.fstat(fd).st_uid != os.getuid():
                raise PermissionError()
        out = []
        for n in sorted(os.listdir(fd), key=str.casefold):
            if n.startswith('.'):
                continue
            try:
                s = os.stat(n, dir_fd=fd, follow_symlinks=False)
            except OSError:
                continue
            if s.st_uid == os.getuid() and (stat.S_ISDIR(s.st_mode) or stat.S_ISREG(s.st_mode)):
                out.append(dict(name=n, folder=stat.S_ISDIR(s.st_mode), bytes=s.st_size))
        return out[:1000]
    finally:
        os.close(fd)

def apps():
    from gi.repository import Gio
    return {a.get_id():a for a in Gio.AppInfo.get_all() if a.should_show() and a.get_id()}

def unit(key):
    return 'myfedora-' + hashlib.sha256(key.encode()).hexdigest()[:20] + '.service'

def command(*args):
    return subprocess.run(args, capture_output=True, text=True, timeout=18)

def running():
    r = command('systemctl','--user','list-units','--state=active,activating','--plain','--no-legend','myfedora-*.service')
    if r.returncode:
        raise RuntimeError('Сеанс systemd недоступен')
    return {line.split()[0] for line in r.stdout.splitlines() if line.split()}

def read_cpu():
    fields = list(map(int,Path('/proc/stat').read_text().splitlines()[0].split()[1:9]))
    return sum(fields),fields[3]+fields[4]

def snapshot():
    records={}
    for proc in Path('/proc').iterdir():
        if not proc.name.isdigit():
            continue
        try:
            if proc.stat().st_uid!=os.getuid():
                continue
            raw=(proc/'stat').read_text()
            tail=raw.rsplit(')',1)[1].split()
            if tail[0]=='Z':
                continue
            name=raw.split('(',1)[1].rsplit(')',1)[0]
            group=(proc/'cgroup').read_text().strip().split('/')[-1]
            exe=os.path.basename(os.readlink(proc/'exe'))
            pid=int(proc.name)
            records[pid]=dict(pid=pid,name=name,exe=exe,group=group,ppid=int(tail[1]),
                token=tail[19],ram=int(tail[21])*os.sysconf('SC_PAGE_SIZE')//1024,
                ticks=int(tail[11])+int(tail[12]))
        except (OSError,ValueError,IndexError):
            continue
    return records

def service(p):
    exe=p['exe'].lower()
    if exe in ('ai.opencode','opencode-cli','opencode','opencode-desktop'):
        return 'OpenCode'
    if exe in ('omniroute-desktop','omniroute') or p['name'].lower().startswith('omniroute ('):
        return 'OmniRoute'
    if exe=='rustdesk':
        return 'RustDesk'
    return None

def eligible(p):
    if p['pid'] in (1,os.getpid(),os.getppid()) or p['exe'] in (
        'systemd','gnome-shell','gnome-session-binary','sshd','sshd-session','dbus-broker',
        'dbus-daemon','pipewire','wireplumber','Xwayland','xdg-desktop-portal'):
        return False
    group=p['group']
    return bool(service(p) or (group.startswith('app-') and group.endswith(('.scope','.service')))
                or group.startswith('myfedora-'))

def roots(records,key):
    matches={pid:p for pid,p in records.items() if service(p)==key}
    return [p for p in matches.values() if p['ppid'] not in matches]

def identity(p):
    return str(p['pid'])+'@'+p['token']

def terminate(ref):
    pid=int(ref.split('@')[0])
    if pid<=1:
        raise ValueError()
    try:
        fd=os.pidfd_open(pid)
    except ProcessLookupError:
        return
    try:
        p=snapshot().get(pid)
        if not p or identity(p)!=ref or not eligible(p):
            raise RuntimeError('Список изменился. Обнови диспетчер.')
        signal.pidfd_send_signal(fd,signal.SIGTERM)
    finally:
        os.close(fd)

def menu(action,records):
    active=running()
    listing={key:key for key in SERVICES}
    groups={}
    if action=='apps':
        for key,app in apps().items():
            label=app.get_display_name()
            if label.lower() in ('opencode','omniroute','rustdesk'):
                continue
            listing[key]=label
            exe=os.path.basename(app.get_executable() or '')
            if exe and exe not in ('env','sh','bash','flatpak','python3','java','gio','ptyxis','electron','snap','systemd-run'):
                groups[key]=exe
    result=[]
    for key,label in listing.items():
        owned=unit(key) in active
        found=roots(records,key) if key in SERVICES else [
            p for p in records.values() if eligible(p) and p['exe']==groups.get(key)
            and records.get(p['ppid'],{}).get('exe')!=p['exe']]
        refs=[identity(p) for p in found if p['group']!=unit(key)]
        result.append(dict(id=key,name=label,active=bool(owned or refs),own=owned,refs=refs))
    return result

def manage(q):
    key=q['id']
    mode='home' if key in SERVICES else 'apps'
    def status():
        return next(row for row in menu(mode,snapshot()) if row['id']==key)
    state=status()
    name=unit(key)
    if q['action']=='start':
        if state['active']:
            return state
        argv=SERVICES.get(key)
        if not argv:
            argv=['/usr/bin/gio','launch',apps()[key].get_filename()]
        r=command('systemd-run','--user','--collect','--unit='+name,'--property=ExitType=cgroup',
                  '--property=TimeoutStopSec=8s','--working-directory='+str(HOME),'--',*argv)
        if r.returncode:
            raise RuntimeError('Не удалось запустить приложение. Проверь журнал systemd.')
    else:
        if sorted(state['refs'])!=sorted(q.get('refs',[])) or state['own']!=q.get('own',True):
            raise RuntimeError('Состав процессов изменился. Обнови список и повтори.')
        if state['own'] and command('systemctl','--user','stop',name).returncode:
            raise RuntimeError('Не удалось остановить группу.')
        for ref in state['refs']:
            terminate(ref)
    time.sleep(.35)
    return status()

def dashboard(action):
    before=read_cpu()
    old=snapshot() if action=='tasks' else {}
    time.sleep(.23)
    records=snapshot()
    after=read_cpu()
    elapsed=max(1,after[0]-before[0])
    mem={k:int(v.split()[0]) for k,v in (line.split(':') for line in Path('/proc/meminfo').read_text().splitlines())}
    result=dict(cpu=max(0,round(100*(1-(after[1]-before[1])/elapsed))),
                ram=round(100*(1-mem['MemAvailable']/mem['MemTotal'])),
                total=round(mem['MemTotal']/1048576,1),count=len(records))
    if action=='tasks':
        rows=[]
        for pid,p in records.items():
            prev=old.get(pid)
            ticks=p['ticks']-prev['ticks'] if prev and prev['token']==p['token'] else 0
            if pid!=os.getpid():
                rows.append(dict(pid=pid,name=p['name'],cpu=round(100*max(0,ticks)/elapsed,1),
                                 ram=p['ram'],ref=identity(p) if eligible(p) else None))
        result['tasks']=rows
    if action in ('home','apps'):
        result['apps']=menu(action,records)
    return result

def chat(q):
    cfg = json.loads((CONFIG/'model.json').read_text())
    prompt = [{'type':'text','text':q['text'][:12000]}]
    if q.get('image'):
        base64.b64decode(q['image'],validate=True)
        prompt.append({'type':'image_url','image_url':{'url':'data:image/jpeg;base64,'+q['image']}})
    messages = [{'role':m['role'],'content':m['text'][:12000]} for m in q.get('history',[])[-8:] if m['role'] in ('assistant','user')]
    messages.append({'role':'user','content':prompt})
    con = http.client.HTTPConnection('127.0.0.1',int(cfg['port']),timeout=90)
    con.request('POST','/v1/chat/completions',json.dumps(dict(model=cfg['model'],messages=messages)),
                {'Content-Type':'application/json','Authorization':'Bearer '+cfg.get('key','')})
    res = con.getresponse()
    if res.status != 200:
        raise RuntimeError('Проверь модель и настройки OmniRoute')
    return {'answer':json.loads(res.read(2000000))['choices'][0]['message']['content']}

def store(q):
    import datetime, secrets
    bucket = q['bucket']
    if bucket not in ('Photos','Scans','Chats'):
        raise ValueError()
    if bucket == 'Chats':
        body = json.dumps(q['messages'],ensure_ascii=False,indent=2).encode()
        ext = '.json'
    else:
        body = base64.b64decode(q['image'],validate=True)
        if not body.startswith(b'\xff\xd8\xff') or not body.endswith(b'\xff\xd9'):
            raise ValueError()
        ext = '.jpg'
    if not 0 < len(body) <= 5000000:
        raise ValueError()
    flags = os.O_DIRECTORY|os.O_NOFOLLOW|os.O_RDONLY
    parent = os.open(HOME/'My Fedora',flags)
    try:
        try:
            os.mkdir(bucket,0o700,dir_fd=parent)
        except FileExistsError:
            pass
        dest = os.open(bucket,flags,dir_fd=parent)
        try:
            if os.fstat(dest).st_uid!=os.getuid() or os.fstat(dest).st_dev!=os.fstat(parent).st_dev:
                raise PermissionError()
            name = datetime.datetime.now().strftime('%Y-%m-%d_%H-%M-%S_')+secrets.token_hex(4)+ext
            f = os.open(name,os.O_CREAT|os.O_WRONLY|os.O_EXCL|os.O_NOFOLLOW,0o600,dir_fd=dest)
            with os.fdopen(f,'wb') as output:
                output.write(body)
            return {'saved':bucket+'/'+name}
        finally:
            os.close(dest)
    finally:
        os.close(parent)

def dispatch(q):
    action = q['action']
    if action == 'save':
        return store(q)
    if action == 'files':
        return {'items':files(q['path'])}
    if action == 'chat':
        return chat(q)
    if action in ('start','stop'):
        return manage(q)
    if action=='terminate':
        terminate(q['ref'])
        return {'requested':True}
    if action in ('home','apps','tasks','metrics'):
        return dashboard(action)
    raise ValueError()

if __name__=='__main__':
    if Path.home()!=HOME or os.getuid()!=HOME.stat().st_uid:
        raise PermissionError()
    try:
        result=dispatch(json.loads(sys.stdin.buffer.readline(8000000)))
    except RuntimeError as e:
        result={'error':str(e)}
    except Exception:
        result={'error':'Проверь настройки, службу или доступ к файлу.'}
    print(json.dumps(result))
