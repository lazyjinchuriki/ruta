#!/usr/bin/env python3
"""Read-only logger for a Hero Vida scooter, straight from a Windows laptop's Bluetooth.

    python tools/scooter_log.py [--seconds 120] [--tags 1-6,8-13] [--period 200] [--name HMC_]

Connects the way Ruta does (docs/protocols/hero-vida.md): bond with the scooter's PIN, answer the
heartbeat, read the TCU info, then subscribe to vehicle state (0x0105), handlebar buttons (0x0306)
and the stats stream (0x0402). Every frame is written with a timestamp to a log file.

It writes only what the link needs: phone OS (0x0102), heartbeat replies (0x0103) and stats
subscriptions (0x0401). It never touches the display characteristics (0x0301-0x0305, 0x0307), the
encrypted command service (0x0201-0x0203) or firmware update (0x0106).

The PIN comes from the environment variable RUTA_SCOOTER_PIN (never from the command line, never
stored here). Logs go to ~/.ruta-toolchain/logs, outside the project. The scooter's
Bluetooth name is not logged. The IMEI and VIN in the TCU info are not logged.

Before running: scooter switched on and on its stand, and no phone connected to it (close My VIDA
and Ruta, or turn the phone's Bluetooth off). Type notes while it runs (e.g. "front brake", Enter)
to mark what you did; they go into the log between the frames.

Needs: pip install bleak   (Windows 10/11).
"""
import argparse
import asyncio
import os
import sys
import threading
import time
from datetime import datetime
from pathlib import Path

from bleak import BleakClient, BleakScanner

BASE = "0000{:04x}-0000-1000-8000-00805f9b34fb"
TCU_INFO, PHONE_OS, PHONE_HEARTBEAT, TCU_HEARTBEAT, VEHICLE_STATE = (BASE.format(n) for n in (0x0101, 0x0102, 0x0103, 0x0104, 0x0105))
BUTTONS = BASE.format(0x0306)
STATS_REQUEST, STATS = BASE.format(0x0401), BASE.format(0x0402)
TAG_NAMES = {1: "bms", 2: "dynamics", 3: "static", 4: "ev-faults", 5: "motor", 6: "temperature", 7: "gnss", 8: "imu",
             9: "alerts", 10: "network", 11: "ecu", 12: "ice-faults", 13: "status"}


def parse_tags(text):
    tags = set()
    for part in text.split(","):
        low, _, high = part.partition("-")
        tags.update(range(int(low), int(high or low) + 1))
    return sorted(t for t in tags if 1 <= t <= 13)


class Log:
    def __init__(self, path):
        self.file = open(path, "w", encoding="utf-8", newline="\n")
        self.start = time.monotonic()
        self.lock = threading.Lock()
        self.last = {}

    def line(self, kind, text, echo=True):
        stamp = f"{time.monotonic() - self.start:9.3f}"
        with self.lock:
            self.file.write(f"{stamp} {kind:<10} {text}\n")
            self.file.flush()
        if echo:
            print(f"{stamp} {kind:<10} {text}", flush=True)

    def frame(self, kind, data):
        """Every frame goes to the file; the console shows a kind only when its bytes change."""
        text = data.hex(" ")
        changed = self.last.get(kind) != text
        self.last[kind] = text
        self.line(kind, text, echo=changed)


async def pair(address, pin, log):
    """Bond through Windows with the scooter's PIN when not bonded yet."""
    from winrt.windows.devices.bluetooth import BluetoothLEDevice
    from winrt.windows.devices.enumeration import DevicePairingKinds, DevicePairingProtectionLevel, DevicePairingResultStatus

    device = await BluetoothLEDevice.from_bluetooth_address_async(int(address.replace(":", ""), 16))
    if device is None:
        raise RuntimeError("Windows could not open the scooter (out of range, or connected to a phone)")
    pairing = device.device_information.pairing
    if pairing.is_paired:
        log.line("pair", "already bonded with this laptop")
        return
    if not pin:
        raise RuntimeError("not bonded yet: set RUTA_SCOOTER_PIN to the scooter's Bluetooth PIN")

    def requested(_sender, args):
        log.line("pair", f"scooter asks for {args.pairing_kind!r}")
        if args.pairing_kind == DevicePairingKinds.PROVIDE_PIN:
            args.accept_with_pin(pin)
        elif args.pairing_kind == DevicePairingKinds.CONFIRM_ONLY:
            args.accept()
        else:
            log.line("pair", f"unexpected pairing kind {args.pairing_kind}; not accepted")

    custom = pairing.custom
    token = custom.add_pairing_requested(requested)
    try:
        kinds = DevicePairingKinds.PROVIDE_PIN | DevicePairingKinds.CONFIRM_ONLY
        # A PIN (passkey) bond is an authenticated one; fall back to whatever the scooter offers.
        result = None
        for level in (DevicePairingProtectionLevel.ENCRYPTION_AND_AUTHENTICATION, DevicePairingProtectionLevel.DEFAULT):
            result = await custom.pair_async(kinds, level)
            log.line("pair", f"{level.name}: {result.status.name}")
            if result.status in (DevicePairingResultStatus.PAIRED, DevicePairingResultStatus.ALREADY_PAIRED):
                break
    finally:
        custom.remove_pairing_requested(token)
    ok = (DevicePairingResultStatus.PAIRED, DevicePairingResultStatus.ALREADY_PAIRED)
    if result.status not in ok:
        raise RuntimeError(f"pairing failed: {result.status!r} (wrong PIN, or a phone holds the link)")
    log.line("pair", "bonded")


