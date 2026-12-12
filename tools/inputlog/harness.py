#!/usr/bin/env python3
"""Smoke-харнесс замера задержек ADB-инпута.

Сценарий: PC генерирует клавиши с каденсом удержания аппаратной кнопки телефона
(по умолчанию 30/с в течение 3 с), воркер отправляет их на бокс либо как текущее
приложение (один `shell:input keyevent N` на клавишу, последовательно — режим once),
либо в постоянный shell потоком строк (режим persistent). На боксе в фокусе
InputLog (tools/inputlog): каждая принятая клавиша пишется в лог с wall/uptime.
Харнесс снимает лог через run-as и считает: темп приёма на боксе, рост отставания
генерация->приём, время дрейфа после отпускания (release).

Часы PC и бокса синхронизируются оценкой offset через `date +%s%N` на боксе
до/после сценария (линейная интерполяция, RTT/2 — погрешность десятки мс на LAN).

Использование:
  python harness.py execrate           # темп исполнения бокса (persistent burst)
  python harness.py hold --mode once   # удержание, текущий режим приложения
  python harness.py hold --mode persistent
"""
import argparse
import base64
import os
import queue
import socket
import struct
import subprocess
import sys
import threading
import time
import zlib

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

A_CNXN = 0x4E584E43
A_AUTH = 0x48545541
A_OPEN = 0x4E45504F
A_OKAY = 0x59414B4F
A_WRTE = 0x45545257
A_CLSE = 0x45534C43
VERSION = 0x01000001
MAX_DATA = 256 * 1024


def load_adb_key(path):
    data = open(path, "rb").read()
    try:
        return serialization.load_pem_private_key(data, None)
    except ValueError:
        return serialization.load_der_private_key(data, None)


