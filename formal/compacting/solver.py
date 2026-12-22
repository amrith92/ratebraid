"""Evaluate an SMT-LIB2 check using z3 or its shared library."""
import ctypes as c
import ctypes.util
import shutil
import subprocess


def solve(script):
    if shutil.which("z3"):
        return subprocess.check_output(["z3", "-in"], input=script, text=True).strip()
    path = ctypes.util.find_library("z3")
    if not path:
        raise RuntimeError("Install z3 or libz3 to run these obligations")
    library = c.CDLL(path)

    def api(name, result_type, *parameters):
        func = getattr(library, "Z3_" + name)
        func.restype = result_type
        func.argtypes = parameters
        return func

    ptr, string = c.c_void_p, c.c_char_p
    config = api("mk_config", ptr)()
    context = api("mk_context", ptr, ptr)(config)
    try:
        evaluate = api("eval_smtlib2_string", string, ptr, string)
        return evaluate(context, script.encode()).decode().strip()
    finally:
        api("del_context", None, ptr)(context)
        api("del_config", None, ptr)(config)