def notes(log, loop, stop):
    """Console lines typed during the run become 'note' lines in the log; 'q' ends the run."""
    for raw in sys.stdin:
        text = raw.strip()
        if text.lower() in ("q", "quit", "exit"):
            loop.call_soon_threadsafe(stop.set)
            return
        if text:
            log.line("note", text)


async def run(args):
    logs = Path.home() / ".ruta-toolchain" / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    path = logs / f"scooter-{datetime.now():%Y%m%d-%H%M%S}.log"
    log = Log(path)
    print(f"Log file: {path}")

    log.line("scan", f"looking for a device named {args.name}* for {args.scan} s")
    found = await BleakScanner.discover(timeout=args.scan)
    scooters = [d for d in found if (d.name or "").startswith(args.name)]
    if not scooters:
        log.line("scan", "no scooter found. Is it on, in range, and free (no phone connected)?")
        return 2
    scooter = scooters[0]
    log.line("scan", f"found a scooter ({len(scooters)} in range)")

    await pair(scooter.address, os.environ.get("RUTA_SCOOTER_PIN", ""), log)

    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    last_heartbeat = time.monotonic()

    async with BleakClient(scooter, disconnected_callback=lambda _c: loop.call_soon_threadsafe(stop.set)) as client:
        present = {c.uuid for s in client.services for c in s.characteristics}
        log.line("gatt", "characteristics: " + " ".join(sorted(u[4:8] for u in present if u.endswith("-0000-1000-8000-00805f9b34fb"))))
        for needed in (TCU_HEARTBEAT, PHONE_HEARTBEAT, STATS_REQUEST, STATS):
            if needed not in present:
                log.line("gatt", f"missing {needed[4:8]}: not the protocol this tool knows")
                return 3

        async def heartbeat(_c, data):
            nonlocal last_heartbeat
            last_heartbeat = time.monotonic()
            value = int.from_bytes(bytes(data[:2]), "big") if len(data) >= 2 else 0
            log.frame("heartbeat", bytes(data))
            try:
                await client.write_gatt_char(PHONE_HEARTBEAT, ((value + 1) & 0xFFFF).to_bytes(2, "big"), response=True)
            except Exception as error:  # noqa: BLE001 - logged, the watchdog ends the run
                log.line("heartbeat", f"reply failed: {error}")

        # Stage A
        await client.start_notify(TCU_HEARTBEAT, heartbeat)
        info = bytes(await client.read_gatt_char(TCU_INFO)) if TCU_INFO in present else b""
        if len(info) >= 53:
            log.line("tcu", f"firmware {info[32]}.{info[33]}.{info[34]}, ble protocol {info[36]}.{info[37]}.{info[38]}, "
                            f"hardware {chr(info[39]) if 32 <= info[39] < 127 else '?'} (IMEI and VIN not logged)")
        await client.write_gatt_char(PHONE_HEARTBEAT, (1).to_bytes(2, "big"), response=True)
        await asyncio.sleep(1.0)

        # Stage B
        if VEHICLE_STATE in present:
            await client.start_notify(VEHICLE_STATE, lambda _c, d: log.frame("vehicle", bytes(d)))
        if PHONE_OS in present:
            await client.write_gatt_char(PHONE_OS, b"\x01", response=True)
        if VEHICLE_STATE in present:
            log.frame("vehicle", bytes(await client.read_gatt_char(VEHICLE_STATE)))

        def stats(_c, data):
            data = bytes(data)
            tag = data[0] if data else 0
            log.frame(f"stats{tag:02d}", data)

        await client.start_notify(STATS, stats)
        if BUTTONS in present:
            try:
                await client.start_notify(BUTTONS, lambda _c, d: log.line("buttons", bytes(d).hex(" ")))
            except Exception as error:  # noqa: BLE001 - optional on some scooters
                log.line("buttons", f"subscription refused: {error}")
        for tag in args.tags:
            await client.write_gatt_char(STATS_REQUEST, bytes([tag, 1, 0, args.period]), response=True)
            log.line("request", f"tag {tag} ({TAG_NAMES.get(tag, '?')}), period {args.period}")
            await asyncio.sleep(0.3)

        log.line("ready", f"logging for {args.seconds} s. Type a note + Enter to mark an action, q + Enter to stop.")
        threading.Thread(target=notes, args=(log, loop, stop), daemon=True).start()
        deadline = time.monotonic() + args.seconds
        while not stop.is_set() and time.monotonic() < deadline:
            if time.monotonic() - last_heartbeat > 30:
                log.line("link", "no heartbeat for 30 s: link lost")
                break
            try:
                await asyncio.wait_for(stop.wait(), timeout=1.0)
            except asyncio.TimeoutError:
                pass
        if client.is_connected:
            for tag in args.tags:
                try:
                    await client.write_gatt_char(STATS_REQUEST, bytes([tag, 0, 0, 0]), response=True)
                except Exception:  # noqa: BLE001 - leaving anyway
                    break
    log.line("done", f"log saved: {path}")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--seconds", type=int, default=120, help="how long to log [120]")
    parser.add_argument("--tags", type=parse_tags, default=parse_tags("1-6,8-13"), help="stats tags, e.g. 2,5,8; 7 is the scooter's position and off by default [1-6,8-13]")
    parser.add_argument("--period", type=int, default=200, choices=(0, 100, 200), help="stats period in ms; 0 = one frame each [200]")
    parser.add_argument("--name", default="HMC_", help="Bluetooth name prefix of the scooter [HMC_]")
    parser.add_argument("--scan", type=float, default=10.0, help="scan time in seconds [10]")
    sys.exit(asyncio.run(run(parser.parse_args())))


if __name__ == "__main__":
    main()
