"""One JSON request over an authenticated SSH channel."""
import signal, time
import base64, hashlib, http.client, json, os, sys, stat, subprocess
from pathlib import Path
from contextlib import contextmanager

HOME = Path('/home/jackson')
CONFIG = HOME / '.config/my-fedora'
DESKTOP={'OpenCode':'opencode.desktop','RustDesk':'rustdesk.desktop','OmniRoute':'omniroute.desktop'}
SERVICES = {'OpenCode': None,
            'RustDesk': ['/usr/bin/rustdesk'],
            'OmniRoute': [str(HOME/'анимация/omniroute/start.sh')]}

def mount_id(fd):
    return next(line for line in Path(f'/proc/self/fdinfo/{fd}').read_text().splitlines() if line.startswith('mnt_id:'))

def safe_name(name):
    if not isinstance(name,str) or not name or name.startswith('.') or '/' in name or '\x00' in name:
        raise ValueError()
    return name

def open_directory(path):
    if not isinstance(path,list) or len(path)>40:
        raise ValueError()
    flags=os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW
    fd=os.open(HOME,flags)
    try:
        root=mount_id(fd)
        for name in path:
            child=os.open(safe_name(name),flags,dir_fd=fd)
            os.close(fd)
            fd=child
            if mount_id(fd)!=root or os.fstat(fd).st_uid!=os.getuid():
                raise PermissionError()
        return fd
    except BaseException:
        os.close(fd)
        raise

def open_file_on_desktop(path,name):
    name=safe_name(name)
    parent=open_directory(path)
    try:
        descriptor=os.open(name,os.O_PATH|os.O_NOFOLLOW,dir_fd=parent)
        try:
            metadata=os.fstat(descriptor)
            if metadata.st_uid!=os.getuid() or not stat.S_ISREG(metadata.st_mode) or mount_id(descriptor)!=mount_id(parent):
                raise PermissionError()
            full=HOME.joinpath(*path,name)
            if Path(os.readlink(f'/proc/self/fd/{descriptor}'))!=full:
                raise PermissionError()
            result=command('/usr/bin/gio','open',str(full))
            if result.returncode:
                raise RuntimeError('Fedora не смогла открыть файл.')
            return {'opened':True}
        finally:
            os.close(descriptor)
    finally:
        os.close(parent)

def files(path):
    fd=open_directory(path)
    try:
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

@contextmanager
def readable(path,name):
    parent=open_directory(path)
    try:
        fd=os.open(safe_name(name),os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=parent)
        with os.fdopen(fd,'rb') as stream:
            st=os.fstat(fd)
            if not stat.S_ISREG(st.st_mode) or st.st_uid!=os.getuid() or mount_id(fd)!=mount_id(parent):
                raise PermissionError()
            yield parent,stream,st
    finally:
        os.close(parent)

def file_version(st):
    return f'{st.st_ino}:{st.st_size}:{st.st_mtime_ns}'

def read_file(q):
    with readable(q['path'],q['name']) as (_,stream,st):
        offset=q.get('offset',0)
        if not isinstance(offset,int) or offset<0 or offset>st.st_size:
            raise ValueError()
        version=file_version(st)
        if q.get('version',version)!=version:
            raise RuntimeError('Файл изменился. Открой его снова.')
        stream.seek(offset)
        data=stream.read(512*1024)
        return dict(chunk=base64.b64encode(data).decode(),size=st.st_size,version=version)

def edit_file(q):
    name=safe_name(q['name'])
    data=q['text'].encode('utf8')
    limit=1024*1024
    if len(data)>limit:
        raise RuntimeError('Текст превышает 1 МБ.')
    with readable(q['path'],name) as (parent,stream,st):
        if st.st_size>limit or file_version(st)!=q['version']:
            raise RuntimeError('Файл изменился. Открой его снова.')
        stream.read().decode('utf8')
        import secrets
        temporary='.myfedora-'+secrets.token_hex(12)
        fd=os.open(temporary,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600,dir_fd=parent)
        try:
            with os.fdopen(fd,'wb') as output:
                output.write(data);output.flush()
                os.fchmod(output.fileno(),stat.S_IMODE(st.st_mode)&0o777)
                os.fsync(output.fileno())
            if file_version(os.stat(name,dir_fd=parent,follow_symlinks=False))!=q['version']:
                raise RuntimeError('Файл изменился. Открой его снова.')
            os.rename(temporary,name,src_dir_fd=parent,dst_dir_fd=parent)
            return {'saved':True,'version':file_version(os.stat(name,dir_fd=parent,follow_symlinks=False))}
        finally:
            try:os.unlink(temporary,dir_fd=parent)
            except FileNotFoundError:pass

