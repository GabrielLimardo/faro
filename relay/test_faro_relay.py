import unittest
from faro_relay import Relay, PACKET, TTL_SECONDS


def pkt(eid: int, fill: int) -> bytes:
    return bytes([0x60]) + eid.to_bytes(4, "big") + bytes([fill]) * (PACKET - 5)


def req(room: bytes, *packets: bytes) -> bytes:
    return b"F" + room + bytes([len(packets)]) + b"".join(packets)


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

    def test_poll_without_packets(self):
        r = Relay()
        room = b"R" * 8
        r.handle(req(room, pkt(1, 1)), 0)
        self.assertEqual(r.handle(req(room), 1), b"f\x01" + pkt(1, 1))


if __name__ == "__main__":
    unittest.main()
