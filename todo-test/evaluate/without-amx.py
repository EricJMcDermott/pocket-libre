#!/usr/bin/env python3
"""Runs a command that is not allowed to use Intel AMX: without-amx.py COMMAND [ARGUMENTS]

LiteRT-LM 0.21.0 gives garbled answers on processors with AMX. Once Linux refuses AMX, it uses other instructions.
"""
import ctypes, os, struct, sys

ARCH_PRCTL, REQUEST_PERMISSION, TILE_DATA = 158, 0x1023, 18


def step(code, yes, no, value):
    return struct.pack("HBBI", code, yes, no, value)


# If it is arch_prctl asking for the permission, answer "not permitted"; let everything else through.
program = b"".join([
    step(0x20, 0, 0, 0), step(0x15, 0, 3, ARCH_PRCTL), step(0x20, 0, 0, 16), step(0x15, 0, 1, REQUEST_PERMISSION),
    step(0x06, 0, 0, 0x00050001), step(0x06, 0, 0, 0x7FFF0000),
])


class Filter(ctypes.Structure):
    _fields_ = [("length", ctypes.c_ushort), ("steps", ctypes.c_void_p)]


steps = ctypes.create_string_buffer(program)
libc = ctypes.CDLL(None, use_errno=True)
if libc.prctl(38, 1, 0, 0, 0) or libc.prctl(22, 2, ctypes.byref(Filter(len(program) // 8, ctypes.addressof(steps))), 0, 0):
    sys.exit("Could not block AMX: " + os.strerror(ctypes.get_errno()))
if libc.syscall(ARCH_PRCTL, REQUEST_PERMISSION, TILE_DATA) == 0:
    sys.exit("AMX is still allowed.")
os.execvp(sys.argv[1], sys.argv[1:])