def pubkey_payload(key):
    numbers = key.public_key().public_numbers()
    n, e = numbers.n, numbers.e
    size = (n.bit_length() + 7) // 8
    n0 = n % (1 << 32)
    n0inv = (-pow(n0, -1, 1 << 32)) % (1 << 32)
    rr = pow(2, 4096, n)
    blob = struct.pack("<5I", size // 4, n0inv, 0, 0, e)
    blob = blob[:8] + n.to_bytes(256, "little") + rr.to_bytes(256, "little") + blob[16:]
    return base64.b64encode(blob) + b" passatizhi@atv\x00"


class Adb:
    def __init__(self, host, port, key):
        self.sock = socket.create_connection((host, port), timeout=10)
        self.sock.settimeout(30)
        self.key = key
        self.next_id = 1
        self.send(A_CNXN, VERSION, MAX_DATA, b"host::\x00")
        sig_sent = key_sent = False
        while True:
            cmd, arg0, _arg1, payload = self.read()
            if cmd == A_CNXN:
                break
            if cmd != A_AUTH or arg0 != 1:
                raise RuntimeError(f"unexpected packet {cmd:#x} arg0={arg0}")
            if not sig_sent:
                sig_sent = True
                # adbd-формат подписи: EM = 00 01 FF.. 00 || DigestInfo-SHA1 || token (не хеш токена!)
                numbers = key.private_numbers()
                digest_info = bytes([0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
                                     0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14])
                t = digest_info + payload
                size = (numbers.public_numbers.n.bit_length() + 7) // 8
                em = b"\x00\x01" + b"\xff" * (size - len(t) - 3) + b"\x00" + t
                sig = pow(int.from_bytes(em, "big"), numbers.d,
                          numbers.public_numbers.n).to_bytes(size, "big")
                self.send(A_AUTH, 2, 0, sig)
            elif not key_sent:
                key_sent = True
                self.send(A_AUTH, 3, 0, pubkey_payload(key))
            else:
                raise RuntimeError("key rejected")

    def send(self, cmd, arg0, arg1, payload):
        crc = zlib.crc32(payload) & 0xFFFFFFFF
        self.sock.sendall(struct.pack("<6I", cmd, arg0, arg1, len(payload), crc,
                                      cmd ^ 0xFFFFFFFF) + payload)

    def read(self):
        hdr = b""
        while len(hdr) < 24:
            chunk = self.sock.recv(24 - len(hdr))
            if not chunk:
                raise EOFError("closed")
            hdr += chunk
        cmd, arg0, arg1, length, _crc, magic = struct.unpack("<6I", hdr)
        if magic != (cmd ^ 0xFFFFFFFF):
            raise RuntimeError("bad magic")
        payload = b""
        while len(payload) < length:
            chunk = self.sock.recv(length - len(payload))
            if not chunk:
                raise EOFError("closed mid-payload")
            payload += chunk
        return cmd, arg0, arg1, payload

    def shell_once(self, command):
        """Как RemoteTvAdb сейчас: OPEN -> OKAY -> ждать CLSE сервиса."""
        local = self.next_id
        self.next_id += 1
        self.send(A_OPEN, local, 0, f"shell:{command}\x00".encode())
        while True:
            cmd, arg0, arg1, payload = self.read()
            if cmd == A_OKAY:
                continue
            if cmd == A_WRTE:
                self.send(A_OKAY, local, arg0, b"")
                continue
            if cmd == A_CLSE:
                self.send(A_CLSE, local, arg0, b"")
                return payload
            raise RuntimeError(f"shell_once packet {cmd:#x}")

    def open_shell(self, service="shell:"):
        local = self.next_id
        self.next_id += 1
        self.send(A_OPEN, local, 0, (service + "\x00").encode())
        while True:
            cmd, _a0, arg1, _p = self.read()
            if cmd == A_OKAY:
                remote = arg1
                break
            raise RuntimeError(f"open_shell packet {cmd:#x}")
        return PersistentShell(self, local, remote)


class PersistentShell:
    def __init__(self, adb, local, remote):
        self.adb = adb
        self.local = local
        self.remote = remote
        self.closed = threading.Event()
        self.thread = threading.Thread(target=self._drain, daemon=True)
        self.thread.start()

    def _drain(self):
        try:
            while True:
                cmd, arg0, _arg1, _p = self.adb.read()
                if cmd == A_WRTE:
                    self.adb.send(A_OKAY, self.local, arg0, b"")
                elif cmd == A_CLSE:
                    break
        except Exception:
            pass
        self.closed.set()

    def write_line(self, line):
        self.adb.send(A_WRTE, self.local, self.remote, line.encode() + b"\n")

    def close(self):
        try:
            self.adb.send(A_CLSE, self.local, self.remote, b"")
        except Exception:
            pass
        self.closed.wait(2)


class AdbExeTransport:
    """Транспорт через adb.exe: авторизация серверным ключом adb (на ряде боксов ключ
    с диска ~/.android/adbkey не принимается adbd в памяти — висит диалог до подтверждения).
    once = отдельный процесс adb на клавишу (оценка сверху), persistent = один `adb shell`
    со строчным stdin. Временные метки отправки честные в обоих режимах."""

    def __init__(self, serial):
        self.serial = serial

    def shell_once(self, command):
        out = subprocess.run(["adb", "-s", self.serial, "shell", command],
                             capture_output=True, timeout=60)
        return out.stdout

    def open_shell(self):
        proc = subprocess.Popen(["adb", "-s", self.serial, "shell"],
                                stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL)
        return _ExeShell(proc)

    def close(self):
        pass


class _ExeShell:
    def __init__(self, proc):
        self.proc = proc

    def write_line(self, line):
        self.proc.stdin.write(line.encode() + b"\n")
        self.proc.stdin.flush()

    def close(self):
        try:
            self.proc.stdin.close()
        except Exception:
            pass
        try:
            self.proc.wait(timeout=5)
        except Exception:
            self.proc.kill()


def adb_shell(serial, command):
    out = subprocess.run(["adb", "-s", serial, "shell", command],
                         capture_output=True, text=True, timeout=60)
    return out.stdout.strip()


def box_wall_ms(adb):
    t0 = time.time()
    out = adb.shell_once("date +%s%N").decode("utf-8", "ignore").strip()
    t1 = time.time()
    wall_ns = int(out.split()[0])
    return (wall_ns // 1_000_000, (t0 + t1) / 2)


def box_uptime_ms(adb):
    """Монотонные часы бокса (/proc/uptime) — wall-clock на боксах может шагать (NTP)."""
    t0 = time.time()
    out = adb.shell_once("cat /proc/uptime").decode("utf-8", "ignore").strip()
    t1 = time.time()
    return (float(out.split()[0]) * 1000.0, (t0 + t1) / 2)


def settle_baseline(serial, timeout=90):
    """Ждём, пока лог перестанет расти (остатки прошлых сценариев доисполнятся),
    и возвращаем число KEY-DOWN строк — новую базу отсчёта. Очистка файла не нужна."""
    last, stable, deadline = -1, 0, time.time() + timeout
    while time.time() < deadline:
        time.sleep(2)
        count = len(read_log(serial))
        if count == last:
            stable += 1
            if stable >= 2:
                return count
        else:
            stable = 0
            last = count
    return last


def read_log(serial):
    out = subprocess.run(
        ["adb", "-s", serial, "shell", "run-as", "dev.atvremote.inputlog",
         "cat", "files/inputlog.txt"], capture_output=True, text=True, timeout=60)
    rows = []
    for line in out.stdout.splitlines():
        if not line.startswith("KEY "):
            continue
        fields = dict(part.split("=", 1) for part in line.split()[1:] if "=" in part)
        if fields.get("action") == "0":  # только DOWN: одно исполнение = одна клавиша
            rows.append(fields)
    return rows


def clear_log(serial):
    subprocess.run(["adb", "-s", serial, "shell", "run-as", "dev.atvremote.inputlog",
                    "sh", "-c", ": > files/inputlog.txt"],
                   capture_output=True, text=True, timeout=30)


def focus_logger(serial):
    subprocess.run(["adb", "-s", serial, "shell", "am", "start", "-n",
                    "dev.atvremote.inputlog/.MainActivity"],
                   capture_output=True, text=True, timeout=30)
    time.sleep(1)


def measure_offset(adb):
    """Сдвиг монотонных часов: box_uptime = pc_wall + offset (дрейф пренебрежим)."""
    up_ms, pc_mid = box_uptime_ms(adb)
    return up_ms / 1000.0 - pc_mid


def scenario_execrate(adb, serial, key):
    """Темп исполнения на боксе: burst строк в постоянный shell без пауз."""
    focus_logger(serial)
    base = settle_baseline(serial)
    off0 = measure_offset(adb)
    shell = adb.open_shell()
    n = 30
    sent = []
    for _ in range(n):
        shell.write_line(f"input keyevent {key}")
        sent.append(time.time())
    deadline = time.time() + 180
    rows = []
    while time.time() < deadline:
        time.sleep(2)
        rows = read_log(serial)[base:]
        if len(rows) >= n:
            break
    shell.close()  # только после дрэйна: закрытие по EOF выбрасывает буфер shell
    recv = [float(r["uptime"]) / 1000.0 - off0 for r in rows][:n]
    intervals = [round((b - a) * 1000) for a, b in zip(recv, recv[1:])]
    print(f"execrate: sent={len(sent)} received={len(rows)}")
    print(f"  recv intervals ms: {intervals}")
    if len(recv) > 2:
        span = recv[-1] - recv[0]
        print(f"  sustained rate: {(len(recv) - 1) / span:.1f} keys/s over {span:.2f}s")


def scenario_hold(adb, serial, key, mode, rate, hold_s):
    """Удержание: генерация rate/с в течение hold_s ('release'), воркер шлёт по режиму."""
    total = int(rate * hold_s)
    focus_logger(serial)
    base = settle_baseline(serial)
    off0 = measure_offset(adb)
    shell = adb.open_shell() if mode == "persistent" else None

    gen_times = []
    send_times = []
    work = queue.Queue()

    def worker():
        while True:
            item = work.get()
            if item is None:
                return
            seq, t_gen = item
            if mode == "once":
                adb.shell_once(f"input keyevent {key}")
            else:
                shell.write_line(f"input keyevent {key}")
            send_times.append((seq, time.time()))

    th = threading.Thread(target=worker, daemon=True)
    th.start()
    t_start = time.time()
    for seq in range(total):
        target = t_start + seq / rate
        delay = target - time.time()
        if delay > 0:
            time.sleep(delay)
        gen_times.append(time.time())
        work.put((seq, gen_times[-1]))
    t_release = time.time()
    work.put(None)
    th.join(timeout=180)
    # shell не закрываем до конца дрэйна — EOF по stdin выбросит необработанные строки
    # ждём, пока бокс всё исполнит (лог перестанет расти)
    last_count, quiet = -1, 0
    deadline = time.time() + 180
    while time.time() < deadline:
        time.sleep(2)
        rows = read_log(serial)[base:]
        if len(rows) == last_count:
            quiet += 1
            if quiet >= 2:
                break
        else:
            quiet = 0
            last_count = len(rows)
    if shell:
        shell.close()

    rows = read_log(serial)[base:]
    recv = [float(r["uptime"]) / 1000.0 - off0 for r in rows]
    n = min(len(recv), total)
    print(f"hold mode={mode} rate={rate}/s hold={hold_s}s generated={total} "
          f"sent={len(send_times)} received={len(recv)}")
    if n == 0:
        print("  received nothing — лог пуст (Activity в фокусе?)")
        return
    lat = [(recv[i] - gen_times[i]) * 1000 for i in range(n)]
    print(f"  latency gen->recv ms: first={lat[0]:.0f} median={sorted(lat)[len(lat)//2]:.0f} "
          f"last={lat[-1]:.0f} max={max(lat):.0f}")
    print(f"  drain after release: {(recv[n-1] - t_release):.2f}s "
          f"(last recv at +{(recv[n-1] - t_start):.2f}s from start)")
    if len(send_times) > 2:
        span = send_times[-1][1] - send_times[0][1]
        print(f"  wire send rate: {(len(send_times)-1) / span:.1f}/s"
              if span > 0 else "  wire send rate: n/a")
    if len(recv) > 2:
        span = recv[-1] - recv[0]
        print(f"  box recv rate: {(len(recv)-1) / span:.1f}/s over {span:.2f}s")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("scenario", choices=["execrate", "hold"])
    ap.add_argument("--host", default="192.168.1.24")
    ap.add_argument("--port", type=int, default=5555)
    ap.add_argument("--serial", default="192.168.1.24:5555")
    ap.add_argument("--key", type=int, default=22, help="keycode (22=DPAD_RIGHT)")
    ap.add_argument("--mode", choices=["once", "persistent"], default="once")
    ap.add_argument("--rate", type=float, default=30.0, help="генерация при удержании, /с")
    ap.add_argument("--hold", type=float, default=3.0, help="удержание, с")
    ap.add_argument("--adbkey", default=os.path.expanduser("~/.android/adbkey"))
    ap.add_argument("--transport", choices=["exe", "wire"], default="exe",
                    help="exe=через adb.exe (работает без подтверждения ключа на ТВ), "
                         "wire=свой ADB-wire с ключом с диска (нужен OK на диалоге ТВ)")
    args = ap.parse_args()

    adb = Adb(args.host, args.port, load_adb_key(args.adbkey)) \
        if args.transport == "wire" else AdbExeTransport(args.serial)
    if args.scenario == "execrate":
        scenario_execrate(adb, args.serial, args.key)
    else:
        scenario_hold(adb, args.serial, args.key, args.mode, args.rate, args.hold)


if __name__ == "__main__":
    main()
