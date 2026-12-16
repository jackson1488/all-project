"""Capture the integrated camera only while the requesting SSH channel is open."""
import fcntl
import os
import signal
import subprocess
import sys
import time
from pathlib import Path
from threading import Thread
from bridge import HOME, open_directory

def run(record):
    if Path.home()!=HOME or sys.stdout.isatty():
        return 2
    devices=sorted(Path('/dev/v4l/by-id').glob('*video-index0'))
    candidates=[p for p in devices if 'integrated' in p.name.lower()] or devices
    if not candidates:
        print('Камера ноутбука недоступна',file=sys.stderr)
        return 2
    runtime=Path('/run/user')/str(os.getuid())
    lock=os.open(runtime/'myfedora-camera.lock',os.O_CREAT|os.O_WRONLY|os.O_NOFOLLOW,0o600)
    destination=None
    capture=None
    try:
        for attempt in range(16):
            try:
                fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
                break
            except BlockingIOError:
                if attempt==15:
                    raise RuntimeError('Камера уже используется в My Fedora')
                time.sleep(.12)
        args=['/usr/bin/ffmpeg','-hide_banner','-loglevel','error','-nostdin','-n',
              '-f','v4l2','-framerate','15','-video_size','640x480','-i',str(candidates[0]),
              '-map','0:v:0','-vf','fps=7,scale=640:-1','-c:v','mjpeg','-q:v','6','-f','image2pipe','pipe:1']
        if record:
            parent=open_directory(['My Fedora','Photos'])
            try:
                try:os.mkdir('Recordings',0o700,dir_fd=parent)
                except FileExistsError:pass
            finally:os.close(parent)
            destination=open_directory(['My Fedora','Photos','Recordings'])
            if os.fstatvfs(destination).f_bavail*os.fstatvfs(destination).f_frsize<256*1024*1024:
                raise RuntimeError('На диске мало свободного места')
            name=time.strftime('%Y-%m-%d_%H-%M-%S')+f'_{os.getpid()}.mp4'
            args+=['-map','0:v:0','-an','-c:v','libx264','-preset','ultrafast','-tune','zerolatency',
                   '-pix_fmt','yuv420p','-g','15','-movflags','+frag_keyframe+empty_moov','-t','3600',
                   '-fs','1073741824',f'/proc/self/fd/{destination}/{name}']
        capture=subprocess.Popen(args,stdin=subprocess.DEVNULL,pass_fds=() if destination is None else (destination,))
        def stop(*_):
            if capture.poll() is None:
                capture.send_signal(signal.SIGINT)
        signal.signal(signal.SIGHUP,stop)
        signal.signal(signal.SIGTERM,stop)
        def until_client_closes():
            try:sys.stdin.buffer.read(1)
            finally:stop()
        Thread(target=until_client_closes,daemon=True).start()
        return capture.wait()
    except (OSError,RuntimeError) as error:
        print(str(error),file=sys.stderr)
        return 2
    finally:
        if capture is not None and capture.poll() is None:
            capture.kill()
            capture.wait()
        if destination is not None:os.close(destination)
        os.close(lock)

if __name__=='__main__':
    raise SystemExit(run(sys.argv[1:]==['record']))
