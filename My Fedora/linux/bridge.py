"""One JSON request over an authenticated SSH channel."""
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

def manage(key, start):
    if key in SERVICES:
        argv = SERVICES[key]
    else:
        app = apps()[key]
        if not app.get_filename():
            raise ValueError()
        argv = ['/usr/bin/gio','launch',app.get_filename()]
    name = unit(key)
    if (name in running()) != start:
        if start:
            r = command('systemd-run','--user','--collect','--unit='+name,'--property=ExitType=cgroup',
                        '--property=TimeoutStopSec=8s','--working-directory='+str(HOME), '--', *argv)
        else:
            r = command('systemctl','--user','stop',name)
        if r.returncode:
            raise RuntimeError('Не удалось изменить состояние. Проверь журнал systemd и установку приложения.')
    return {'active':name in running()}

def tasks():
    r = command('ps','-u',str(os.getuid()),'-o','pid=,rss=,pcpu=,comm=','--sort=-rss')
    return [x.split(None,3) for x in r.stdout.splitlines() if len(x.split(None,3))==4][:150]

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
        return manage(q['id'],action=='start')
    if action == 'tasks':
        return {'tasks':tasks()}
    if action in ('home','apps'):
        active = running()
        listing = {k:k for k in SERVICES}
        if action=='apps':
            listing.update({k:v.get_display_name() for k,v in apps().items() if v.get_display_name().casefold() not in ('rustdesk','omniroute')})
        mem = {k:int(v.split()[0]) for k,v in (line.split(':') for line in Path('/proc/meminfo').read_text().splitlines())}
        return dict(ram=round(100*(1-mem['MemAvailable']/mem['MemTotal'])),load=round(os.getloadavg()[0],2),
                    apps=[dict(id=k,name=v,active=unit(k) in active) for k,v in listing.items()])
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
