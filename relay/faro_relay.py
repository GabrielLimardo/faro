#!/usr/bin/env python3
"""
Servidor de relevo de Faro (opcional).

Recibe datagramas UDP:  'F' | sala(8) | n(1) | n x paquete(25) | relleno opcional
Responde:               'f' | n(1)    | n x paquete(25)   (últimos paquetes de esa sala)

No puede leer nada: los paquetes van cifrados y la "sala" es un token derivado
de la clave del grupo. Solo guarda en memoria los últimos paquetes de cada sala
durante 15 minutos. Sin base de datos, sin registros de posiciones.

Defensas contra abuso:
- Anti-amplificación: la respuesta nunca es más larga que la petición. Se devuelven como
  máximo floor((len(petición) - 2) / 25) paquetes, los más recientes primero. Por eso el
  cliente rellena con ceros la petición de solo consulta hasta 10 + 20 * 25 bytes.
- Límite por IP (token bucket): 60 peticiones por minuto; las demás se ignoran.
- Sala vacía y n == 0: se responde vacío ('f' + 0) sin crear la sala.

Uso:  python3 faro_relay.py --port 47070
"""
import argparse
import socket
import time

PACKET = 25
TTL_SECONDS = 15 * 60
MAX_PER_ROOM = 20
MAX_ROOMS = 50_000
HEADER = 10
RATE_PER_MIN = 60
MAX_IPS = 20_000


class RateLimiter:
    """Token bucket por IP: RATE_PER_MIN peticiones por minuto, ráfaga máxima igual."""

    def __init__(self, per_minute: int = RATE_PER_MIN):
        self.capacity = float(per_minute)
        self.rate = per_minute / 60.0
        self.buckets = {}  # ip -> (tokens, instante)

    def allow(self, ip: str, now: float) -> bool:
        tokens, last = self.buckets.get(ip, (self.capacity, now))
        tokens = min(self.capacity, tokens + (now - last) * self.rate)
        ok = tokens >= 1.0
        if ok:
            tokens -= 1.0
        if ip not in self.buckets and len(self.buckets) >= MAX_IPS:
            self.gc(now)
        self.buckets[ip] = (tokens, now)
        return ok

    def gc(self, now: float):
        # Un cubo inactivo más de un minuto está lleno otra vez: se puede olvidar.
        for ip in [ip for ip, (_, t) in self.buckets.items() if now - t > 60]:
            del self.buckets[ip]
        if len(self.buckets) >= MAX_IPS:
            self.buckets.clear()


class Relay:
    def __init__(self):
        self.rooms = {}  # sala -> {eid(4 bytes): (instante, paquete)}

    def handle(self, data: bytes, now: float) -> bytes | None:
        if len(data) < HEADER or data[0] != ord("F"):
            return None
        room = bytes(data[1:9])
        n = data[9]
        if len(data) < HEADER + n * PACKET or n > 20:
            return None
        if n == 0 and not self.rooms.get(room):
            return b"f\x00"  # nada que guardar ni que devolver: respuesta vacía, sin crear la sala
        if room not in self.rooms and len(self.rooms) >= MAX_ROOMS:
            self.gc(now, force=True)
        box = self.rooms.setdefault(room, {})
        sent = set()
        for i in range(n):
            p = bytes(data[HEADER + i * PACKET: HEADER + (i + 1) * PACKET])
            # Un emisor se identifica por su EID (bytes 1..4); guardamos solo su último paquete.
            box[p[1:5]] = (now, p)
            sent.add(p)
        self.expire(box, now)
        if len(box) > MAX_PER_ROOM:
            for k, _ in sorted(box.items(), key=lambda kv: kv[1][0])[: len(box) - MAX_PER_ROOM]:
                del box[k]
        # Los más recientes primero, y nunca más bytes de los que llegaron (anti-amplificación).
        max_out = (len(data) - 2) // PACKET
        newest = sorted(box.values(), key=lambda tp: tp[0], reverse=True)
        out = [p for (_, p) in newest if p not in sent][:max(0, max_out)]
        if n == 0 and not out and not box:
            self.rooms.pop(room, None)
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
    limiter = RateLimiter()
    last_gc = time.monotonic()
    print(f"Faro relay escuchando en udp://{args.host}:{args.port}")
    while True:
        data, addr = sock.recvfrom(1024)
        now = time.monotonic()
        if limiter.allow(addr[0], now):
            resp = relay.handle(data, now)
            if resp is not None:
                sock.sendto(resp, addr)
        if now - last_gc > 60:
            relay.gc(now)
            limiter.gc(now)
            last_gc = now


if __name__ == "__main__":
    main()
