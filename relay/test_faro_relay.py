import unittest
from faro_relay import Relay, RateLimiter, PACKET, TTL_SECONDS

FULL = 10 + 20 * PACKET  # tamaño al que el cliente rellena las peticiones de solo consulta


def pkt(eid: int, fill: int) -> bytes:
    return bytes([0x60]) + eid.to_bytes(4, "big") + bytes([fill]) * (PACKET - 5)


def req(room: bytes, *packets: bytes, pad: int = 0) -> bytes:
    data = b"F" + room + bytes([len(packets)]) + b"".join(packets)
    return data + bytes(max(0, pad - len(data)))


class RelayTest(unittest.TestCase):
    def test_exchange_between_two_members(self):
        r = Relay()
        room = b"R" * 8
        self.assertEqual(r.handle(req(room, pkt(1, 1)), 0), b"f\x00")
        resp = r.handle(req(room, pkt(2, 2)), 1)
        self.assertEqual(resp, b"f\x01" + pkt(1, 1))

    def test_rooms_are_isolated(self):
        r = Relay()
        r.handle(req(b"A" * 8, pkt(1, 1)), 0)
        self.assertEqual(r.handle(req(b"B" * 8, pkt(2, 2)), 0), b"f\x00")

    def test_only_latest_per_sender(self):
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        r.handle(req(room, pkt(1, 9)), 1)
        self.assertEqual(r.handle(req(room, pkt(2, 2)), 2), b"f\x01" + pkt(1, 9))

    def test_expiry(self):
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        self.assertEqual(r.handle(req(room, pkt(2, 2)), TTL_SECONDS + 1), b"f\x00")

    def test_malformed_is_ignored(self):
        r = Relay()
        self.assertIsNone(r.handle(b"hola", 0))
        self.assertIsNone(r.handle(b"F" + b"R" * 8 + b"\x02" + pkt(1, 1), 0))

    def test_poll_with_padding(self):
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        self.assertEqual(r.handle(req(room, pad=FULL), 1), b"f\x01" + pkt(1, 1))

    def test_poll_without_padding_gets_nothing_back(self):
        # Una consulta de 10 bytes no puede recibir nada: la respuesta nunca supera la petición.
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        self.assertEqual(r.handle(req(room), 1), b"f\x00")

    def test_response_never_longer_than_request(self):
        r = Relay()
        room = b"R" * 8
        for i in range(1, 21):
            r.handle(req(room, pkt(i, i)), i)
        for pad in (10, 35, 60, 200, FULL):
            data = req(room, pad=pad)
            resp = r.handle(data, 100)
            self.assertLessEqual(len(resp), len(data), f"pad={pad}")
        for k in range(0, 4):
            sent = [pkt(100 + j, j) for j in range(k)]
            data = req(room, *sent)
            self.assertLessEqual(len(r.handle(data, 101)), len(data))

    def test_most_recent_first_when_truncated(self):
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        r.handle(req(room, pkt(2, 2)), 1)
        r.handle(req(room, pkt(3, 3)), 2)
        # 60 bytes de petición -> floor(58/25) = 2 paquetes, los dos más recientes
        resp = r.handle(req(room, pad=60), 3)
        self.assertEqual(resp, b"f\x02" + pkt(3, 3) + pkt(2, 2))

    def test_empty_room_and_n_zero_gets_empty_reply_without_creating_room(self):
        r = Relay()
        self.assertEqual(r.handle(req(b"N" * 8, pad=FULL), 0), b"f\x00")
        self.assertNotIn(b"N" * 8, r.rooms)

    def test_old_server_accepts_extra_bytes(self):
        # El relleno es compatible: el parseo solo exige longitud mínima.
        r = Relay()
        room = b"R" * 8
        self.assertEqual(r.handle(req(room, pkt(1, 1), pad=FULL), 0), b"f\x00")


class RateLimiterTest(unittest.TestCase):
    def test_limit_per_ip(self):
        rl = RateLimiter(60)
        self.assertEqual(sum(rl.allow("1.1.1.1", 0) for _ in range(100)), 60)
        # Otra IP no se ve afectada
        self.assertTrue(rl.allow("2.2.2.2", 0))

    def test_refills_over_time(self):
        rl = RateLimiter(60)
        for _ in range(60):
            rl.allow("1.1.1.1", 0)
        self.assertFalse(rl.allow("1.1.1.1", 0))
        self.assertTrue(rl.allow("1.1.1.1", 2))  # 1 token por segundo


if __name__ == "__main__":
    unittest.main()
