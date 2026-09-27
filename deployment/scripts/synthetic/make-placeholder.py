"""Generate a tiny, valid PNG for the synthetic brand-asset row."""
import struct
import zlib


def chunk(kind: bytes, payload: bytes) -> bytes:
    body = kind + payload
    return struct.pack('>I', len(payload)) + body + struct.pack('>I', zlib.crc32(body))


png = (b'\x89PNG\r\n\x1a\n'
       + chunk(b'IHDR', struct.pack('>IIBBBBB', 1, 1, 8, 2, 0, 0, 0))
       + chunk(b'IDAT', zlib.compress(b'\x00\x24\xA1\x74'))
       + chunk(b'IEND', b''))
print(png.hex())
