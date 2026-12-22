"""Emit standalone SMT-LIB2 obligations. Check with libz3 or the z3 command."""
import ctypes as C,ctypes.util,shutil,subprocess
from pathlib import Path
def solve(script):
 if shutil.which('z3'):return subprocess.check_output(['z3','-in'],input=script,text=True).strip()
 z=C.CDLL(ctypes.util.find_library('z3'))
 def fn(name,ret,*a):
  f=getattr(z,'Z3_'+name); f.restype=ret;f.argtypes=a;return f
 P=C.c_void_p;S=C.c_char_p
 cfg=fn('mk_config',P)();ctx=fn('mk_context',P,P)(cfg)
 result=fn('eval_smtlib2_string',S,P,S)(ctx,script.encode()).decode().strip()
 fn('del_context',None,P)(ctx);fn('del_config',None,P)(cfg)
 return result
