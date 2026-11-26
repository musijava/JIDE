"""Windows 上的 fcntl 替身。

build_cache.py 用 fcntl.flock 挡并发构建，Windows 没这个模块，于是拿 msvcrt 锁一个
字节顶替，进程退出系统自动放锁。只有 Windows 会通过 PYTHONPATH 用到这里，
Linux/Termux 走标准库。
"""
import msvcrt
import os

LOCK_EX = 1
LOCK_NB = 2


def flock(fd, operation):
    """拿非阻塞排他锁，拿不到就抛 OSError。"""
    if os.fstat(fd).st_size == 0:
        os.write(fd, b'\0')
    os.lseek(fd, 0, os.SEEK_SET)
    msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