def move_file(q):
    import ctypes, errno
    name=safe_name(q['name'])
    new_name=safe_name(q.get('newName',name))
    with readable(q['path'],name) as (source,_,st):
        dest=open_directory(q['destination'])
        try:
            if file_version(os.stat(name,dir_fd=source,follow_symlinks=False))!=file_version(st):
                raise RuntimeError('Файл изменился. Обнови список.')
            rename=ctypes.CDLL(None,use_errno=True).renameat2
            rename.argtypes=[ctypes.c_int,ctypes.c_char_p,ctypes.c_int,ctypes.c_char_p,ctypes.c_uint]
            if rename(source,os.fsencode(name),dest,os.fsencode(new_name),1)!=0:
                if ctypes.get_errno()==errno.EEXIST:
                    raise RuntimeError('В этой папке уже есть файл с таким именем.')
                raise RuntimeError('Не удалось переместить файл.')
            return {'moved':True}
        finally:
            os.close(dest)

def apps():
    from gi.repository import Gio
    return {a.get_id():a for a in Gio.AppInfo.get_all() if a.should_show() and a.get_id()}

def unit(key):
    if key=='OpenCode': key='OpenCodeDesktop'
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
    if exe in ('ai.opencode','opencode-desktop'):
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

def desktop_icons(keys):
    import gi
    gi.require_version('Gtk','3.0')
    from gi.repository import Gio, Gtk
    theme=Gtk.IconTheme.new()
    theme.set_custom_theme(Gio.Settings.new('org.gnome.desktop.interface').get_string('icon-theme'))
    catalog=apps()
    icons={}
    for k in keys[:180]:
        a=catalog.get(DESKTOP.get(k,k))
        if not a or not a.get_icon():
            continue
        try:
            info=theme.lookup_by_gicon(a.get_icon(),48,Gtk.IconLookupFlags.FORCE_SIZE)
            if info:
                pix=info.load_icon()
                data=pix.save_to_bufferv('png',[],[])[1]
                if len(data)<32000:
                    icons[k]=base64.b64encode(data).decode('ascii')
        except Exception:
            continue
    return {'icons':icons}

def io_counts():
    rx=tx=0
    for line in Path('/proc/net/dev').read_text().splitlines()[2:]:
        name,values=line.split(':',1)
        if not (Path('/sys/class/net')/name.strip()/'device').exists():
            continue
        items=values.split()
        rx+=int(items[0]);tx+=int(items[8])
    devices={}
    for drive in Path('/sys/block').iterdir():
        if not (drive/'device').exists():
            continue
        try:
            val=(drive/'stat').read_text().split()
            devices[drive.name]=(int(val[2])*512,int(val[6])*512,int(val[9]))
        except (OSError,IndexError,ValueError):
            pass
    return time.monotonic(),rx,tx,devices

def io_rates(first,last):
    dt=max(.001,last[0]-first[0])
    disk=[]
    for dev,after in last[3].items():
        if dev in first[3]:
            disk.append([max(0,(x-y)/dt) for x,y in zip(after,first[3][dev])])
    fs=os.statvfs(HOME)
    capacity=fs.f_blocks*fs.f_frsize
    free=fs.f_bavail*fs.f_frsize
    return dict(disk=min(100,round(max((d[2] for d in disk),default=0)/10)),
      read=round(sum(d[0] for d in disk)),write=round(sum(d[1] for d in disk)),
      space=round(100*(1-free/max(1,capacity))),free=round(free/2**30,1),
      rx=max(0,round((last[1]-first[1])/dt)),tx=max(0,round((last[2]-first[2])/dt)))

def desktop_matches(p,key,executable):
    if not eligible(p):
        return False
    group=p['group']
    stem=key.removesuffix('.desktop')
    if group.startswith(('app-gnome-'+stem+'-','app-'+stem+'-','app-flatpak-'+stem+'-')):
        return True
    return bool(executable and p['exe']==executable)

