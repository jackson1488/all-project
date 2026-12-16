"""Authenticate and encrypt the phone-to-Fedora leg before exposing SSH."""
import hmac
import socket
import ssl
from pathlib import Path
from threading import Thread

CONFIG = Path.home() / '.config/my-fedora-relay'

def transfer(source, destination):
    try:
        while data := source.recv(65536):
            destination.sendall(data)
    except OSError:
        pass

def main():
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(CONFIG/'certificate.pem', CONFIG/'key.pem')
    expected = bytes.fromhex((CONFIG/'token').read_text().strip())
    with socket.socket(fileno=0) as accepted:
        accepted.settimeout(7)
        try:
            with context.wrap_socket(accepted, server_side=True) as encrypted:
                supplied = bytearray()
                while len(supplied)<32:
                    part=encrypted.recv(32-len(supplied))
                    if not part:return
                    supplied.extend(part)
                if not hmac.compare_digest(supplied,expected):
                    return
                with socket.create_connection(('127.0.0.1',22),timeout=5) as ssh:
                    encrypted.settimeout(None)
                    ssh.settimeout(None)
                    encrypted.sendall(b'\x01')
                    worker=Thread(target=transfer,args=(ssh,encrypted),daemon=True)
                    worker.start()
                    transfer(encrypted,ssh)
                    ssh.shutdown(socket.SHUT_RDWR)
        except (OSError,ssl.SSLError):
            return

if __name__=='__main__':
    main()
