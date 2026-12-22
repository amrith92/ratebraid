"""Private local Redis subprocess. No use of an existing database."""
import os, time, socket, subprocess, tempfile
from pathlib import Path
def encode(*args):
    values=[s if isinstance(s,bytes) else str(s).encode() for s in args]
    return b'*%d\r\n'%len(values)+b''.join(b'$%d\r\n'%len(s)+s+b'\r\n' for s in values)
class Client:
    def __init__(self,port):
        self.sock=socket.create_connection(('127.0.0.1',port),timeout=10)
        self.sock.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
        self.f=self.sock.makefile('rb')
    def close(self):
        self.f.close()
        self.sock.close()
    def __call__(self,*args):
        self.sock.sendall(encode(*args))
        return self.read()
    def read(self):
        line=self.f.readline()
        if not line: raise EOFError()
        k,b=line[:1],line[1:-2]
        if k==b'-':raise RuntimeError(b)
        if k==b':':return int(b)
        if k==b'+':return b
        if k==b'$':
            if b==b'-1':return None
            return self.f.read(int(b)+2)[:-2]
        if k==b'*':return [self.read() for _ in range(int(b))]
        raise ValueError(line)
class Server:
    proc=None
    def __enter__(self):
        self.tmp=tempfile.TemporaryDirectory()
        with socket.socket() as s:
            s.bind(('127.0.0.1',0))
            self.port=s.getsockname()[1]
        self.start()
        return self
    def start(self):
        self.proc=subprocess.Popen([os.getenv("REDIS_SERVER","redis-server"),"--port",str(self.port),
            "--bind","127.0.0.1","--save","","--appendonly","no","--dir",self.tmp.name,
            "--maxmemory-policy","noeviction","--loglevel","warning"],stdout=subprocess.DEVNULL)
        for _ in range(250):
            if self.proc.poll() is not None:raise RuntimeError('Redis exited')
            try:
                self.c=Client(self.port)
                if b'process_id:'+str(self.proc.pid).encode()+b'\r\n' not in self.c('INFO','server'):
                    raise RuntimeError("unexpected server")
                break
            except ConnectionRefusedError:time.sleep(.005)
        else:raise RuntimeError('startup')
        self.sha,self.plan=[self.c('SCRIPT','LOAD',Path(p+'.lua').read_bytes()).decode() for p in ('central','allocate')]
    def stop(self,save):
        if self.proc is None:return
        try:self.c('SHUTDOWN','SAVE' if save else 'NOSAVE')
        except EOFError:pass
        self.proc.wait(10)
        assert self.proc.returncode==0
        self.proc=None
        self.c.close()
    def __exit__(self,*args):
        if self.proc is not None and self.proc.poll() is None:
            self.proc.terminate()
            self.proc.wait(10)
        self.tmp.cleanup()