def request_quit(key,refs):
    # Only use an exported quit action when the D-Bus owner is the selected application.
    from gi.repository import Gio
    busname=DESKTOP.get(key,key).removesuffix('.desktop')
    if not Gio.Application.id_is_valid(busname) or not refs:
        return False
    try:
        conn=Gio.bus_get_sync(Gio.BusType.SESSION)
        from gi.repository import GLib
        pid=conn.call_sync('org.freedesktop.DBus','/org/freedesktop/DBus','org.freedesktop.DBus',
             'GetConnectionUnixProcessID',GLib.Variant('(s)',(busname,)),None,Gio.DBusCallFlags.NONE,900,None).unpack()[0]
        p=snapshot().get(pid)
        if not p or identity(p) not in refs:
            return False
        path='/'+busname.replace('.','/').replace('-','_')
        flags=Gio.DBusCallFlags.NO_AUTO_START
        actions=conn.call_sync(busname,path,'org.gtk.Actions','List',None,None,flags,900,None).unpack()[0]
        if 'quit' not in actions:
            return False
        conn.call_sync(busname,path,'org.gtk.Actions','Activate',GLib.Variant('(sava{sv})',('quit',[],{})),None,flags,1500,None)
        return True
    except Exception:
        return False

def rustdesk_service_enabled():
    return Path('/usr/local/share/my-fedora/rustdesk-on-demand').is_file()

def rustdesk_service_state():
    active=command('/usr/bin/systemctl','is-active','--quiet','rustdesk.service').returncode==0
    return dict(id='RustDesk',name='RustDesk',active=active,own=True,refs=[],internal=[])

def manage_rustdesk_service(action):
    if action not in ('start','stop'):
        raise ValueError()
    result=command('/usr/bin/systemctl','--no-ask-password',action,'rustdesk.service')
    if result.returncode:
        raise RuntimeError('Не удалось переключить службу RustDesk. Проверь разрешение My Fedora на ноутбуке.')
    return rustdesk_service_state()

def menu(action,records):
    active=running()
    listing={key:key for key in SERVICES}
    groups={}
    if action=='apps':
        catalog=apps()
        names=[os.path.basename(a.get_executable() or '') for a in catalog.values()]
        for key,app in catalog.items():
            label=app.get_display_name()
            if label.lower() in ('opencode','omniroute','rustdesk'):
                continue
            listing[key]=label
            exe=os.path.basename(app.get_executable() or '')
            if exe and names.count(exe)==1 and exe not in ('env','sh','bash','flatpak','python3','java','gio','ptyxis','electron','snap','systemd-run'):
                groups[key]=exe
    result=[]
    for key,label in listing.items():
        if key=='RustDesk' and rustdesk_service_enabled():
            result.append(rustdesk_service_state())
            continue
        owned=unit(key) in active
        found=roots(records,key) if key in SERVICES else [
            p for p in records.values() if desktop_matches(p,key,groups.get(key))
            and (p['ppid'] not in records or not desktop_matches(records[p['ppid']],key,groups.get(key)))]
        refs=[identity(p) for p in found if p['group']!=unit(key)]
        owned_refs=[identity(p) for p in found if p['group']==unit(key)]
        result.append(dict(id=key,name=label,active=bool(owned or refs),own=owned,refs=refs,internal=owned_refs))
    return result

def manage(q):
    key=q['id']
    if key=='RustDesk' and rustdesk_service_enabled():
        return manage_rustdesk_service(q['action'])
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
            desktop=apps().get(DESKTOP.get(key,key))
            if not desktop or not desktop.get_filename():
                raise RuntimeError('Ярлык приложения недоступен в GNOME.')
            argv=['/usr/bin/gio','launch',desktop.get_filename()]
        r=command('systemd-run','--user','--collect','--unit='+name,'--property=ExitType=cgroup',
                  '--property=TimeoutStopSec=8s','--working-directory='+str(HOME),'--',*argv)
        if r.returncode:
            raise RuntimeError('Не удалось запустить приложение. Проверь журнал systemd.')
    else:
        if (sorted(state['refs'])!=sorted(q.get('refs',[])) or state['own']!=q.get('own',True)
                or ('internal' in q and sorted(q['internal'])!=sorted(state['internal']))):
            raise RuntimeError('Состав процессов изменился. Обнови список и повтори.')
        graceful=key!='OmniRoute' and request_quit(key,state['refs']+state['internal'])
        if not graceful:
            if state['own'] and command('systemctl','--user','stop',name).returncode:
                raise RuntimeError('Не удалось остановить группу.')
            for ref in state['refs']:
                terminate(ref)
    for delay in (.25,.4,.7,1):
        time.sleep(delay)
        current=status()
        if current['active']==(q['action']=='start'):
            return current
    return current

