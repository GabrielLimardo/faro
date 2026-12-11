#!/usr/bin/env python3
"""
Servidor de relevo de Faro (opcional).

Recibe datagramas UDP:  'F' | sala(8) | n(1) | n x paquete(25)
Responde:               'f' | n(1)    | n x paquete(25)   (últimos paquetes de esa sala)

No puede leer nada: los paquetes van cifrados y la "sala" es un token derivado
de la clave del grupo. Solo guarda en memoria los últimos paquetes de cada sala
durante 15 minutos. Sin base de datos, sin registros de posiciones.

Uso:  python3 faro_relay.py --port 47070
"""
import argparse
import socket
import time

PACKET = 25
TTL_SECONDS = 15 * 60
MAX_PER_ROOM = 20
MAX_ROOMS = 50_000


class Relay:
    def __init__(self):
        self.rooms = {}  # sala -> {eid(4 bytes): (instante, paquete)}

    def handle(self, data: bytes, now: float) -> bytes | None:
        if len(data) < 10 or data[0] != ord("F"):
            return None
        room = bytes(data[1:9])
        n = data[9]
        if len(data) < 10 + n * PACKET or n > 20:
            return None
        if room not in self.rooms and len(self.rooms) >= MAX_ROOMS:
            self.gc(now, force=True)
        box = self.rooms.setdefault(room, {})
        sent = set()
        for i in range(n):
            p = bytes(data[10 + i * PACKET: 10 + (i + 1) * PACKET])
            # Un emisor se identifica por su EID (bytes 1..4); guardamos solo su último paquete.
            box[p[1:5]] = (now, p)
            sent.add(p)
        self.expire(box, now)
        if len(box) > MAX_PER_ROOM:
            for k, _ in sorted(box.items(), key=lambda kv: kv[1][0])[: len(box) - MAX_PER_ROOM]:
                del box[k]
        out = [p for (_, p) in box.values() if p not in sent]
        return b"f" + bytes([len(out)]) + b"".join(out)

    @staticmethod
    def expire(box, now):
        for k in [k for k, (t, _) in box.items() if now - t > TTL_SECONDS]:
            del box[k]

    def gc(self, now, force=False):
        for room in list(self.rooms):
            self.expire(self.rooms[room], now)
            if not self.rooms[room]:
                del self.rooms[room]
        if force and len(self.rooms) >= MAX_ROOMS:
            oldest = sorted(self.rooms, key=lambda r: max(t for t, _ in self.rooms[r].values()))
            for r in oldest[: len(oldest) // 10]:
                del self.rooms[r]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=47070)
    args = ap.parse_args()
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind((args.host, args.port))
    relay = Relay()
    last_gc = time.monotonic()
    print(f"Faro relay escuchando en udp://{args.host}:{args.port}")
    while True:
        data, addr = sock.recvfrom(1024)
        now = time.monotonic()
        resp = relay.handle(data, now)
        if resp is not None:
            sock.sendto(resp, addr)
        if now - last_gc > 60:
            relay.gc(now)
            last_gc = now


if __name__ == "__main__":
    main()