def gpu_sample():
    """Read DRM engine time for this user's graphics clients."""
    clients = {}
    for proc in Path('/proc').iterdir():
        try:
            if not proc.name.isdecimal() or proc.stat().st_uid != os.getuid():
                continue
            for fd in (proc/'fd').iterdir():
                try:
                    if not os.readlink(fd).startswith('/dev/dri/'):
                        continue
                    data = dict(line.split(':',1) for line in (proc/'fdinfo'/fd.name).read_text().splitlines() if ':' in line)
                    if 'drm-client-id' not in data:
                        continue
                    client = (data.get('drm-pdev',data.get('drm-driver','')).strip(),data['drm-client-id'].strip())
                    for key,value in data.items():
                        if key.startswith('drm-engine-') and value.strip().endswith(' ns'):
                            counter = (client,key)
                            clients[counter] = max(clients.get(counter,0),int(value.split()[0]))
                except (OSError,ValueError):
                    continue
        except OSError:
            continue
    return time.monotonic_ns(),clients

def gpu_percent(old,new):
    elapsed = max(1,new[0]-old[0])
    engines = {}
    for counter in old[1].keys() & new[1].keys():
        engine=counter[0][0],counter[1]
        engines[engine]=engines.get(engine,0)+max(0,new[1][counter]-old[1][counter])
    return min(100,round(100*max(engines.values())/elapsed)) if engines else None

def dashboard(action):
    first=io_counts()
    gpu_before=gpu_sample() if action=='tasks' else None
    before=read_cpu()
    old=snapshot() if action=='tasks' else {}
    time.sleep(.32)
    records=snapshot()
    after=read_cpu()
    elapsed=max(1,after[0]-before[0])
    mem={k:int(v.split()[0]) for k,v in (line.split(':') for line in Path('/proc/meminfo').read_text().splitlines())}
    result=dict(cpu=max(0,round(100*(1-(after[1]-before[1])/elapsed))),
                ram=round(100*(1-mem['MemAvailable']/mem['MemTotal'])),
                total=round(mem['MemTotal']/1048576,1),count=len(records))
    result.update(io_rates(first,io_counts()))
    if action=='tasks':
        result['gpu']=gpu_percent(gpu_before,gpu_sample())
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
    if action=='relay_profile':
        import ssl
        config=HOME/'.config/my-fedora-relay'
        try:
            host=(config/'vps.env').read_text().strip().split('=',1)[1]
            certificate=ssl.PEM_cert_to_DER_cert((config/'certificate.pem').read_text())
            token=(config/'token').read_text().strip()
        except (OSError,ValueError,IndexError):
            raise RuntimeError('Туннель Фёдора ещё не настроен.')
        return {'host':host,'port':22,'certificate':hashlib.sha256(certificate).hexdigest(),'token':token,
                'vpsPin':(config/'vps-pin').read_text().strip(),
                'vpsKey':(config/'mobile_relay').read_text(),
                'consoleKey':(config/'mobile_console').read_text()}
    if action=='rustdesk_start':
        state=manage({'id':'RustDesk','action':'start'})
        if not state['active']:
            raise RuntimeError('RustDesk не запустился на Фёдоре.')
        result=command('/usr/bin/rustdesk','--get-id')
        import re
        peer=result.stdout.strip()
        if result.returncode or not re.fullmatch('[A-Za-z0-9_-]{3,64}',peer):
            raise RuntimeError('RustDesk не вернул ID подключения.')
        return {'peer':peer}
    if action=='camera_storage':
        disk=os.statvfs(HOME)
        return {'free':round(disk.f_bavail*disk.f_frsize/2**30,1),
                'used':round(100*(1-disk.f_bavail/max(1,disk.f_blocks)))}
    if action=='icons':
        return desktop_icons(q['ids'])
    if action == 'save':
        return store(q)
    if action=='mkdir':
        parent=open_directory(q['path'])
        try:
            os.mkdir(safe_name(q['name']),0o700,dir_fd=parent)
            return {'created':True}
        except FileExistsError:
            raise RuntimeError('Такое имя уже занято.')
        finally:
            os.close(parent)
    if action=='read_file':
        return read_file(q)
    if action=='edit_file':
        return edit_file(q)
    if action=='move_file':
        return move_file(q)
    if action=='open_file':
        return open_file_on_desktop(q['path'],q['name'])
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
